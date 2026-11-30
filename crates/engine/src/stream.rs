//! "Watch a torrent inside ADM": librqbit downloads pieces from peers
//! on demand and this serves one file of it to the ADM player window on
//! this computer only (127.0.0.1, random token per stream). A seek jumps
//! to that spot at once: reading a range makes the engine fetch those
//! pieces first (32 MB look-ahead), so scrubbing is fast like in a
//! streaming service.

use crate::sync::LockOk;
use std::collections::{HashMap, HashSet};
use std::io::SeekFrom;
use std::num::NonZeroU32;
use std::path::PathBuf;
use std::sync::{Arc, Mutex};

use librqbit::api::TorrentIdOrHash;
use librqbit::storage::StorageFactoryExt;
use librqbit::{
    AddTorrent, AddTorrentOptions, AddTorrentResponse, ListenerMode, ListenerOptions, Session,
    SessionOptions,
};
use librqbit_core::hash_id::Id20;
use tokio::io::{AsyncReadExt, AsyncSeekExt, AsyncWriteExt};
use tokio::net::{TcpListener, TcpStream};

/// One stream at a time is plenty: the player window plays one file.
struct Entry {
    handle: Arc<librqbit::ManagedTorrent>,
    info_hash: Id20,
    file_id: usize,
    file_len: u64,
    content_type: String,
    subtitles: Vec<(String, String, String)>,
}

/// One subtitle file of the torrent, served as WebVTT.
struct SubEntry {
    handle: Arc<librqbit::ManagedTorrent>,
    file_id: usize,
}

/// One subtitle track the player window can show.
pub struct SubTrack {
    pub url: String,
    pub label: String,
    pub srclang: String,
}

type Table = Arc<Mutex<HashMap<String, Arc<Entry>>>>;
type SubTable = Arc<Mutex<HashMap<String, Arc<SubEntry>>>>;
type ServerState = (u16, Table, SubTable, tokio::runtime::Handle);
static SERVER: Mutex<Option<ServerState>> = Mutex::new(None);
static SESSION: tokio::sync::OnceCell<Arc<Session>> = tokio::sync::OnceCell::const_new();
static LIMITS: Mutex<(u64, u64)> = Mutex::new((0, 0));

const MAX_SUBTITLE_BYTES: u64 = 10 << 20;

/// Number of active built-in torrent streams.
pub fn active_count() -> usize {
    SERVER
        .lock_ok()
        .as_ref()
        .map(|(_, table, _, _)| table.lock_ok().len())
        .unwrap_or(0)
}

/// Apply global download/upload speed limits (bytes/s, 0 = unlimited) to the
/// stream session as well.
pub fn set_limits(down: u64, up: u64) {
    *LIMITS.lock_ok() = (down, up);
    if let Some(session) = SESSION.get() {
        let bps = |b: u64| NonZeroU32::new(b.min(u32::MAX as u64) as u32);
        if session.ratelimits.get_download_bps() != bps(down) {
            session.ratelimits.set_download_bps(bps(down));
        }
        if session.ratelimits.get_upload_bps() != bps(up) {
            session.ratelimits.set_upload_bps(bps(up));
        }
    }
}

/// A stream address of ours; it stops working when this goes.
pub struct Ticket {
    pub url: String,
    /// The full player page (same localhost server, same origin as the video).
    pub player_url: String,
    pub title: String,
    pub file_len: u64,
    pub subtitles: Vec<SubTrack>,
    token: String,
    info_hash: Id20,
    session: Arc<Session>,
    rt: tokio::runtime::Handle,
    table: Table,
    sub_table: SubTable,
    sub_tokens: Vec<String>,
}

impl Drop for Ticket {
    fn drop(&mut self) {
        let still_used = {
            let mut tbl = self.table.lock_ok();
            tbl.remove(&self.token);
            tbl.values().any(|e| e.info_hash == self.info_hash)
        };
        {
            let mut subs = self.sub_table.lock_ok();
            for t in &self.sub_tokens {
                subs.remove(t);
            }
        }
        if !still_used {
            let sess = self.session.clone();
            let hash = self.info_hash;
            self.rt.spawn(async move {
                let _ = sess.delete(TorrentIdOrHash::Hash(hash), true).await;
            });
        }
    }
}

