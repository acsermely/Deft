//! Installing websites and remembering them.
use crate::{
    catalog::Catalog,
    local,
    store::{read_optional, write_private, Cached},
    types::{App, Declared},
};
use regex::Regex;
use serde_json::Value;
use sha2::{Digest, Sha256};
use std::{
    collections::HashMap,
    path::PathBuf,
    sync::{Mutex, MutexGuard},
    time::{Duration, Instant},
};
use url::Url;

const MAX_BODY: u64 = 2 * 1024 * 1024;
const TIMEOUT: Duration = Duration::from_secs(15);
const MAX_REDIRECTS: usize = 10;
const MAX_NAME: usize = 60;
const MAX_REASON: usize = 200;

pub struct Registry {
    path: PathBuf,
    apps: Mutex<Cached<Vec<App>>>,
}

impl Registry {
    /// Reads `<data_dir>/apps.json` (missing = no apps).
    pub fn open(data_dir: PathBuf) -> Result<Self, String> {
        std::fs::create_dir_all(&data_dir)
            .map_err(|e| format!("Could not create {}: {e}", data_dir.display()))?;
        let path = data_dir.join("apps.json");
        let apps: Vec<App> = match read_optional(&path)? {
            None => Vec::new(),
            Some(text) => serde_json::from_str(&text)
                .map_err(|e| format!("{} is corrupt: {e}", path.display()))?,
        };
        Ok(Self { path, apps: Mutex::new(Cached::new(apps)) })
    }

    pub fn list(&self) -> Vec<App> {
        let mut list = self.lock().value.clone();
        list.sort_by(|a, b| a.name.cmp(&b.name));
        list
    }

    pub fn get(&self, id: &str) -> Option<App> {
        self.lock().value.iter().find(|a| a.id == id).cloned()
    }

    /// Adds or replaces the app with the same id, and saves.
    pub fn save(&self, app: App) -> Result<(), String> {
        self.change(|apps| match apps.iter_mut().find(|a| a.id == app.id) {
            Some(slot) => *slot = app,
            None => apps.push(app),
        })
    }

    pub fn remove(&self, id: &str) -> Result<(), String> {
        self.change(|apps| apps.retain(|a| a.id != id))
    }

    /// As the file says now: only Barebone itself writes it, but the web apps' processes read it too.
    fn lock(&self) -> MutexGuard<'_, Cached<Vec<App>>> {
        let mut apps = self.apps.lock().unwrap_or_else(|e| e.into_inner());
        apps.refresh(&self.path);
        apps
    }

    /// Applies `edit` to a copy, writes it, and keeps it only if the write worked.
    fn change(&self, edit: impl FnOnce(&mut Vec<App>)) -> Result<(), String> {
        let mut apps = self.lock();
        let mut next = apps.value.clone();
        edit(&mut next);
        let text = serde_json::to_vec_pretty(&next).map_err(|e| e.to_string())?;
        write_private(&self.path, &text)?;
        *apps = Cached::new(next);
        Ok(())
    }
}

/// Fetches the page at `address`, finds its web app manifest and reads the app from it. Installs nothing.
pub fn fetch_app(address: &str, catalog: &Catalog) -> Result<App, String> {
    fetch_app_with(address, &|id| catalog.is_known(id))
}

/// The app's icon as its manifest names it now: the largest PNG on the app's own site. None when there is none.
pub fn fetch_icon(app: &App) -> Option<Vec<u8>> {
    let (page, html) = fetch_text(&Url::parse(&app.start_url).ok()?).ok()?;
    let manifest = page.join(&manifest_href(&html)?).ok().filter(|url| origin(url) == origin(&page))?;
    let (manifest, text) = fetch_text(&manifest).ok()?;
    let icon = icon_url(&manifest, &text).filter(|url| origin(url) == app.origin)?;
    let (_, bytes) = fetch(&icon).ok()?;
    bytes.starts_with(b"\x89PNG").then_some(bytes)
}

fn icon_url(manifest_url: &Url, text: &str) -> Option<Url> {
    let json: Value = serde_json::from_str(text).ok()?;
    let size = |icon: &Value| -> u32 {
        let sizes = icon.get("sizes").and_then(Value::as_str).unwrap_or("");
        sizes.split(' ').filter_map(|s| s.split(['x', 'X']).next()?.parse().ok()).max().unwrap_or(0)
    };
    json.get("icons")?
        .as_array()?
        .iter()
        .filter_map(|icon| Some((size(icon), manifest_url.join(non_empty_str(icon.get("src"))?).ok()?)))
        .filter(|(_, url)| url.path().to_ascii_lowercase().ends_with(".png"))
        .max_by_key(|(size, _)| *size)
        .map(|(_, url)| url)
}

