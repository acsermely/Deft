//! net.*: HTTPS reads without CORS, service discovery, and TCP and UDP sockets. Rules as in NetSpec, NetFetchSpec and
//! LanAddress on Android: every resolved address is checked and the connection goes to the checked address, never to the
//! name again.
use super::{bytes, holds, int, invalid, text, wire, Call, Rate};
use crate::{events, store::Grant, types::{BridgeError, Outcome}};
use serde_json::{json, Map, Value};
use std::{
    collections::HashMap,
    io::{Read, Write},
    net::{IpAddr, Ipv6Addr, Shutdown, SocketAddr, TcpStream, ToSocketAddrs, UdpSocket},
    sync::{atomic::{AtomicU64, Ordering}, LazyLock, Mutex},
    thread,
    time::Duration,
};

const MAX_SOCKETS: usize = 8;
const MAX_SEND: usize = 64 * 1024;
/// Held in memory and sent to the page in one message, so it needs a cap: the same as on Android.
const MAX_BODY: u64 = 5 * 1024 * 1024;
const MAX_REDIRECTS: usize = 5;
const FETCH_TIMEOUT: Duration = Duration::from_secs(30);
const REQUEST_HEADERS: [&str; 6] =
    ["accept", "accept-language", "if-none-match", "if-modified-since", "cache-control", "user-agent"];

enum Socket {
    Tcp(TcpStream),
    /// Its reader owns the socket and closes it once this entry is gone.
    Udp,
}

struct Handle {
    app: String,
    socket: Socket,
}

static SOCKETS: LazyLock<Mutex<HashMap<String, Handle>>> = LazyLock::new(Default::default);
static NEXT: AtomicU64 = AtomicU64::new(1);
static FETCHES: Rate = Rate::new(60, Duration::from_secs(60));

pub fn invoke(call: &Call) -> Outcome {
    match call.method {
        "net.fetch" => fetch(call),
        "net.discover" => discovery::start(&call.app.id, &service_type(call.args)?),
        "net.discoverStop" => {
            discovery::stop(&call.app.id);
            Ok(Value::Null)
        }
        "net.resolve" => resolve(call),
        "net.tcpConnect" => tcp_connect(call),
        "net.tcpSend" => tcp_send(call),
        "net.udpSend" => udp_send(call),
        "net.udpListen" => udp_listen(call),
        "net.close" => {
            let id = own_socket(call)?;
            close(&id);
            Ok(Value::Null)
        }
        _ => Err(BridgeError::new("unsupported", format!("No net method {}", call.method))),
    }
}

/// The app's page is gone.
pub fn release(app: &str) {
    discovery::stop(app);
    let ids: Vec<String> =
        lock(&SOCKETS).iter().filter(|(_, h)| h.app == app).map(|(id, _)| id.clone()).collect();
    for id in ids {
        close(&id);
    }
}

fn lock<T>(m: &Mutex<T>) -> std::sync::MutexGuard<'_, T> {
    m.lock().unwrap_or_else(|e| e.into_inner())
}

// ---- which addresses ----

#[derive(Clone, Copy, Debug, PartialEq)]
enum Class { Lan, Internet, Refused }

/// The IPv4 address inside an IPv6 one that carries one (mapped, NAT64, IPv4-compatible).
fn plain(ip: IpAddr) -> IpAddr {
    let IpAddr::V6(v6) = ip else { return ip };
    let b = v6.octets();
    let mapped = b[..10] == [0; 10] && b[10..12] == [0xff; 2];
    let nat64 = b[..4] == [0, 0x64, 0xff, 0x9b] && b[4..12] == [0; 8];
    if mapped || nat64 || b[..12] == [0; 12] {
        IpAddr::from([b[12], b[13], b[14], b[15]])
    } else {
        ip
    }
}

fn classify(ip: IpAddr) -> Class {
    match plain(ip) {
        IpAddr::V4(v4) => {
            let a = v4.octets()[0];
            if a == 0 || a == 127 || v4.is_multicast() || v4.is_broadcast() {
                Class::Refused
            } else if v4.is_private() || v4.is_link_local() || (a == 100 && v4.octets()[1] & 0xc0 == 64) {
                Class::Lan
            } else {
                Class::Internet
            }
        }
        IpAddr::V6(v6) => {
            let first = v6.segments()[0];
            if v6 == Ipv6Addr::UNSPECIFIED || v6 == Ipv6Addr::LOCALHOST || first >> 8 == 0xff {
                Class::Refused
            } else if first & 0xfe00 == 0xfc00 || first & 0xffc0 == 0xfe80 {
                Class::Lan
            } else {
                Class::Internet
            }
        }
    }
}