fn stream_dir() -> PathBuf {
    if let Some(p) = directories::ProjectDirs::from("com", "ZieDev", "ADM") {
        let dir = p.data_dir().join("torrent-stream");
        let _ = std::fs::create_dir_all(&dir);
        return dir;
    }
    std::env::temp_dir().join("adm-torrent-stream")
}

async fn session() -> anyhow::Result<Arc<Session>> {
    SESSION
        .get_or_try_init(|| async {
            let dir = stream_dir();
            // Clear stale streamed files from an earlier crash
            if let Ok(rd) = std::fs::read_dir(&dir) {
                for entry in rd.flatten() {
                    let p = entry.path();
                    if p.is_dir() {
                        let _ = std::fs::remove_dir_all(&p);
                    } else {
                        let _ = std::fs::remove_file(&p);
                    }
                }
            }
            let v4 = std::net::TcpListener::bind((std::net::Ipv6Addr::UNSPECIFIED, 0)).is_err();
            let trackers: HashSet<url::Url> = crate::torrent::PUBLIC_TRACKERS
                .iter()
                .filter_map(|t| url::Url::parse(t).ok())
                .collect();
            let opts = SessionOptions {
                fastresume: false,
                persistence: None,
                listen: Some(ListenerOptions {
                    mode: ListenerMode::TcpOnly,
                    enable_upnp_port_forwarding: false,
                    listen_addr: if v4 {
                        (std::net::Ipv4Addr::UNSPECIFIED, 0).into()
                    } else {
                        (std::net::Ipv6Addr::UNSPECIFIED, 0).into()
                    },
                    ipv4_only: v4,
                    ..Default::default()
                }),
                ipv4_only: v4,
                default_storage_factory: Some(crate::bt::SafeFiles::with_default_root(dir.clone()).boxed()),
                trackers,
                peer_limit: Some(120),
                ..Default::default()
            };
            let s = Session::new_with_opts(dir, opts).await?;
            let (down, up) = *LIMITS.lock_ok();
            let bps = |b: u64| NonZeroU32::new(b.min(u32::MAX as u64) as u32);
            s.ratelimits.set_download_bps(bps(down));
            s.ratelimits.set_upload_bps(bps(up));
            Ok::<_, anyhow::Error>(s)
        })
        .await
        .cloned()
}

/// A video extension we can play in the built-in (WebView2) player.
fn is_video_file(name: &str) -> bool {
    let lower = name.to_ascii_lowercase();
    [
        ".mp4", ".m4v", ".mov", ".mkv", ".webm", ".avi", ".wmv", ".mpg", ".mpeg",
    ]
    .iter()
    .any(|ext| lower.ends_with(ext))
}

fn content_type_of(name: &str) -> String {
    let lower = name.to_ascii_lowercase();
    if lower.ends_with(".mp4") || lower.ends_with(".m4v") || lower.ends_with(".mov") {
        "video/mp4".into()
    } else if lower.ends_with(".mkv") {
        "video/x-matroska".into()
    } else if lower.ends_with(".webm") {
        "video/webm".into()
    } else if lower.ends_with(".avi") {
        "video/x-msvideo".into()
    } else {
        "application/octet-stream".into()
    }
}

/// The largest video file of a torrent, used when the user did not pick
/// one ("Watch" with no checked box).
pub fn main_video_file(handle: &Arc<librqbit::ManagedTorrent>) -> Option<usize> {
    handle
        .with_metadata(|m| {
            m.file_infos
                .iter()
                .enumerate()
                .filter(|(_, fi)| is_video_file(&fi.relative_filename.to_string_lossy()))
                .max_by_key(|(_, fi)| fi.len)
                .map(|(idx, _)| idx)
        })
        .ok()
        .flatten()
}