/// `fetch_app` without the catalog, so tests can run it against a local server.
fn fetch_app_with(address: &str, is_known: &dyn Fn(&str) -> bool) -> Result<App, String> {
    let start = normalize_address(address)?;
    let (page, html) = fetch_text(&start)?;
    let href = manifest_href(&html).ok_or("This site has no web app manifest")?;
    let manifest_url = page
        .join(&href)
        .map_err(|_| "The web app manifest address is not valid".to_string())?;
    // Before asking for it: the page must not choose what else Barebone fetches.
    same_site(&manifest_url, &page)?;
    let (manifest_final, text) = fetch_text(&manifest_url)?;
    app_from_manifest(&page, &manifest_final, &text, is_known, false)
}

/// How often an open website's manifest is read again: once per app in this long.
pub const REFRESH_EVERY: Duration = Duration::from_secs(10 * 60);

/// When each app's manifest was last read again. In memory: after a restart of the service the next open reads again.
#[derive(Default)]
pub struct RefreshTimes(Mutex<HashMap<String, Instant>>);

impl RefreshTimes {
    /// True, and remembered, when app `id` may be read again at `now`.
    pub fn take(&self, id: &str, now: Instant) -> bool {
        let mut times = self.0.lock().unwrap_or_else(|e| e.into_inner());
        if times.get(id).is_some_and(|last| now.duration_since(*last) < REFRESH_EVERY) {
            return false;
        }
        times.insert(id.to_string(), now);
        true
    }
}

/// The installed website app as its site says now, for a refresh. The id, scope and origin stay the installed ones.
/// The name and capabilities follow the manifest, and the start address follows only inside the installed scope. A
/// capability this build does not know, or one without a reason, is left out: an install still refuses it. Any error
/// leaves the installed app as it is. Agent-made apps are not read from a website.
pub fn refetch(app: &App, catalog: &Catalog) -> Result<App, String> {
    refetch_with(app, &|id| catalog.is_known(id))
}

fn refetch_with(app: &App, is_known: &dyn Fn(&str) -> bool) -> Result<App, String> {
    if local::slug_of(&app.origin).is_some() {
        return Err("apps the Agent made are not read from a website".into());
    }
    let start = Url::parse(&app.start_url).map_err(|_| "The installed address is not valid".to_string())?;
    let (page, html) = fetch_text(&start)?;
    if origin(&page) != app.origin {
        return Err(format!("{start} now leads to another site"));
    }
    let href = manifest_href(&html).ok_or("This site has no web app manifest")?;
    let manifest_url = page
        .join(&href)
        .map_err(|_| "The web app manifest address is not valid".to_string())?;
    same_site(&manifest_url, &page)?;
    let (manifest_final, text) = fetch_text(&manifest_url)?;
    let read = app_from_manifest(&page, &manifest_final, &text, is_known, true)?;
    let start_url = if read.start_url.starts_with(&app.scope) { read.start_url } else { app.start_url.clone() };
    Ok(App {
        id: app.id.clone(),
        name: read.name,
        start_url,
        scope: app.scope.clone(),
        origin: app.origin.clone(),
        capabilities: read.capabilities,
    })
}

/// The website an install link names: `https://barebone.dev/i#src=<url>`, or `barebone://install?src=<url>`, which that
/// page opens from a browser. None when `link` is neither. A page wrote
/// the link, so it must not make Barebone fetch from this machine or the local network.
pub fn install_link(link: &str) -> Option<Result<String, String>> {
    let url = Url::parse(link).ok()?;
    let params = match (url.scheme(), url.host_str(), url.path()) {
        ("https", Some("barebone.dev"), "/i" | "/i/") => url.fragment(),
        ("barebone", Some("install"), "" | "/") => url.query(),
        _ => return None,
    };
    let src = url::form_urlencoded::parse(params.unwrap_or("").as_bytes())
        .find(|(key, _)| key == "src")
        .map(|(_, value)| value.into_owned())
        .unwrap_or_default();
    let public = Url::parse(&src).is_ok_and(|u| {
        u.scheme() == "https"
            && u.domain().is_some_and(|d| d != "localhost" && !d.ends_with(".localhost") && !d.ends_with(".local"))
    });
    Some(if public { Ok(src) } else { Err("This install link has no valid https address".into()) })
}