/// One refused address refuses the whole name, so a name can't mix a good address with a forbidden one.
fn admit(addresses: &[IpAddr], own: &[IpAddr], lan: bool, internet: bool) -> Result<(), BridgeError> {
    if addresses.is_empty() {
        return Err(BridgeError::new("unavailable", "No address found"));
    }
    for ip in addresses {
        let class = classify(*ip);
        if class == Class::Refused || own.contains(&plain(*ip)) {
            let message = format!(
                "That address is not allowed (this {}, loopback, multicast or unspecified)",
                this_machine()
            );
            return Err(invalid(&message));
        }
        if class == Class::Lan && !lan {
            return Err(BridgeError::new("not_granted", "Addresses on your own network need net.local"));
        }
        if class == Class::Internet && !internet {
            return Err(BridgeError::new("not_granted", "Addresses outside your network need net.sockets"));
        }
    }
    Ok(())
}

/// What the computer is called in messages: the Mac name is kept on macOS, and no other platform says Mac.
fn this_machine() -> &'static str {
    if cfg!(target_os = "macos") { "Mac" } else { "computer" }
}

/// This machine's addresses right now.
fn own_addresses() -> Vec<IpAddr> {
    let mut out = Vec::new();
    unsafe {
        let mut list: *mut libc::ifaddrs = std::ptr::null_mut();
        if libc::getifaddrs(&mut list) != 0 {
            return out;
        }
        let mut at = list;
        while let Some(entry) = at.as_ref() {
            if let Some(addr) = entry.ifa_addr.as_ref() {
                match addr.sa_family as i32 {
                    libc::AF_INET => {
                        let v4 = &*(entry.ifa_addr as *const libc::sockaddr_in);
                        out.push(IpAddr::from(v4.sin_addr.s_addr.to_ne_bytes()));
                    }
                    libc::AF_INET6 => {
                        let v6 = &*(entry.ifa_addr as *const libc::sockaddr_in6);
                        out.push(plain(IpAddr::from(v6.sin6_addr.s6_addr)));
                    }
                    _ => {}
                }
            }
            at = entry.ifa_next;
        }
        libc::freeifaddrs(list);
    }
    out
}

/// `net.sockets` has no method of its own, so nothing else asks for it: the first address that needs it does.
fn sockets_allowed(call: &Call) -> bool {
    const CAP: &str = "net.sockets";
    let Some(declared) = call.app.capabilities.iter().find(|c| c.id == CAP) else { return false };
    match call.store.grant(&call.app.id, CAP) {
        Some(grant) => grant == Grant::Granted,
        None => {
            let summary = "TCP and UDP sockets to servers on the internet, not only the local network";
            call.ui.ask_grant(call.app, CAP, summary, &declared.reason)
                && call.store.set_grant(&call.app.id, CAP, Grant::Granted).is_ok()
        }
    }
}

// ---- net.fetch ----