fn server() -> anyhow::Result<ServerState> {
    let mut guard = SERVER.lock_ok();
    if let Some(s) = guard.as_ref() {
        return Ok(s.clone());
    }
    let std_listener = std::net::TcpListener::bind(("127.0.0.1", 0))?;
    std_listener.set_nonblocking(true)?;
    let port = std_listener.local_addr()?.port();
    let table: Table = Arc::new(Mutex::new(HashMap::new()));
    let sub_table: SubTable = Arc::new(Mutex::new(HashMap::new()));
    let (t, st) = (table.clone(), sub_table.clone());
    let rt = tokio::runtime::Builder::new_multi_thread()
        .worker_threads(2)
        .thread_name("adm-stream")
        .enable_all()
        .build()?;
    let rt_handle = rt.handle().clone();
    std::thread::Builder::new().name("adm-stream-server".into()).spawn(move || {
        rt.block_on(async move {
            let Ok(listener) = TcpListener::from_std(std_listener) else { return };
            loop {
                let Ok((sock, peer)) = listener.accept().await else { continue };
                if !peer.ip().is_loopback() {
                    continue;
                }
                let (t, st) = (t.clone(), st.clone());
                tokio::spawn(async move {
                    let _ = serve(sock, t, st).await;
                });
            }
        });
    })?;
    let state = (port, table, sub_table, rt_handle);
    *guard = Some(state.clone());
    Ok(state)
}

/// A subtitle file inside the torrent (SRT or WebVTT, served as WebVTT).
fn subtitle_files(handle: &Arc<librqbit::ManagedTorrent>) -> Vec<(usize, String)> {
    handle
        .with_metadata(|m| {
            m.file_infos
                .iter()
                .enumerate()
                .filter_map(|(idx, fi)| {
                    let name = fi.relative_filename.to_string_lossy().into_owned();
                    let lower = name.to_ascii_lowercase();
                    (lower.ends_with(".srt") || lower.ends_with(".vtt")).then_some((idx, name))
                })
                .collect::<Vec<_>>()
        })
        .unwrap_or_default()
}

/// Guessed language from the file name ("movie.en.srt" -> "en").
fn subtitle_lang(name: &str) -> String {
    let stem = name.rsplit_once('.').map(|(s, _)| s).unwrap_or(name).to_ascii_lowercase();
    for tok in stem.split(|c: char| !c.is_ascii_alphanumeric()).rev() {
        match tok {
            "ar" | "ara" | "arabic" => return "ar".into(),
            "en" | "eng" | "english" => return "en".into(),
            "fr" | "fra" | "fre" | "french" => return "fr".into(),
            "de" | "deu" | "ger" | "german" => return "de".into(),
            "es" | "spa" | "spanish" => return "es".into(),
            "pt" | "por" | "portuguese" => return "pt".into(),
            "ru" | "rus" | "russian" => return "ru".into(),
            "tr" | "tur" | "turkish" => return "tr".into(),
            _ => {}
        }
    }
    "und".to_string()
}

/// SRT -> WebVTT: timestamps use commas in SRT, dots in WebVTT.
fn srt_to_vtt(srt: &str) -> String {
    let mut out = String::from("WEBVTT\n\n");
    for line in srt.trim_start_matches('\u{feff}').lines() {
        if line.contains("-->") {
            out.push_str(&line.replace(',', "."));
            out.push('\n');
        } else {
            out.push_str(line);
            out.push('\n');
        }
    }
    out
}

