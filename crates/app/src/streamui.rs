//! The built-in torrent player window: a WebView2 <video> fed by
//! swiftget_engine::stream (our localhost range server). It is part of
//! ADM: it runs as a child process of ADM itself (`ADM.exe --stream-player`)
//! so it gets its own clean winit event loop — Slint already owns one on
//! the main thread, and a second one in the same process fails silently
//! (its error goes to a hidden console in release builds, so nothing
//! would ever appear on screen). The parent keeps the stream server +
//! Ticket alive while the child runs; closing the window stops the stream.

use std::sync::atomic::{AtomicBool, Ordering};
#[cfg(feature = "webview-player")]
use winit::event::WindowEvent;
#[cfg(feature = "webview-player")]
use winit::event_loop::{ActiveEventLoop, ControlFlow, EventLoop};
#[cfg(feature = "webview-player")]
use winit::window::Window;
#[cfg(feature = "webview-player")]
use wry::{WebContext, WebViewBuilder};

static CLOSING: AtomicBool = AtomicBool::new(false);

/// Validate that a `--stream-player` URL targets ADM's localhost stream server only.
pub fn valid_player_origin(url: &str) -> Option<String> {
    let parsed = url::Url::parse(url.trim()).ok()?;
    if parsed.scheme() != "http" {
        return None;
    }
    if parsed.host_str() != Some("127.0.0.1") {
        return None;
    }
    let port = parsed.port()?;
    if port < 1024 {
        return None;
    }
    Some(format!("http://127.0.0.1:{port}/"))
}

#[cfg(feature = "webview-player")]
struct App {
    window: Option<Window>,
    web_context: Option<WebContext>,
    webview: Option<wry::WebView>,
    title: String,
    url: String,
    origin: String,
}

#[cfg(feature = "webview-player")]
impl winit::application::ApplicationHandler for App {
    fn resumed(&mut self, event_loop: &ActiveEventLoop) {
        let attrs = Window::default_attributes()
            .with_title(&self.title)
            .with_inner_size(winit::dpi::LogicalSize::new(960.0, 580.0));
        let window = match event_loop.create_window(attrs) {
            Ok(w) => w,
            Err(e) => {
                crate::note(&format!("player window: {e:#}"));
                event_loop.exit();
                return;
            }
        };
        let data_dir = swiftget_engine::default_data_dir().join("webview2");
        let _ = std::fs::create_dir_all(&data_dir);
        let mut ctx = WebContext::new(Some(data_dir));
        let origin = self.origin.clone();
        let webview = match WebViewBuilder::new_with_web_context(&mut ctx)
            .with_url(&self.url)
            .with_navigation_handler(move |nav| nav.starts_with(&origin))
            .build(&window)
        {
            Ok(v) => v,
            Err(e) => {
                crate::note(&format!("player webview: {e:#}"));
                event_loop.exit();
                return;
            }
        };
        self.window = Some(window);
        self.web_context = Some(ctx);
        self.webview = Some(webview);
    }

    fn window_event(&mut self, event_loop: &ActiveEventLoop, _window_id: winit::window::WindowId, event: WindowEvent) {
        if let WindowEvent::CloseRequested = event {
            event_loop.exit();
        }
    }
}

/// Run the player window to the end. Called from main() in the child
/// process (`--stream-player <url> <title>`), before any Slint window.
#[cfg(feature = "webview-player")]
pub fn run_player(url: String, title: String) -> anyhow::Result<()> {
    let origin = valid_player_origin(&url)
        .ok_or_else(|| anyhow::anyhow!("refused player URL outside localhost stream server"))?;
    let event_loop = EventLoop::new()?;
    event_loop.set_control_flow(ControlFlow::Wait);
    let mut app = App { window: None, web_context: None, webview: None, title, url, origin };
    event_loop.run_app(&mut app)?;
    Ok(())
}

#[cfg(not(feature = "webview-player"))]
pub fn run_player(_url: String, _title: String) -> anyhow::Result<()> {
    anyhow::bail!("Built-in WebView2 player is not available in the Windows 7/8/8.1 build")
}

/// Ask all running player child windows to close (called when ADM exits).
pub fn close_all() {
    CLOSING.store(true, Ordering::SeqCst);
}

/// Open the player for `ticket` as a child process of ADM itself
/// (ADM.exe --stream-player), keeping `ticket` alive until the player
/// window closes.
#[cfg(feature = "webview-player")]
pub fn open_player(ticket: swiftget_engine::stream::Ticket) {
    let url = ticket.player_url.clone();
    let title = ticket.title.clone();
    std::thread::Builder::new()
        .name("adm-stream-player".into())
        .spawn(move || {
            let _ticket = ticket;
            let exe = match std::env::current_exe() {
                Ok(e) => e,
                Err(e) => {
                    crate::note(&format!("player: current exe: {e:#}"));
                    return;
                }
            };
            let child = std::process::Command::new(exe)
                .args(["--stream-player", &url, &title])
                .spawn();
            match child {
                Ok(mut c) => loop {
                    if CLOSING.load(Ordering::SeqCst) {
                        let _ = c.kill();
                        let _ = c.wait();
                        break;
                    }
                    match c.try_wait() {
                        Ok(Some(_)) => break,
                        Ok(None) => std::thread::sleep(std::time::Duration::from_millis(250)),
                        Err(e) => {
                            crate::note(&format!("player exited: {e:#}"));
                            break;
                        }
                    }
                },
                Err(e) => crate::note(&format!("player start: {e:#}")),
            }
        })
        .ok();
}

#[cfg(not(feature = "webview-player"))]
pub fn open_player(ticket: swiftget_engine::stream::Ticket) {
    let url = ticket.player_url.clone();
    if valid_player_origin(&url).is_none() {
        crate::note(&format!("player refused invalid URL: {url}"));
        return;
    }
    let _ = open::that_detached(&url);
    std::thread::Builder::new()
        .name("adm-stream-player".into())
        .spawn(move || {
            let _ticket = ticket;
            while !CLOSING.load(Ordering::SeqCst) {
                std::thread::sleep(std::time::Duration::from_millis(250));
            }
        })
        .ok();
}