/// Resolves the name once and refuses it unless every address is allowed; the client connects to what this returns.
#[derive(Debug)]
struct Checked {
    lan: bool,
    refused: std::sync::Arc<Mutex<Option<(&'static str, String)>>>,
}

impl ureq::unversioned::resolver::Resolver for Checked {
    fn resolve(
        &self,
        uri: &ureq::http::Uri,
        config: &ureq::config::Config,
        timeout: ureq::unversioned::transport::NextTimeout,
    ) -> Result<ureq::unversioned::resolver::ResolvedSocketAddrs, ureq::Error> {
        let found = ureq::unversioned::resolver::DefaultResolver::default().resolve(uri, config, timeout)?;
        let ips: Vec<IpAddr> = found.iter().map(SocketAddr::ip).collect();
        admit(&ips, &own_addresses(), self.lan, true).map(|_| found).map_err(|e| {
            *lock(&self.refused) = Some((e.code, e.message));
            ureq::Error::HostNotFound
        })
    }
}

fn fetch(call: &Call) -> Outcome {
    if !FETCHES.take(&call.app.id) {
        return Err(BridgeError::new("rate_limited", "At most 60 fetches a minute"));
    }
    let mut url = fetch_url(call.args.get("url").and_then(Value::as_str).unwrap_or(""))?;
    let method = match call.args.get("method").and_then(Value::as_str).unwrap_or("GET").to_ascii_uppercase().as_str() {
        "GET" => "GET",
        "HEAD" => "HEAD",
        _ => return Err(invalid("method must be GET or HEAD")),
    };
    let mode = call.args.get("as").and_then(Value::as_str).unwrap_or("text");
    if !["text", "json", "bytes"].contains(&mode) {
        return Err(invalid("as must be text, json or bytes"));
    }
    let headers = request_headers(call.args.get("headers").and_then(Value::as_object))?;

    let refused = std::sync::Arc::new(Mutex::new(None));
    let config = ureq::Agent::config_builder()
        .timeout_global(Some(FETCH_TIMEOUT))
        .max_redirects(0)
        .http_status_as_error(false)
        .https_only(true)
        // A proxy would look the name up itself, past the check.
        .proxy(None)
        .user_agent("Barebone")
        .build();
    let checked = Checked { lan: holds(call, "net.local"), refused: refused.clone() };
    let agent = ureq::Agent::with_parts(config, ureq::unversioned::transport::DefaultConnector::default(), checked);
    let network = |message: String| BridgeError::new("network_error", message);
    let deadline = std::time::Instant::now() + FETCH_TIMEOUT;
    for _ in 0..=MAX_REDIRECTS {
        let left = deadline.saturating_duration_since(std::time::Instant::now());
        if left.is_zero() {
            return Err(network("Timed out".into()));
        }
        let mut request = ureq::http::Request::builder().method(method).uri(url.as_str());
        for (name, value) in &headers {
            request = request.header(name, value);
        }
        let request = request.body(()).map_err(|_| invalid("The request is not valid"))?;
        let request = agent.configure_request(request).timeout_global(Some(left)).build();
        let mut response = agent.run(request).map_err(|e| match lock(&refused).take() {
            Some((code, message)) => BridgeError::new(code, message),
            None => network(match e {
                ureq::Error::Timeout(_) => "Timed out".into(),
                ureq::Error::HostNotFound => format!("Could not find {}", url.host_str().unwrap_or("")),
                _ => "Request failed".into(),
            }),
        })?;
        let status = response.status().as_u16();
        if matches!(status, 301 | 302 | 303 | 307 | 308) {
            let next = response.headers().get("location").and_then(|v| v.to_str().ok());
            let next = next.and_then(|to| url.join(to).ok()).ok_or_else(|| network("Bad redirect".into()))?;
            url = fetch_url(next.as_str()).map_err(|_| network("Bad redirect".into()))?;
            continue;
        }
        let mut out = Map::new();
        for (name, value) in response.headers() {
            if name.as_str().starts_with("set-cookie") {
                continue;
            }
            let value = String::from_utf8_lossy(value.as_bytes()).into_owned();
            match out.get_mut(name.as_str()) {
                Some(Value::String(have)) => *have = format!("{have}, {value}"),
                _ => {
                    out.insert(name.as_str().into(), json!(value));
                }
            }
        }
        // No body to unpack, though its headers may name an encoding.
        let empty = method == "HEAD" || matches!(status, 204 | 304);
        let body = if empty { Ok(vec![]) } else { response.body_mut().with_config().limit(MAX_BODY).read_to_vec() };
        let body = body.map_err(|e| {
            network(match e {
                ureq::Error::BodyExceedsLimit(_) => "Response is larger than 5 MB",
                ureq::Error::Timeout(_) => "Timed out",
                _ => "Request failed",
            }.into())
        })?;
        let body = match mode {
            "bytes" => wire(&body),
            "json" if body.is_empty() => Value::Null,
            "json" => serde_json::from_slice(&body)
                .map_err(|_| BridgeError::new("failed", "The response is not valid JSON"))?,
            _ => json!(decode(&body, out.get("content-type").and_then(Value::as_str))),
        };
        return Ok(json!({ "status": status, "url": url.as_str(), "headers": out, "body": body }));
    }
    Err(network(format!("More than {MAX_REDIRECTS} redirects")))
}

fn fetch_url(raw: &str) -> Result<url::Url, BridgeError> {
    url::Url::parse(raw.trim())
        .ok()
        .filter(|u| raw.len() <= 2048 && u.scheme() == "https" && u.username().is_empty() && u.password().is_none())
        .ok_or_else(|| invalid("url must be an https URL without a user name"))
}

fn request_headers(raw: Option<&Map<String, Value>>) -> Result<Vec<(String, String)>, BridgeError> {
    raw.into_iter()
        .flatten()
        .map(|(name, value)| {
            let key = name.trim().to_ascii_lowercase();
            let value = value.as_str().ok_or_else(|| invalid("header values must be strings"))?;
            if !REQUEST_HEADERS.contains(&key.as_str()) || value.len() > 512 || value.contains(['\r', '\n', '\0']) {
                let name: String = name.chars().take(40).collect();
                return Err(invalid(&format!("header {name} is not allowed (allowed: {})", REQUEST_HEADERS.join(", "))));
            }
            Ok((key, value.trim().to_string()))
        })
        .collect()
}

/// The text of a body in its declared charset, or UTF-8.
fn decode(body: &[u8], content_type: Option<&str>) -> String {
    let label = content_type
        .and_then(|t| t.to_ascii_lowercase().split_once("charset=").map(|(_, c)| c.to_string()))
        .map(|c| c.split(';').next().unwrap_or("").trim().trim_matches('"').to_string());
    let encoding = label.and_then(|l| encoding_rs::Encoding::for_label(l.as_bytes())).unwrap_or(encoding_rs::UTF_8);
    encoding.decode(body).0.into_owned()
}

// ---- sockets ----

fn host_arg(args: &Map<String, Value>) -> Result<String, BridgeError> {
    let host = text(args, "host")?.trim();
    let ok = (1..=253).contains(&host.len()) && host.bytes().all(|b| b.is_ascii_alphanumeric() || b"._:%-".contains(&b));
    ok.then(|| host.to_string()).ok_or_else(|| invalid("host is not valid"))
}

fn port_arg(args: &Map<String, Value>, min: i64) -> Result<u16, BridgeError> {
    int(args, "port")?
        .filter(|p| (min..=65535).contains(p))
        .map(|p| p as u16)
        .ok_or_else(|| invalid(&format!("port must be {min} to 65535")))
}

fn payload_arg(args: &Map<String, Value>) -> Result<Vec<u8>, BridgeError> {
    bytes(args, "data")
        .ok()
        .filter(|b| (1..=MAX_SEND).contains(&b.len()))
        .ok_or_else(|| invalid("data must be 1 byte to 64 KiB"))
}

/// The checked addresses of a host.
fn lookup(call: &Call, host: &str, port: u16) -> Result<Vec<SocketAddr>, BridgeError> {
    let found: Vec<SocketAddr> = (host, port)
        .to_socket_addrs()
        .map_err(|_| BridgeError::new("unavailable", format!("Could not find {host}")))?
        .collect();
    let ips: Vec<IpAddr> = found.iter().map(SocketAddr::ip).collect();
    let internet = ips.iter().any(|ip| classify(*ip) == Class::Internet) && sockets_allowed(call);
    admit(&ips, &own_addresses(), true, internet)?;
    Ok(found)
}

fn register(app: &str, socket: Socket) -> Result<String, BridgeError> {
    let mut sockets = lock(&SOCKETS);
    if sockets.values().filter(|h| h.app == app).count() >= MAX_SOCKETS {
        return Err(BridgeError::new("unsupported", format!("At most {MAX_SOCKETS} open sockets per app")));
    }
    let id = format!("s{}", NEXT.fetch_add(1, Ordering::Relaxed));
    sockets.insert(id.clone(), Handle { app: app.into(), socket });
    Ok(id)
}

fn own_socket(call: &Call) -> Result<String, BridgeError> {
    let id = text(call.args, "socketId")?;
    match lock(&SOCKETS).get(id) {
        Some(handle) if handle.app == call.app.id => Ok(id.to_string()),
        _ => Err(invalid("unknown socket")),
    }
}

/// Returns whether it was still open. A UDP reader notices within its read timeout.
fn close(id: &str) -> bool {
    let Some(handle) = lock(&SOCKETS).remove(id) else { return false };
    if let Socket::Tcp(stream) = &handle.socket {
        let _ = stream.shutdown(Shutdown::Both);
    }
    true
}

fn failed(what: &str) -> BridgeError {
    BridgeError::new("failed", what)
}

fn tcp_connect(call: &Call) -> Outcome {
    let (host, port) = (host_arg(call.args)?, port_arg(call.args, 1)?);
    let timeout = int(call.args, "timeoutMs")?.unwrap_or(10_000);
    if !(1..=30_000).contains(&timeout) {
        return Err(invalid("timeoutMs must be 1 to 30000"));
    }
    let timeout = Duration::from_millis(timeout as u64);
    let stream = lookup(call, &host, port)?
        .iter()
        .find_map(|to| TcpStream::connect_timeout(to, timeout).ok())
        .ok_or_else(|| failed(&format!("Could not connect to {host}:{port}")))?;
    let mut reader = stream.try_clone().map_err(|_| failed("The socket could not be used"))?;
    let app = call.app.id.clone();
    let id = register(&app, Socket::Tcp(stream))?;
    let socket = id.clone();
    thread::spawn(move || {
        let mut buf = [0u8; 8192];
        while let Ok(n @ 1..) = reader.read(&mut buf) {
            events::emit(&app, "net.data", json!({ "socketId": socket, "data": wire(&buf[..n]) }));
        }
        if close(&socket) {
            events::emit(&app, "net.closed", json!({ "socketId": socket }));
        }
    });
    Ok(json!({ "socketId": id }))
}

fn tcp_send(call: &Call) -> Outcome {
    let id = own_socket(call)?;
    let data = payload_arg(call.args)?;
    let stream = match lock(&SOCKETS).get(&id) {
        Some(Handle { socket: Socket::Tcp(stream), .. }) => stream.try_clone().ok(),
        _ => None,
    };
    let mut stream = stream.ok_or_else(|| invalid("unknown socket"))?;
    stream.write_all(&data).map(|_| Value::Null).map_err(|_| failed("Send failed"))
}

fn udp_send(call: &Call) -> Outcome {
    let (host, port, data) = (host_arg(call.args)?, port_arg(call.args, 1)?, payload_arg(call.args)?);
    let to = lookup(call, &host, port)?[0];
    let from: SocketAddr = if to.is_ipv4() { ([0, 0, 0, 0], 0).into() } else { (Ipv6Addr::UNSPECIFIED, 0).into() };
    UdpSocket::bind(from)
        .and_then(|socket| socket.send_to(&data, to))
        .map(|_| Value::Null)
        .map_err(|_| failed("Send failed"))
}

fn udp_listen(call: &Call) -> Outcome {
    let port = port_arg(call.args, 1024)?;
    let internet = holds(call, "net.sockets");
    let busy = |_| BridgeError::new("unavailable", format!("Port {port} is in use"));
    let reader = UdpSocket::bind(("0.0.0.0", port)).map_err(busy)?;
    let _ = reader.set_read_timeout(Some(Duration::from_millis(500)));
    let app = call.app.id.clone();
    let id = register(&app, Socket::Udp)?;
    let socket = id.clone();
    thread::spawn(move || {
        let mut buf = vec![0u8; MAX_SEND];
        while lock(&SOCKETS).contains_key(&socket) {
            let Ok((n, from)) = reader.recv_from(&mut buf) else { continue };
            // The same rule as for sending: nothing from this machine itself, and the internet only with its grant.
            if admit(&[from.ip()], &own_addresses(), true, internet).is_ok() {
                let host = from.ip().to_string();
                let data = json!({ "socketId": socket, "data": wire(&buf[..n]), "host": host, "port": from.port() });
                events::emit(&app, "net.data", data);
            }
        }
    });
    Ok(json!({ "socketId": id }))
}

// ---- discovery ----

/// `_http._tcp`, lowercase, without a trailing dot.
fn service_type(args: &Map<String, Value>) -> Result<String, BridgeError> {
    let raw = text(args, "type")?.trim().trim_end_matches('.').to_ascii_lowercase();
    let ok = raw.strip_prefix('_').and_then(|r| r.split_once("._")).is_some_and(|(name, proto)| {
        (1..=15).contains(&name.len())
            && name.bytes().all(|b| b.is_ascii_alphanumeric() || b == b'-')
            && ["tcp", "udp"].contains(&proto)
    });
    ok.then_some(raw).ok_or_else(|| invalid("type must look like _http._tcp"))
}

fn resolve(call: &Call) -> Outcome {
    let name = text(call.args, "name")?;
    if name.trim().is_empty() || name.len() > 63 {
        return Err(invalid("name required"));
    }
    let missing = || BridgeError::new("unavailable", format!("Could not find {name}"));
    let found = discovery::resolve(name, &service_type(call.args)?).ok_or_else(missing)?;
    let own = own_addresses();
    let mut ips: Vec<IpAddr> =
        (found.host.as_str(), found.port).to_socket_addrs().map_err(|_| missing())?.map(|a| a.ip()).collect();
    // IPv4 first: an fe80:: address is no use to the page without its interface.
    ips.sort_by_key(|ip| ip.is_ipv6());
    let host = ips.into_iter().find(|ip| admit(&[*ip], &own, true, false).is_ok());
    let host = host.ok_or_else(|| BridgeError::new("unavailable", format!("{name} is not on your network")))?;
    Ok(json!({ "host": host.to_string(), "port": found.port, "txt": found.txt }))
}

/// TXT record bytes: length-prefixed `key=value` items.
#[cfg_attr(not(any(target_os = "macos", target_os = "linux")), allow(dead_code))]
fn txt_record(mut raw: &[u8]) -> Map<String, Value> {
    let mut out = Map::new();
    while let Some((&len, rest)) = raw.split_first() {
        let Some(item) = rest.get(..len as usize) else { break };
        let item = String::from_utf8_lossy(item);
        let (key, value) = item.split_once('=').unwrap_or((&item, ""));
        if !key.is_empty() {
            out.insert(key.into(), json!(value));
        }
        raw = &rest[len as usize..];
    }
    out
}

struct Found {
    host: String,
    port: u16,
    txt: Map<String, Value>,
}

/// Bonjour through dns_sd.h, which is part of libSystem.
#[cfg(target_os = "macos")]
mod discovery {
    use super::{lock, txt_record, Found};
    use crate::{events, types::{BridgeError, Outcome}};
    use serde_json::{json, Value};
    use std::{
        collections::HashMap,
        ffi::{c_char, c_int, c_void, CStr, CString},
        ptr,
        sync::{atomic::{AtomicBool, Ordering}, Arc, LazyLock, Mutex},
        thread,
        time::{Duration, Instant},
    };