/// Start streaming `source` (magnet link or path of a .torrent file),
/// file number `file_id`, or the largest video file when None.
/// Subtitle files in the torrent (SRT/WebVTT) are served as tracks too.
pub async fn start(source: &str, file_id: Option<usize>) -> anyhow::Result<Ticket> {
    let (port, table, sub_table, rt_handle) = server()?;
    let sess = session().await?;
    let source = source.trim();
    let add = if !source.contains("://") && source.to_ascii_lowercase().ends_with(".torrent") {
        let bytes = std::fs::read(source)?;
        AddTorrent::from_bytes(bytes)
    } else {
        AddTorrent::from_url(source)
    };
    let handle = match sess
        .add_torrent(
            add,
            Some(AddTorrentOptions {
                overwrite: true,
                only_files: file_id.map(|id| vec![id]),
                ..Default::default()
            }),
        )
        .await?
    {
        AddTorrentResponse::Added(_, h) => h,
        AddTorrentResponse::AlreadyManaged(_, h) => h,
        AddTorrentResponse::ListOnly(_) => anyhow::bail!("unexpected list-only torrent"),
    };
    tokio::time::timeout(std::time::Duration::from_secs(90), handle.wait_until_initialized())
        .await
        .map_err(|_| anyhow::anyhow!("no peers found after 90 seconds — this torrent may be dead, or BitTorrent/DHT port 6881 UDP is blocked"))??;
    let file_id = file_id
        .or_else(|| main_video_file(&handle))
        .ok_or_else(|| anyhow::anyhow!("this torrent has no video file"))?;
    let subs_found = subtitle_files(&handle);
    // Restrict downloads strictly to the selected video + subtitle files
    let mut wanted: HashSet<usize> = HashSet::with_capacity(1 + subs_found.len());
    wanted.insert(file_id);
    for (sid, _) in &subs_found {
        wanted.insert(*sid);
    }
    let _ = sess.update_only_files(&handle, &wanted).await;
    if handle.is_paused() {
        let _ = sess.unpause(&handle).await;
    }
    let (file_len, title, content_type) = handle.with_metadata(|m| {
        let fi = m
            .file_infos
            .get(file_id)
            .ok_or_else(|| anyhow::anyhow!("no such file in the torrent"))?;
        let name = fi.relative_filename.to_string_lossy().into_owned();
        let ct = content_type_of(&name);
        Ok::<_, anyhow::Error>((fi.len, name, ct))
    })??;
    let info_hash = handle.info_hash();
    let token = crate::secret::random_token();
    let subtitles: Vec<SubTrack> = subs_found
        .iter()
        .map(|(sid, name)| {
            let sub_token = crate::secret::random_token();
            sub_table.lock_ok().insert(
                sub_token.clone(),
                Arc::new(SubEntry { handle: handle.clone(), file_id: *sid }),
            );
            SubTrack {
                url: format!("http://127.0.0.1:{port}/s/{sub_token}"),
                label: name.clone(),
                srclang: subtitle_lang(name),
            }
        })
        .collect();
    let sub_tokens: Vec<String> = subtitles
        .iter()
        .map(|s| s.url.rsplit('/').next().unwrap_or("").to_string())
        .collect();
    table.lock_ok().insert(
        token.clone(),
        Arc::new(Entry {
            handle,
            info_hash,
            file_id,
            file_len,
            content_type,
            subtitles: subtitles.iter().map(|s| (s.url.clone(), s.label.clone(), s.srclang.clone())).collect(),
        }),
    );
    Ok(Ticket {
        url: format!("http://127.0.0.1:{port}/v/{token}"),
        player_url: format!("http://127.0.0.1:{port}/p/{token}"),
        title,
        file_len,
        subtitles,
        token,
        info_hash,
        session: sess,
        rt: rt_handle,
        table,
        sub_table,
        sub_tokens,
    })
}

/// "bytes=100-" -> (100, None), "bytes=100-199" -> (100, Some(199)).
fn parse_range(v: &str) -> Option<(u64, Option<u64>)> {
    let r = v.trim().strip_prefix("bytes=")?;
    if r.contains(',') {
        return None;
    }
    let (a, b) = r.split_once('-')?;
    let a: u64 = a.trim().parse().ok()?;
    let b = b.trim();
    let b = if b.is_empty() { None } else { Some(b.parse::<u64>().ok()?) };
    if b.is_some_and(|b| b < a) {
        return None;
    }
    Some((a, b))
}

async fn reply_status(sock: &mut TcpStream, code: &str, extra: &str) -> anyhow::Result<()> {
    let head = format!("HTTP/1.1 {code}\r\nContent-Length: 0\r\n{extra}Connection: close\r\n\r\n");
    sock.write_all(head.as_bytes()).await?;
    Ok(())
}

