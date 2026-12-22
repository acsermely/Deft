//! Prints whether service workers and the Cache API work for a website in the system webview.
//! Usage: cargo run --example offline -- https://site
use tao::{event::{Event, StartCause}, event_loop::{ControlFlow, EventLoopBuilder}, window::WindowBuilder};

const CHECK: &str = r#"
addEventListener('load', async () => {
  const out = { secure: isSecureContext, api: 'serviceWorker' in navigator, caches: typeof caches };
  try {
    if (out.api) {
      const ready = navigator.serviceWorker.ready.then((r) => r.active.state);
      out.worker = await Promise.race([ready, new Promise((r) => setTimeout(r, 10000, 'none'))]);
      out.saved = await caches.keys();
    }
  } catch (e) { out.error = String(e); }
  window.ipc.postMessage(JSON.stringify(out));
});"#;

fn main() {
    let url = std::env::args().nth(1).expect("a web address");
    let event_loop = EventLoopBuilder::<String>::with_user_event().build();
    let proxy = event_loop.create_proxy();
    let window = WindowBuilder::new().build(&event_loop).unwrap();
    let webview = wry::WebViewBuilder::new()
        .with_initialization_script(CHECK)
        .with_ipc_handler(move |m| { let _ = proxy.send_event(m.body().clone()); })
        .with_url(url)
        .build(&window)
        .unwrap();
    event_loop.run(move |event, _, flow| {
        let _ = &webview;
        match event {
            Event::NewEvents(StartCause::Init) => {
                *flow = ControlFlow::WaitUntil(std::time::Instant::now() + std::time::Duration::from_secs(30));
            }
            Event::NewEvents(StartCause::ResumeTimeReached { .. }) => { println!("no answer"); *flow = ControlFlow::Exit; }
            Event::UserEvent(m) => { println!("{m}"); *flow = ControlFlow::Exit; }
            _ => {}
        }
    });
}