    type Ref = *mut c_void;
    type BrowseReply =
        unsafe extern "C" fn(Ref, u32, u32, i32, *const c_char, *const c_char, *const c_char, *mut c_void);
    type ResolveReply =
        unsafe extern "C" fn(Ref, u32, u32, i32, *const c_char, *const c_char, u16, u16, *const u8, *mut c_void);

    extern "C" {
        fn DNSServiceBrowse(
            r: *mut Ref, flags: u32, interface: u32, kind: *const c_char, domain: *const c_char,
            reply: BrowseReply, context: *mut c_void,
        ) -> i32;
        fn DNSServiceResolve(
            r: *mut Ref, flags: u32, interface: u32, name: *const c_char, kind: *const c_char, domain: *const c_char,
            reply: ResolveReply, context: *mut c_void,
        ) -> i32;
        fn DNSServiceRefSockFD(r: Ref) -> c_int;
        fn DNSServiceProcessResult(r: Ref) -> i32;
        fn DNSServiceRefDeallocate(r: Ref);
    }

    /// kDNSServiceFlagsAdd
    const ADD: u32 = 2;

    static RUNNING: LazyLock<Mutex<HashMap<String, Arc<AtomicBool>>>> = LazyLock::new(Default::default);

    struct Browse {
        app: String,
        kind: String,
        /// On how many network interfaces each service is seen: the page hears of the first and the last.
        seen: Mutex<HashMap<String, usize>>,
    }