async fn serve(mut sock: TcpStream, table: Table, sub_table: SubTable) -> anyhow::Result<()> {
    let mut buf = Vec::with_capacity(2048);
    let mut tmp = [0u8; 2048];
    let head_end = loop {
        let n = tokio::time::timeout(std::time::Duration::from_secs(20), sock.read(&mut tmp)).await??;
        if n == 0 {
            return Ok(());
        }
        buf.extend_from_slice(&tmp[..n]);
        if let Some(i) = buf.windows(4).position(|w| w == b"\r\n\r\n") {
            break i;
        }
        if buf.len() > 16 << 10 {
            return reply_status(&mut sock, "431 Too Large", "").await;
        }
    };
    let head = String::from_utf8_lossy(&buf[..head_end]).into_owned();
    let mut lines = head.split("\r\n");
    let first = lines.next().unwrap_or("");
    let mut words = first.split_whitespace();
    let (method, path) = (words.next().unwrap_or(""), words.next().unwrap_or(""));
    let only_head = method == "HEAD";
    if method != "GET" && !only_head {
        return reply_status(&mut sock, "405 Method Not Allowed", "").await;
    }
    if let Some(token) = path.strip_prefix("/s/") {
        return serve_subtitle(&mut sock, sub_table, token, only_head).await;
    }
    if let Some(token) = path.strip_prefix("/p/") {
        return serve_player(&mut sock, table, token, only_head).await;
    }
    let token = path.strip_prefix("/v/").unwrap_or("");
    let Some(entry) = table.lock_ok().get(token).cloned() else {
        return reply_status(&mut sock, "404 Not Found", "").await;
    };
    let mut asked: Option<(u64, Option<u64>)> = None;
    for l in lines {
        if let Some((k, v)) = l.split_once(':') {
            if k.trim().eq_ignore_ascii_case("range") {
                asked = parse_range(v);
            }
        }
    }
    let len = entry.file_len;
    let (from, until) = asked.unwrap_or((0, None));
    if len == 0 || from >= len {
        let extra = format!("Content-Range: bytes */{len}\r\n");
        return reply_status(&mut sock, "416 Range Not Satisfiable", &extra).await;
    }
    // RFC 9110: clamp end offset past EOF to len - 1
    let end = until.map(|u| u.min(len - 1)).unwrap_or(len - 1);
    let mut stream = entry.handle.clone().stream(entry.file_id).await?;
    stream.seek(SeekFrom::Start(from)).await?;
    let mut remaining = end + 1 - from;
    let (code, extra) = if asked.is_some() {
        (
            "206 Partial Content",
            format!(
                "Content-Range: bytes {from}-{end}/{len}\r\nContent-Type: {}\r\nAccept-Ranges: bytes\r\nAccess-Control-Allow-Origin: *\r\n",
                entry.content_type
            ),
        )
    } else {
        (
            "200 OK",
            format!(
                "Content-Type: {}\r\nAccept-Ranges: bytes\r\nAccess-Control-Allow-Origin: *\r\n",
                entry.content_type
            ),
        )
    };
    let head_out = format!(
        "HTTP/1.1 {code}\r\nContent-Length: {remaining}\r\n{extra}Connection: close\r\n\r\n"
    );
    sock.write_all(head_out.as_bytes()).await?;
    if only_head {
        return Ok(());
    }
    let mut buf = vec![0u8; 64 << 10];
    while remaining > 0 {
        let want = buf.len().min(remaining as usize);
        let n = stream.read(&mut buf[..want]).await?;
        if n == 0 {
            break;
        }
        sock.write_all(&buf[..n]).await?;
        remaining -= n as u64;
    }
    Ok(())
}