/// Trims the address, adds https:// when there is no scheme, and checks the result.
fn normalize_address(address: &str) -> Result<Url, String> {
    let trimmed = address.trim();
    if trimmed.is_empty() {
        return Err("Enter a web address".into());
    }
    let full = if trimmed.contains("://") { trimmed.to_string() } else { format!("https://{trimmed}") };
    let url = Url::parse(&full).map_err(|e| format!("Not a valid address: {e}"))?;
    check_url(&url)?;
    Ok(url)
}

/// https everywhere; plain http only to this machine.
fn check_url(url: &Url) -> Result<(), String> {
    if !url.username().is_empty() || url.password().is_some() {
        return Err("Addresses with a username or password are refused".into());
    }
    let host = url.host_str().unwrap_or("");
    match url.scheme() {
        "https" => Ok(()),
        "http" if host == "localhost" || host == "127.0.0.1" || host.ends_with(".localhost") => Ok(()),
        other => Err(format!("Only https addresses can be installed (got {other}: {url})")),
    }
}

/// `check_url`, and a website never sends Barebone on to a plain http server on this machine.
fn check_hop(start: &Url, url: &Url) -> Result<(), String> {
    check_url(url)?;
    if start.scheme() == "https" && url.scheme() != "https" {
        return Err(format!("{start} redirects to an address that is not https"));
    }
    Ok(())
}

/// GETs `start`, following redirects itself so each hop is checked before it is requested.
/// Returns the final URL and the body text.
fn fetch_text(start: &Url) -> Result<(Url, String), String> {
    let (url, bytes) = fetch(start)?;
    Ok((url, String::from_utf8_lossy(&bytes).into_owned()))
}

fn fetch(start: &Url) -> Result<(Url, Vec<u8>), String> {
    let agent: ureq::Agent = ureq::Agent::config_builder()
        .timeout_global(Some(TIMEOUT))
        .max_redirects(0)
        .http_status_as_error(false)
        .build()
        .into();
    let mut url = start.clone();
    for _ in 0..=MAX_REDIRECTS {
        check_hop(start, &url)?;
        let mut response = agent
            .get(url.as_str())
            .call()
            .map_err(|e| format!("Could not load {url}: {e}"))?;
        let status = response.status().as_u16();
        if (300..400).contains(&status) {
            let location = response
                .headers()
                .get("location")
                .and_then(|v| v.to_str().ok())
                .ok_or_else(|| format!("{url} redirects without a location"))?;
            url = url.join(location).map_err(|_| "A redirect goes to an invalid address".to_string())?;
            continue;
        }
        if !(200..300).contains(&status) {
            return Err(format!("{url} answered with HTTP {status}"));
        }
        let bytes = response
            .body_mut()
            .with_config()
            .limit(MAX_BODY)
            .read_to_vec()
            .map_err(|e| format!("Could not read {url}: {e}"))?;
        return Ok((url, bytes));
    }
    Err("Too many redirects".into())
}

/// The href of the first `<link>` whose rel holds the word `manifest`.
fn manifest_href(html: &str) -> Option<String> {
    let link = Regex::new(r"(?is)<link\s([^>]*)>").unwrap();
    let found = link.captures_iter(html).find_map(|caps| {
        let attrs = caps.get(1)?.as_str();
        let rel = attr(attrs, "rel")?;
        let href = attr(attrs, "href").filter(|h| !h.is_empty())?;
        rel.split_ascii_whitespace()
            .any(|word| word.eq_ignore_ascii_case("manifest"))
            .then_some(href)
    });
    found
}