    /// Answers until `done`. True when the service went away by itself.
    fn pump(service: Ref, mut done: impl FnMut() -> bool) {
        let fd = unsafe { DNSServiceRefSockFD(service) };
        while !done() {
            let mut poll = libc::pollfd { fd, events: libc::POLLIN, revents: 0 };
            let ready = unsafe { libc::poll(&mut poll, 1, 200) };
            if ready > 0 && unsafe { DNSServiceProcessResult(service) } != 0 {
                return;
            }
        }
    }

    unsafe extern "C" fn found(
        _: Ref, flags: u32, _: u32, error: i32, name: *const c_char, _: *const c_char, _: *const c_char, context: *mut c_void,
    ) {
        if error != 0 || name.is_null() {
            return;
        }
        let browse = &*(context as *const Browse);
        let name = CStr::from_ptr(name).to_string_lossy();
        let mut seen = lock(&browse.seen);
        let count = seen.entry(name.clone().into_owned()).or_default();
        let before = *count;
        *count = if flags & ADD != 0 { before + 1 } else { before.saturating_sub(1) };
        let event = match (before, *count) {
            (0, 1) => "net.found",
            (1, 0) => "net.lost",
            _ => return,
        };
        events::emit(&browse.app, event, json!({ "name": name, "type": browse.kind }));
    }