/// One subtitle file as WebVTT (SRT converted, WebVTT passed through).
/// Capped at MAX_SUBTITLE_BYTES so a malformed file can't exhaust memory.
async fn serve_subtitle(sock: &mut TcpStream, sub_table: SubTable, token: &str, only_head: bool) -> anyhow::Result<()> {
    let Some(entry) = sub_table.lock_ok().get(token).cloned() else {
        return reply_status(sock, "404 Not Found", "").await;
    };
    let stream = entry.handle.clone().stream(entry.file_id).await?;
    let mut raw = Vec::new();
    stream.take(MAX_SUBTITLE_BYTES).read_to_end(&mut raw).await?;
    let text = String::from_utf8_lossy(&raw);
    let clean = text.trim_start_matches('\u{feff}');
    let vtt = if clean.starts_with("WEBVTT") {
        clean.to_string()
    } else {
        srt_to_vtt(clean)
    };
    let body = vtt.as_bytes();
    let head = format!(
        "HTTP/1.1 200 OK\r\nContent-Type: text/vtt; charset=utf-8\r\nAccess-Control-Allow-Origin: *\r\nContent-Length: {}\r\nConnection: close\r\n\r\n",
        body.len()
    );
    sock.write_all(head.as_bytes()).await?;
    if !only_head {
        sock.write_all(body).await?;
    }
    Ok(())
}

/// The player page, served from the same localhost server (same origin as
/// the video and subtitle URLs, so the <video> and <track> elements just
/// work with no CORS dance).
async fn serve_player(sock: &mut TcpStream, table: Table, token: &str, only_head: bool) -> anyhow::Result<()> {
    let Some(entry) = table.lock_ok().get(token).cloned() else {
        return reply_status(sock, "404 Not Found", "").await;
    };
    let title = entry
        .handle
        .with_metadata(|m| {
            m.file_infos
                .get(entry.file_id)
                .map(|fi| fi.relative_filename.to_string_lossy().into_owned())
                .unwrap_or_else(|| "ADM player".into())
        })
        .unwrap_or_else(|_| "ADM player".into());
    let tracks = entry
        .subtitles
        .iter()
        .map(|(url, label, srclang)| {
            format!(
                r#"<track kind="subtitles" src="{}" srclang="{}" label="{}">"#,
                escape_html(url),
                escape_html(srclang),
                escape_html(label),
            )
        })
        .collect::<Vec<_>>()
        .join("\n");
    let html = player_html(&format!("/v/{token}"), &title, &tracks);
    let body = html.as_bytes();
    let head = format!(
        "HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: {}\r\nConnection: close\r\n\r\n",
        body.len()
    );
    sock.write_all(head.as_bytes()).await?;
    if !only_head {
        sock.write_all(body).await?;
    }
    Ok(())
}

fn player_html(src: &str, title: &str, tracks: &str) -> String {
    format!(
        r#"<!doctype html>
<html><head><meta charset="utf-8"><style>
html,body{{margin:0;height:100%;background:#0b0b0f;color:#e8e8ec;
  font:14px system-ui,Segoe UI,sans-serif;display:flex;flex-direction:column;}}
header{{padding:10px 14px;font-weight:600;overflow:hidden;text-overflow:ellipsis;white-space:nowrap;}}
video{{flex:1;width:100%;background:#000;min-height:0;}}
.status{{padding:8px 14px;color:#9a9aa5;font-size:12px;}}
</style></head><body>
<header>{title}</header>
<video controls autoplay playsinline src="{src}">
{tracks}
</video>
<div class="status">Streaming from peers — buffering and seeking as you watch. Use CC in the video controls for subtitles. Close this window to stop.</div>
<script>
(function(){{
  var v = document.querySelector('video');
  var status = document.querySelector('.status');
  v.addEventListener('waiting', function(){{ status.textContent = 'Buffering…'; }});
  v.addEventListener('playing', function(){{ status.textContent = 'Streaming from peers — buffering and seeking as you watch. Use CC in the video controls for subtitles. Close this window to stop.'; }});
  v.addEventListener('error', function(){{ status.textContent = 'Could not play this file. It may use a codec the built-in player cannot open.'; }});
  v.addEventListener('canplay', function(){{ setTimeout(function(){{ if(!v.paused) v.play(); }}, 400); }});
}})();
</script>
</body></html>"#,
        title = escape_html(title),
        src = src,
        tracks = tracks,
    )
}

fn escape_html(s: &str) -> String {
    s.replace('&', "&amp;").replace('<', "&lt;").replace('>', "&gt;").replace('"', "&quot;")
}