/// Value of one attribute in a tag's attribute text, quoted in either style or bare.
fn attr(attrs: &str, name: &str) -> Option<String> {
    let re = Regex::new(&format!(r#"(?is)(?:^|\s){name}\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s"'>]+))"#)).unwrap();
    let caps = re.captures(attrs)?;
    caps.get(1)
        .or(caps.get(2))
        .or(caps.get(3))
        .map(|m| m.as_str().trim().to_string())
}

fn same_site(manifest: &Url, page: &Url) -> Result<(), String> {
    if origin(manifest) == origin(page) { Ok(()) } else { Err("The web app manifest must be on the same site as the page".into()) }
}

/// Builds the app from the page it was linked from and the manifest text. No network, no catalog. `skip_unknown`: see
/// [`declared_capabilities`].
fn app_from_manifest(
    page: &Url,
    manifest_url: &Url,
    text: &str,
    is_known: &dyn Fn(&str) -> bool,
    skip_unknown: bool,
) -> Result<App, String> {
    same_site(manifest_url, page)?;
    let json: Value =
        serde_json::from_str(text).map_err(|_| "The web app manifest is not valid JSON".to_string())?;
    let obj = json.as_object().ok_or("The web app manifest is not a JSON object")?;

    let text_field = |key: &str| {
        obj.get(key)
            .and_then(Value::as_str)
            .map(|s| clean_text(s, MAX_NAME))
            .filter(|s| !s.is_empty())
    };
    let host = page.host_str().unwrap_or("").to_string();
    let name = text_field("short_name").or_else(|| text_field("name")).unwrap_or(host);

    let start_url = match non_empty_str(obj.get("start_url")) {
        Some(s) => manifest_url.join(s).map_err(|_| "start_url is not a valid address".to_string())?,
        None => page.clone(),
    };
    if origin(&start_url) != origin(page) {
        return Err("start_url is on another site than the page".into());
    }

    // Default scope: the start URL's folder, without its query or fragment.
    let mut folder = start_url.clone();
    folder.set_query(None);
    folder.set_fragment(None);
    let default_scope = folder.join("./").map_err(|e| e.to_string())?;
    // A scope on another site, or one the start URL is not inside, is ignored.
    let scope = non_empty_str(obj.get("scope"))
        .and_then(|s| manifest_url.join(s).ok())
        .filter(|s| origin(s) == origin(page) && start_url.as_str().starts_with(s.as_str()))
        .unwrap_or(default_scope);

    let capabilities = declared_capabilities(obj.get("barebone"), is_known, skip_unknown)?;

    Ok(App {
        id: app_id(scope.as_str()),
        name,
        start_url: start_url.to_string(),
        scope: scope.to_string(),
        origin: origin(&start_url),
        capabilities,
    })
}

/// `skip_unknown` (a refresh): an unknown capability, or one without a reason, is left out instead of refusing the app,
/// so one new capability does not block the others. An install refuses it.
pub(crate) fn declared_capabilities(
    barebone: Option<&Value>,
    is_known: &dyn Fn(&str) -> bool,
    skip_unknown: bool,
) -> Result<Vec<Declared>, String> {
    let Some(list) = barebone.and_then(|b| b.get("capabilities")) else {
        return Ok(Vec::new());
    };
    let items = list.as_array().ok_or("barebone.capabilities must be a list")?;
    let mut out: Vec<Declared> = Vec::new();
    for item in items {
        let id = item.get("id").and_then(Value::as_str).unwrap_or("").trim();
        let reason = clean_text(item.get("reason").and_then(Value::as_str).unwrap_or(""), MAX_REASON);
        let problem = if !is_known(id) {
            Some(format!("This app asks for an unknown capability: {id:?}"))
        } else if reason.is_empty() {
            Some(format!("The capability {id} needs a reason"))
        } else {
            None
        };
        if let Some(problem) = problem {
            if skip_unknown {
                continue;
            }
            return Err(problem);
        }
        if out.iter().any(|d| d.id == id) {
            continue;
        }
        out.push(Declared { id: id.to_string(), reason });
    }
    Ok(out)
}

/// Removes control characters, trims, and cuts to `max` characters.
fn clean_text(s: &str, max: usize) -> String {
    let kept: String = s.chars().filter(|c| !c.is_control()).collect();
    kept.trim().chars().take(max).collect()
}

fn non_empty_str(value: Option<&Value>) -> Option<&str> {
    value.and_then(Value::as_str).filter(|s| !s.trim().is_empty())
}

fn origin(url: &Url) -> String {
    local::origin(url)
}

/// Hex of the first 16 bytes of sha256(scope).
pub fn app_id(scope: &str) -> String {
    let digest = Sha256::digest(scope.as_bytes());
    digest[..16].iter().map(|b| format!("{b:02x}")).collect()
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::{
        io::{BufRead, BufReader, Write},
        net::TcpListener,
        thread,
    };

    fn app(id: &str, name: &str) -> App {
        App {
            id: id.into(),
            name: name.into(),
            start_url: "https://a.test/".into(),
            scope: "https://a.test/".into(),
            origin: "https://a.test".into(),
            capabilities: vec![],
        }
    }

    fn known(id: &str) -> bool {
        id.starts_with("files.")
    }

    #[test]
    fn install_link_from_a_browser() {
        let link = "barebone://install?src=https%3A%2F%2Fa.app%2Fx%2F";
        assert_eq!(install_link(link), Some(Ok("https://a.app/x/".into())));
        assert!(install_link("barebone://install?src=http%3A%2F%2Flocalhost%2F").unwrap().is_err());
        assert!(install_link("barebone://install").unwrap().is_err());
        assert_eq!(install_link("barebone://open?src=https%3A%2F%2Fa.app%2F"), None);
    }

    #[test]
    fn https_never_redirects_to_this_machine() {
        let url = |s| Url::parse(s).unwrap();
        assert!(check_hop(&url("https://a.test/"), &url("http://localhost:3000/")).is_err());
        assert!(check_hop(&url("https://a.test/"), &url("https://www.a.test/")).is_ok());
        assert!(check_hop(&url("http://localhost/"), &url("http://localhost/app")).is_ok());
    }

    #[test]
    fn largest_png_icon() {
        let text = r#"{"icons":[{"src":"a.png","sizes":"48x48 96x96"},{"src":"i/b.png","sizes":"512x512"},{"src":"c.svg","sizes":"any"}]}"#;
        assert_eq!(icon_url(&manifest_url(), text).unwrap().as_str(), "https://apps.example/files/i/b.png");
        assert_eq!(icon_url(&manifest_url(), "{}"), None);
    }

    fn page() -> Url {
        Url::parse("https://apps.example/files/index.html").unwrap()
    }

    fn manifest_url() -> Url {
        Url::parse("https://apps.example/files/manifest.json").unwrap()
    }

    fn read(json: &str) -> Result<App, String> {
        app_from_manifest(&page(), &manifest_url(), json, &known, false)
    }

    #[test]
    fn registry_saves_replaces_and_reloads() {
        let dir = tempfile::tempdir().unwrap();
        let registry = Registry::open(dir.path().join("data")).unwrap();
        registry.save(app("b", "Beta")).unwrap();
        registry.save(app("a", "Alpha")).unwrap();
        registry.save(app("b", "Beta 2")).unwrap();
        drop(registry);

        let registry = Registry::open(dir.path().join("data")).unwrap();
        let names: Vec<String> = registry.list().into_iter().map(|a| a.name).collect();
        assert_eq!(names, vec!["Alpha", "Beta 2"]);
        assert_eq!(registry.get("b").unwrap().name, "Beta 2");
        registry.remove("a").unwrap();
        assert!(registry.get("a").is_none());
        let mode = std::fs::metadata(dir.path().join("data/apps.json")).unwrap().permissions();
        use std::os::unix::fs::PermissionsExt;
        assert_eq!(mode.mode() & 0o777, 0o600);
    }

    #[test]
    fn corrupt_apps_file_is_an_error() {
        let dir = tempfile::tempdir().unwrap();
        std::fs::write(dir.path().join("apps.json"), "[oops").unwrap();
        assert!(Registry::open(dir.path().to_path_buf()).is_err());
        assert_eq!(std::fs::read_to_string(dir.path().join("apps.json")).unwrap(), "[oops");
    }

    #[test]
    fn address_gets_https_and_local_http_is_allowed() {
        assert_eq!(normalize_address("  example.com/app ").unwrap().as_str(), "https://example.com/app");
        assert!(normalize_address("http://localhost:8080/").is_ok());
        assert!(normalize_address("http://127.0.0.1/").is_ok());
        assert!(normalize_address("http://files.localhost/").is_ok());
        assert!(normalize_address("http://example.com/").is_err());
        assert!(normalize_address("http://localhost.example.com/").is_err());
        assert!(normalize_address("ftp://example.com/").is_err());
        assert!(normalize_address("https://user:pw@example.com/").is_err());
        assert!(normalize_address("https://user@example.com/").is_err());
        assert!(normalize_address("   ").is_err());
    }

    #[test]
    fn finds_manifest_link_in_any_attribute_order() {
        let html = r#"<head><link href="icon.png" rel="icon">
            <LINK type='x' rel='alternate  manifest' href='/m.json'></head>"#;
        assert_eq!(manifest_href(html).as_deref(), Some("/m.json"));
        let bare = "<link rel=manifest href=m.json>";
        assert_eq!(manifest_href(bare).as_deref(), Some("m.json"));
        assert_eq!(manifest_href("<link data-href=x rel=manifest href=y>").as_deref(), Some("y"));
        assert_eq!(manifest_href("<link rel=icon href=x>"), None);
        assert_eq!(manifest_href("<link rel=manifest href=>"), None);
    }

    #[test]
    fn name_comes_from_short_name_then_name_then_host() {
        assert_eq!(read(r#"{"short_name":"S","name":"Long"}"#).unwrap().name, "S");
        assert_eq!(read(r#"{"name":"  Long\u0007 name  "}"#).unwrap().name, "Long name");
        assert_eq!(read(r#"{}"#).unwrap().name, "apps.example");
        let long = "x".repeat(80);
        assert_eq!(read(&format!(r#"{{"name":"{long}"}}"#)).unwrap().name.chars().count(), 60);
    }

    #[test]
    fn start_url_and_scope_defaults() {
        let a = read(r#"{}"#).unwrap();
        assert_eq!(a.start_url, "https://apps.example/files/index.html");
        assert_eq!(a.scope, "https://apps.example/files/");
        assert_eq!(a.origin, "https://apps.example");

        let a = read(r#"{"start_url":"./main.html?x=1#top","scope":"./"}"#).unwrap();
        assert_eq!(a.start_url, "https://apps.example/files/main.html?x=1#top");
        assert_eq!(a.scope, "https://apps.example/files/");

        // Scope on another origin, or one the start URL is outside of: default is used.
        let a = read(r#"{"start_url":"./a/b.html","scope":"https://other.example/"}"#).unwrap();
        assert_eq!(a.scope, "https://apps.example/files/a/");
        let a = read(r#"{"start_url":"./a/b.html","scope":"../elsewhere/"}"#).unwrap();
        assert_eq!(a.scope, "https://apps.example/files/a/");
        // A narrower scope that still contains the start URL is kept.
        let a = read(r#"{"start_url":"./a/b.html","scope":"./a/"}"#).unwrap();
        assert_eq!(a.scope, "https://apps.example/files/a/");
    }

    #[test]
    fn start_url_must_stay_on_the_page_site() {
        assert!(read(r#"{"start_url":"https://other.example/"}"#).is_err());
        assert!(read(r#"{"start_url":"http://apps.example/"}"#).is_err());
    }

    #[test]
    fn manifest_must_be_on_the_page_site() {
        let other = Url::parse("https://cdn.example/manifest.json").unwrap();
        assert!(app_from_manifest(&page(), &other, "{}", &known, false).is_err());
    }

    #[test]
    fn id_is_hex_of_sha256_of_scope() {
        let a = read(r#"{}"#).unwrap();
        let digest = Sha256::digest(b"https://apps.example/files/");
        let expected: String = digest[..16].iter().map(|b| format!("{b:02x}")).collect();
        assert_eq!(a.id, expected);
        assert_eq!(a.id.len(), 32);
    }

    #[test]
    fn capabilities_are_checked_and_deduplicated() {
        let a = read(r#"{"barebone":{"capabilities":[
            {"id":"files.read","reason":"  Read files  "},
            {"id":"files.read","reason":"again"},
            {"id":"files.write","reason":"Write"}]}}"#)
        .unwrap();
        let ids: Vec<(&str, &str)> = a.capabilities.iter().map(|d| (d.id.as_str(), d.reason.as_str())).collect();
        assert_eq!(ids, vec![("files.read", "Read files"), ("files.write", "Write")]);

        let err = read(r#"{"barebone":{"capabilities":[{"id":"nope.x","reason":"r"}]}}"#).unwrap_err();
        assert!(err.contains("nope.x"), "{err}");
        let err = read(r#"{"barebone":{"capabilities":[{"id":"files.read","reason":"  "}]}}"#).unwrap_err();
        assert!(err.contains("files.read"), "{err}");
        assert!(read(r#"{"barebone":{"capabilities":"files.read"}}"#).is_err());
        assert!(read(r#"{"barebone":{}}"#).unwrap().capabilities.is_empty());
    }

    #[test]
    fn long_reasons_are_cut_to_200_characters() {
        let long = "r".repeat(300);
        let a = read(&format!(r#"{{"barebone":{{"capabilities":[{{"id":"files.read","reason":"{long}"}}]}}}}"#)).unwrap();
        assert_eq!(a.capabilities[0].reason.chars().count(), 200);
    }

    #[test]
    fn invalid_manifest_json_is_an_error() {
        assert!(read("not json").is_err());
        assert!(read("[1,2]").is_err());
    }

    /// Serves `routes` (path, raw response) to the next requests, one per connection.
    fn serve(routes: Vec<(&'static str, String)>) -> String {
        let listener = TcpListener::bind("127.0.0.1:0").unwrap();
        let base = format!("http://{}", listener.local_addr().unwrap());
        thread::spawn(move || {
            for stream in listener.incoming().take(routes.len()) {
                let Ok(mut stream) = stream else { continue };
                let mut reader = BufReader::new(stream.try_clone().unwrap());
                let mut request = String::new();
                reader.read_line(&mut request).unwrap();
                loop {
                    let mut line = String::new();
                    if reader.read_line(&mut line).unwrap_or(0) == 0 || line == "\r\n" {
                        break;
                    }
                }
                let path = request.split_whitespace().nth(1).unwrap_or("/").to_string();
                let reply = routes
                    .iter()
                    .find(|(p, _)| *p == path)
                    .map(|(_, r)| r.clone())
                    .unwrap_or_else(|| raw("404 Not Found", "", ""));
                let _ = stream.write_all(reply.as_bytes());
            }
        });
        base
    }

    fn raw(status: &str, headers: &str, body: &str) -> String {
        format!("HTTP/1.1 {status}\r\n{headers}Content-Length: {}\r\nConnection: close\r\n\r\n{body}", body.len())
    }

    #[test]
    fn fetch_reads_page_then_manifest_from_a_local_server() {
        let html = "<html><head><link rel=\"icon\" href=\"i.png\">\
                    <link href=\"m.json\" rel=\"manifest\"></head></html>";
        let manifest = r#"{"name":"Demo","barebone":{"capabilities":[{"id":"files.read","reason":"Read"}]}}"#;
        let base = serve(vec![
            ("/", raw("200 OK", "Content-Type: text/html\r\n", html)),
            ("/m.json", raw("200 OK", "Content-Type: application/json\r\n", manifest)),
        ]);
        let app = fetch_app_with(&format!("{base}/"), &known).unwrap();
        assert_eq!(app.name, "Demo");
        assert_eq!(app.origin, base);
        assert_eq!(app.start_url, format!("{base}/"));
        assert_eq!(app.scope, format!("{base}/"));
        assert_eq!(app.capabilities, vec![Declared { id: "files.read".into(), reason: "Read".into() }]);
    }

    #[test]
    fn fetch_refuses_a_redirect_to_plain_http_before_requesting_it() {
        let base = serve(vec![(
            "/start",
            raw("302 Found", "Location: http://example.com/\r\n", ""),
        )]);
        let err = fetch_app_with(&format!("{base}/start"), &known).unwrap_err();
        assert!(err.contains("Only https"), "{err}");
    }

    #[test]
    fn fetch_reports_a_page_without_manifest() {
        let base = serve(vec![("/", raw("200 OK", "", "<html></html>"))]);
        let err = fetch_app_with(&format!("{base}/"), &known).unwrap_err();
        assert_eq!(err, "This site has no web app manifest");
    }

    #[test]
    fn install_links_name_public_https_sites_only() {
        let link = |src: &str| install_link(&format!("https://barebone.dev/i#src={src}"));
        assert_eq!(link("https%3A%2F%2Fa.example%2F"), Some(Ok("https://a.example/".into())));
        for bad in ["", "http%3A%2F%2Fa.example", "https%3A%2F%2Flocalhost", "https%3A%2F%2F192.168.1.1", "https%3A%2F%2Fnas.local"] {
            assert!(matches!(link(bad), Some(Err(_))), "{bad}");
        }
        assert_eq!(install_link("https://barebone.dev/docs"), None);
        assert_eq!(install_link("https://evil.example/i#src=https%3A%2F%2Fa.example"), None);
    }

    /// The app as an install saved it: the id, scope and origin are the installed ones.
    fn installed(base: &str, scope: &str) -> App {
        App {
            id: "keep".into(),
            name: "Old".into(),
            start_url: format!("{base}{scope}"),
            scope: format!("{base}{scope}"),
            origin: base.into(),
            capabilities: vec![Declared { id: "files.read".into(), reason: "Read".into() }],
        }
    }

    /// A site at the root whose manifest is `manifest`.
    fn site(manifest: &str) -> Vec<(&'static str, String)> {
        let html = "<html><head><link rel=\"manifest\" href=\"m.json\"></head></html>";
        vec![("/", raw("200 OK", "", html)), ("/m.json", raw("200 OK", "", manifest))]
    }

    #[test]
    fn refresh_follows_name_and_capabilities_of_the_manifest() {
        let manifest = r#"{"name":"New name","barebone":{"capabilities":[{"id":"files.write","reason":"Write"}]}}"#;
        let base = serve(site(manifest));
        let before = installed(&base, "/");
        let now = refetch_with(&before, &known).unwrap();
        assert_eq!(now.name, "New name");
        // Added ones come, and the one the manifest no longer has goes.
        assert_eq!(now.capabilities, vec![Declared { id: "files.write".into(), reason: "Write".into() }]);
        assert_eq!((now.id, now.scope, now.origin), (before.id, before.scope, before.origin));
        assert_eq!(now.start_url, format!("{base}/"));
    }

    #[test]
    fn refresh_skips_unknown_capabilities_and_install_still_refuses_them() {
        let manifest = r#"{"barebone":{"capabilities":[
            {"id":"nope.x","reason":"r"},
            {"id":"files.write","reason":"Write"},
            {"id":"files.read","reason":"  "}]}}"#;
        let base = serve(site(manifest));
        let now = refetch_with(&installed(&base, "/"), &known).unwrap();
        assert_eq!(now.capabilities, vec![Declared { id: "files.write".into(), reason: "Write".into() }]);
        assert!(read(manifest).is_err());
    }

    #[test]
    fn refresh_keeps_the_installed_scope_and_a_start_address_outside_it() {
        // Installed under /app/: the manifest names another scope and a start address outside it.
        let manifest = r#"{"scope":"/","start_url":"/other.html"}"#;
        let html = "<html><head><link rel=\"manifest\" href=\"m.json\"></head></html>";
        let base = serve(vec![("/app/", raw("200 OK", "", html)), ("/app/m.json", raw("200 OK", "", manifest))]);
        let now = refetch_with(&installed(&base, "/app/"), &known).unwrap();
        assert_eq!(now.id, "keep");
        assert_eq!(now.scope, format!("{base}/app/"));
        assert_eq!(now.start_url, format!("{base}/app/"));
    }

    #[test]
    fn refresh_moves_the_start_address_inside_the_scope() {
        let manifest = r#"{"start_url":"./next.html"}"#;
        let html = "<html><head><link rel=\"manifest\" href=\"m.json\"></head></html>";
        let base = serve(vec![("/app/", raw("200 OK", "", html)), ("/app/m.json", raw("200 OK", "", manifest))]);
        let now = refetch_with(&installed(&base, "/app/"), &known).unwrap();
        assert_eq!(now.start_url, format!("{base}/app/next.html"));
    }

    #[test]
    fn refresh_that_fails_changes_nothing() {
        let before = installed("http://127.0.0.1:1", "/");
        let offline = refetch_with(&before, &known);
        assert!(offline.is_err());

        let base = serve(vec![("/", raw("404 Not Found", "", ""))]);
        assert!(refetch_with(&installed(&base, "/"), &known).is_err());

        let base = serve(site("not json"));
        assert!(refetch_with(&installed(&base, "/"), &known).is_err());

        let base = serve(vec![("/", raw("200 OK", "", "<html></html>"))]);
        assert_eq!(refetch_with(&installed(&base, "/"), &known).unwrap_err(), "This site has no web app manifest");
    }

    #[test]
    fn refresh_refuses_another_origin() {
        let base = serve(site(r#"{"name":"x"}"#));
        let mut before = installed(&base, "/");
        before.origin = "https://elsewhere.example".into();
        let err = refetch_with(&before, &known).unwrap_err();
        assert!(err.contains("another site"), "{err}");
    }

    #[test]
    fn agent_made_apps_are_not_refetched() {
        let mut before = installed("barebone-app://notes", "/");
        before.origin = "barebone-app://notes".into();
        assert!(refetch_with(&before, &known).is_err());
    }

    #[test]
    fn refresh_is_allowed_once_per_ten_minutes_per_app() {
        let times = RefreshTimes::default();
        let t0 = Instant::now();
        assert!(times.take("a", t0));
        assert!(!times.take("a", t0 + Duration::from_secs(9 * 60)));
        assert!(times.take("b", t0 + Duration::from_secs(1)));
        assert!(times.take("a", t0 + REFRESH_EVERY));
        assert!(!times.take("a", t0 + REFRESH_EVERY + Duration::from_secs(1)));
    }
}