    pub fn start(app: &str, kind: &str) -> Outcome {
        stop(app);
        let stopped = Arc::new(AtomicBool::new(false));
        let context = Box::new(Browse { app: app.into(), kind: kind.into(), seen: Mutex::default() });
        let c_kind = CString::new(kind).unwrap_or_default();
        let mut service: Ref = ptr::null_mut();
        let error = unsafe {
            let context = &*context as *const Browse as *mut c_void;
            DNSServiceBrowse(&mut service, 0, 0, c_kind.as_ptr(), ptr::null(), found, context)
        };
        if error != 0 {
            return Err(BridgeError::new("failed", format!("Discovery could not start (code {error})")));
        }
        lock(&RUNNING).insert(app.into(), stopped.clone());
        let service = service as usize;
        thread::spawn(move || {
            pump(service as Ref, || stopped.load(Ordering::SeqCst));
            unsafe { DNSServiceRefDeallocate(service as Ref) };
            drop(context);
        });
        Ok(Value::Null)
    }

    pub fn stop(app: &str) {
        if let Some(stopped) = lock(&RUNNING).remove(app) {
            stopped.store(true, Ordering::SeqCst);
        }
    }

    unsafe extern "C" fn resolved(
        _: Ref, _: u32, _: u32, error: i32, _: *const c_char, host: *const c_char, port: u16, len: u16, txt: *const u8,
        context: *mut c_void,
    ) {
        if error != 0 || host.is_null() {
            return;
        }
        let txt = if txt.is_null() { &[][..] } else { std::slice::from_raw_parts(txt, len as usize) };
        *(context as *mut Option<Found>) = Some(Found {
            host: CStr::from_ptr(host).to_string_lossy().into_owned(),
            port: u16::from_be(port),
            txt: txt_record(txt),
        });
    }

    pub fn resolve(name: &str, kind: &str) -> Option<Found> {
        let (name, kind) = (CString::new(name).ok()?, CString::new(kind).ok()?);
        let answer: *mut Option<Found> = Box::into_raw(Box::new(None));
        let mut service: Ref = ptr::null_mut();
        unsafe {
            let domain = c"local.".as_ptr();
            if DNSServiceResolve(&mut service, 0, 0, name.as_ptr(), kind.as_ptr(), domain, resolved, answer.cast()) == 0 {
                let end = Instant::now() + Duration::from_secs(10);
                pump(service, || (*answer).is_some() || Instant::now() > end);
                DNSServiceRefDeallocate(service);
            }
            *Box::from_raw(answer)
        }
    }
}

/// Avahi over D-Bus (org.freedesktop.Avahi), the Linux side of Bonjour. It sends the same events as on macOS: net.found
/// when the first network interface sees a name, net.lost when the last one lets it go.
#[cfg(target_os = "linux")]
mod discovery {
    use super::{txt_record, Found};
    use crate::{events, types::{BridgeError, Outcome}};
    use serde_json::{json, Value};
    use std::{
        collections::HashMap,
        sync::{atomic::{AtomicBool, Ordering}, Arc, LazyLock, Mutex},
        thread,
    };
    use zbus::{blocking::{Connection, MessageIterator, Proxy}, message::Type, zvariant::OwnedObjectPath};

    const AVAHI: &str = "org.freedesktop.Avahi";
    /// AVAHI_IF_UNSPEC and AVAHI_PROTO_UNSPEC: every interface, IPv4 and IPv6.
    const ANY: i32 = -1;
    /// Our own unique name gets a method call with this path to wake the reader when a browse stops.
    const WAKE_PATH: &str = "/org/barebone/Wake";

    struct Running {
        stopped: Arc<AtomicBool>,
        conn: Connection,
        browser: OwnedObjectPath,
        rule: String,
    }

    /// By app id.
    static RUNNING: LazyLock<Mutex<HashMap<String, Running>>> = LazyLock::new(Default::default);

    fn unavailable() -> BridgeError {
        BridgeError::new("unavailable", "Service discovery needs Avahi (avahi-daemon) running")
    }

    fn server(conn: &Connection) -> zbus::Result<Proxy<'static>> {
        Proxy::new(conn, AVAHI, "/", "org.freedesktop.Avahi.Server")
    }

    /// Browses `kind` for app `app` on its own bus connection, until `stop` is called for the app.
    pub fn start(app: &str, kind: &str) -> Outcome {
        stop(app);
        let conn = Connection::system().map_err(|_| unavailable())?;
        // The match rule is added before the browser exists, so the first burst of answers is not missed. The reader
        // filters by the browser's path, since the rule covers every Avahi browser on the bus.
        let rule = format!("type='signal',sender='{AVAHI}',interface='{AVAHI}.ServiceBrowser'");
        add_match(&conn, &rule).map_err(|_| unavailable())?;
        // Browse signals are trusted only from the unique name that owns Avahi now; a program that takes the name
        // later, or sends a signal with the same interface, is not Avahi.
        let owner = match bus(&conn).and_then(|b| b.call::<_, _, String>("GetNameOwner", &AVAHI)) {
            Ok(owner) => owner,
            Err(_) => {
                remove_match(&conn, &rule);
                return Err(unavailable());
            }
        };
        let made = server(&conn).and_then(|s| s.call("ServiceBrowserNew", &(ANY, ANY, kind, "", 0u32)));
        let browser: OwnedObjectPath = match made {
            Ok(browser) => browser,
            Err(_) => {
                remove_match(&conn, &rule);
                return Err(unavailable());
            }
        };
        let stopped = Arc::new(AtomicBool::new(false));
        let reader = MessageIterator::from(&conn);
        let (kind, app_id, path, flag) = (kind.to_string(), app.to_string(), browser.to_string(), stopped.clone());
        let mut seen: HashMap<String, usize> = HashMap::new();
        thread::spawn(move || {
            for msg in reader {
                let Ok(msg) = msg else { break };
                if flag.load(Ordering::SeqCst) {
                    break;
                }
                let header = msg.header();
                if header.message_type() != Type::Signal || header.path().map(|p| p.as_str() == path) != Some(true) {
                    continue;
                }
                if header.sender().map(|s| s.as_str()) != Some(owner.as_str()) {
                    continue;
                }
                let Some(member) = header.member().map(|m| m.to_string()) else { continue };
                let body = msg.body().deserialize::<(i32, i32, String, String, String, u32)>();
                let Ok((_, _, name, _, _, _)) = body else { continue };
                // Avahi sends one item per interface and protocol: count them, as the macOS side counts its interfaces.
                let count = seen.entry(name.clone()).or_default();
                let before = *count;
                *count = match member.as_str() {
                    "ItemNew" => before + 1,
                    "ItemRemove" => before.saturating_sub(1),
                    _ => continue,
                };
                let event = match (before, *count) {
                    (0, 1) => "net.found",
                    (1, 0) => "net.lost",
                    _ => continue,
                };
                events::emit(&app_id, event, json!({ "name": name, "type": kind }));
            }
        });
        lock_running().insert(app.into(), Running { stopped, conn, browser, rule });
        Ok(Value::Null)
    }

    /// Ends the app's browse. It leaves the table at once; the Avahi calls that free it run on a thread, so the caller
    /// (the page's release, on the event loop) does not wait for Avahi.
    pub fn stop(app: &str) {
        let Some(run) = lock_running().remove(app) else { return };
        thread::spawn(move || end(run));
    }

    /// Frees the browser and wakes its reader, which then removes its match rule and exits.
    fn end(run: Running) {
        run.stopped.store(true, Ordering::SeqCst);
        let browser = Proxy::new(&run.conn, AVAHI, run.browser.as_str(), "org.freedesktop.Avahi.ServiceBrowser");
        if let Ok(browser) = browser {
            let _ = browser.call_method("Free", &());
        }
        if let Some(me) = run.conn.unique_name().map(|n| n.to_string()) {
            if let Ok(wake) = Proxy::new(&run.conn, me, WAKE_PATH, "org.barebone.Wake") {
                let _ = wake.call_noreply("Wake", &());
            }
        }
        remove_match(&run.conn, &run.rule);
    }

    /// Tells the bus to send us the browse signals for `rule`; the reader gets them from its connection.
    fn add_match(conn: &Connection, rule: &str) -> zbus::Result<()> {
        bus(conn)?.call_method("AddMatch", &rule).map(|_| ())
    }

    fn remove_match(conn: &Connection, rule: &str) {
        if let Ok(bus) = bus(conn) {
            let _ = bus.call_method("RemoveMatch", &rule);
        }
    }

    fn bus(conn: &Connection) -> zbus::Result<Proxy<'static>> {
        Proxy::new(conn, "org.freedesktop.DBus", "/org/freedesktop/DBus", "org.freedesktop.DBus")
    }

    fn lock_running() -> std::sync::MutexGuard<'static, HashMap<String, Running>> {
        RUNNING.lock().unwrap_or_else(|e| e.into_inner())
    }

    /// Asks Avahi to resolve one instance name. IPv4 is asked for first, as on macOS: an IPv6 answer may be a global
    /// address that the local-network rule refuses. Avahi answers within its own timeout.
    pub fn resolve(name: &str, kind: &str) -> Option<Found> {
        const INET: i32 = 0;
        type Answer = (i32, i32, String, String, String, String, i32, String, u16, Vec<Vec<u8>>, u32);
        let conn = Connection::system().ok()?;
        let server = server(&conn).ok()?;
        let (_, _, _, _, _, _, _, address, port, txt, _): Answer = server
            .call("ResolveService", &(ANY, INET, name, kind, "", INET, 0u32))
            .or_else(|_| server.call("ResolveService", &(ANY, ANY, name, kind, "", ANY, 0u32)))
            .ok()?;
        // The TXT items become the length-prefixed bytes that txt_record reads on macOS too.
        let mut raw = Vec::new();
        for item in txt.iter().filter(|item| item.len() <= 255) {
            raw.push(item.len() as u8);
            raw.extend_from_slice(item);
        }
        Some(Found { host: address, port, txt: txt_record(&raw) })
    }
}

/// Other platforms have no discovery yet.
#[cfg(not(any(target_os = "macos", target_os = "linux")))]
mod discovery {
    use super::Found;
    use crate::types::{BridgeError, Outcome};

    pub fn start(_app: &str, _kind: &str) -> Outcome {
        Err(BridgeError::new("unsupported", "Service discovery is not available on this platform"))
    }
    pub fn stop(_app: &str) {}
    pub fn resolve(_name: &str, _kind: &str) -> Option<Found> { None }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn class(ip: &str) -> Class { classify(ip.parse().unwrap()) }

    #[test]
    fn addresses_are_sorted_like_on_android() {
        for ip in ["10.0.0.1", "172.16.0.1", "172.31.255.255", "192.168.1.1", "169.254.1.1", "100.64.0.1", "fd00::1", "fe80::1", "::ffff:10.0.0.1", "64:ff9b::a00:1"] {
            assert_eq!(class(ip), Class::Lan, "{ip}");
        }
        for ip in ["8.8.8.8", "172.32.0.1", "100.128.0.1", "2606:4700::1", "fec0::1"] {
            assert_eq!(class(ip), Class::Internet, "{ip}");
        }
        for ip in ["127.0.0.1", "0.0.0.0", "224.0.0.1", "255.255.255.255", "::1", "::", "ff02::1", "::ffff:127.0.0.1", "::7f00:1"] {
            assert_eq!(class(ip), Class::Refused, "{ip}");
        }
    }

    #[test]
    fn one_bad_address_refuses_the_name() {
        let ip = |s: &str| s.parse::<IpAddr>().unwrap();
        let code = |r: Result<(), BridgeError>| r.unwrap_err().code;
        assert!(admit(&[ip("8.8.8.8")], &[], false, true).is_ok());
        assert_eq!(code(admit(&[ip("8.8.8.8"), ip("127.0.0.1")], &[], true, true)), "invalid_args");
        assert_eq!(code(admit(&[ip("192.168.1.5")], &[ip("192.168.1.5")], true, true)), "invalid_args");
        assert_eq!(code(admit(&[ip("192.168.1.5")], &[], false, true)), "not_granted");
        assert_eq!(code(admit(&[ip("8.8.8.8")], &[], true, false)), "not_granted");
        assert_eq!(code(admit(&[], &[], true, true)), "unavailable");
        assert!(own_addresses().contains(&ip("127.0.0.1")));
    }

    #[test]
    fn urls_headers_types_and_txt() {
        assert!(fetch_url("https://a.example/x?y").is_ok());
        for bad in ["http://a.example", "https://u:p@a.example", "file:///etc", ""] {
            assert!(fetch_url(bad).is_err(), "{bad}");
        }
        assert!(request_headers(json!({ "Accept": "text/html" }).as_object()).is_ok());
        for bad in [json!({ "Cookie": "a" }), json!({ "Accept": "a\r\nb: c" }), json!({ "Accept": 1 })] {
            assert!(request_headers(bad.as_object()).is_err());
        }
        let kind = |t: &str| service_type(json!({ "type": t }).as_object().unwrap());
        assert_eq!(kind("_HTTP._tcp.").unwrap(), "_http._tcp");
        assert!(kind("http").is_err() && kind("_a._sctp").is_err());
        assert_eq!(json!(txt_record(b"\x03a=b\x01c\x09bad")), json!({ "a": "b", "c": "" }));
        assert_eq!(decode(b"\xe1", Some("text/html; charset=ISO-8859-2")), "á");
    }

    #[cfg(any(target_os = "macos", target_os = "linux"))]
    #[test]
    fn a_missing_service_is_not_found() {
        let started = discovery::start("test-app", "_barebone-none._tcp");
        // A Linux machine may have no Avahi.
        assert!(started.is_ok() || cfg!(target_os = "linux"));
        discovery::stop("test-app");
    }
}
