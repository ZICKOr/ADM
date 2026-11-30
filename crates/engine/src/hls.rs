//! HLS (.m3u8) video streams: download every part with several connections,
//! decrypt AES-128 parts when needed, then join them into one video file.
//!
//! DRM protected streams (SAMPLE-AES, Widevine, FairPlay...) are refused on
//! purpose. Live streams (no #EXT-X-ENDLIST) are refused too.

use crate::http::SendOrdered;
use crate::http::{request, ConnGuard, Progress, Shared};
use crate::http_download::Cancelled;
use crate::model::RequestHeaders;
use anyhow::{anyhow, bail, Context};
use std::collections::HashMap;
use crate::m3u8::{best_variant_with_audio, parse_media};
use std::io::Write;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicUsize, Ordering};
use std::sync::Arc;
use std::time::Duration;
use tokio::task::JoinSet;
use tokio_util::sync::CancellationToken;

#[derive(Clone)]
pub struct HlsJob {
    pub url: String,
    pub headers: RequestHeaders,
    pub user_agent: String,
    /// final output file (written as .sgpart first by the caller)
    pub output: PathBuf,
    pub temp_dir: PathBuf,
    pub connections: u32,
    pub retries: u32,
    pub limiter: Arc<crate::limiter::SpeedLimiter>,
    /// only the parts that play between these seconds ("Download a part")
    pub clip: Option<(f64, f64)>,
}

fn decrypt(key: &[u8], iv: &[u8; 16], data: &mut Vec<u8>) -> anyhow::Result<()> {
    use aes::Aes128;
    use cbc::cipher::{block_padding::Pkcs7, BlockDecryptMut, KeyIvInit};
    let dec = cbc::Decryptor::<Aes128>::new_from_slices(key, iv)
        .map_err(|_| anyhow!("invalid AES key length"))?;
    let len = dec
        .decrypt_padded_mut::<Pkcs7>(data)
        .map_err(|_| anyhow!("could not decrypt stream part"))?
        .len();
    data.truncate(len);
    Ok(())
}

/// Hard cap on a single fetched playlist/part in memory (prevents OOM if a
/// server ignores Range on a multi-GB single-file BYTERANGE stream).
const MAX_PART_BYTES: usize = 128 << 20;

/// Only send cookies/auth/extra headers to the same origin without HTTPS -> HTTP downgrade.
fn headers_for(origin_url: &str, target_url: &str, base: &RequestHeaders) -> RequestHeaders {
    let same_origin = match (url::Url::parse(origin_url), url::Url::parse(target_url)) {
        (Ok(a), Ok(b)) => {
            !(a.scheme() == "https" && b.scheme() != "https")
                && a.host_str() == b.host_str()
                && a.port_or_known_default() == b.port_or_known_default()
        }
        _ => false,
    };
    if same_origin {
        base.clone()
    } else {
        RequestHeaders {
            user_agent: base.user_agent.clone(),
            referer: base.referer.clone(),
            ..Default::default()
        }
    }
}

/// One address of the stream (a list, a key, a part), or only `range`
/// (offset, length) of it. Also gives the address it came from in the end
/// (after redirects): what the list's own addresses are relative to.
async fn fetch_full(shared: &Shared, job: &HlsJob, url: &str, range: Option<(u64, u64)>) -> anyhow::Result<(Vec<u8>, String)> {
    let h = headers_for(&job.url, url, &job.headers);
    let mut rb = request(&crate::http::client_for(&shared.client(), url), url, &h, &job.user_agent);
    if let Some((off, len)) = range {
        let end = off
            .checked_add(len.max(1) - 1)
            .ok_or_else(|| anyhow!("byte range overflow in stream"))?;
        rb = rb.header(reqwest::header::RANGE, format!("bytes={off}-{end}"));
    }
    let mut resp = rb.send_ordered().await?;
    if !resp.status().is_success() {
        return Err(crate::http::HttpStatus(resp.status().as_u16()).into());
    }
    let partial = resp.status() == reqwest::StatusCode::PARTIAL_CONTENT;
    let final_url = resp.url().to_string();
    let cap = if partial {
        range.map(|(_, l)| (l as usize).min(MAX_PART_BYTES)).unwrap_or(MAX_PART_BYTES)
    } else {
        MAX_PART_BYTES
    };
    let mut data = Vec::new();
    while let Some(chunk) = resp.chunk().await? {
        if data.len().saturating_add(chunk.len()) > cap {
            bail!("a part of the stream is larger than expected");
        }
        data.extend_from_slice(&chunk);
    }
    if let Some((off, len)) = range {
        if !partial {
            // the server sent all of it: cut the part out ourselves
            let end_u64 = off.checked_add(len).ok_or_else(|| anyhow!("byte range overflow in stream"))?;
            let a = usize::try_from(off).map_err(|_| anyhow!("byte range overflow in stream"))?;
            let b = usize::try_from(end_u64).map_err(|_| anyhow!("byte range overflow in stream"))?;
            if b < a || data.len() < b {
                bail!("a part of the stream is shorter than its list says");
            }
            data = data[a..b].to_vec();
        } else if data.len() as u64 != len {
            return Err(crate::http::NetDrop("a part of the stream came incomplete").into());
        }
    }
    Ok((data, final_url))
}

async fn fetch_bytes(shared: &Shared, job: &HlsJob, url: &str) -> anyhow::Result<Vec<u8>> {
    Ok(fetch_full(shared, job, url, None).await?.0)
}

/// A playlist, and the address it really came from.
async fn fetch_text(shared: &Shared, job: &HlsJob, url: &str) -> anyhow::Result<(String, String)> {
    let (b, at) = fetch_full(shared, job, url, None).await?;
    Ok((String::from_utf8_lossy(&b).into_owned(), at))
}

fn part_file(dir: &Path, i: usize) -> PathBuf {
    dir.join(format!("{i:06}.part"))
}

/// Gets the stream (or only the parts of `job.clip`) into `job.output`.
/// Gives when the first part it took starts in the stream (seconds; 0
/// without a clip): the clip starts that much later in the file.
pub async fn run(
    shared: Arc<Shared>,
    job: HlsJob,
    progress: Arc<Progress>,
    cancel: CancellationToken,
) -> anyhow::Result<f64> {
    let job = Arc::new(job);
    // 1. playlist (follow a master playlist to its best quality)
    // the addresses in a list are relative to where it came from in the end
    let (mut text, mut url) = tokio::select! {
        r = fetch_text(&shared, &job, &job.url) => r.context("could not load playlist")?,
        _ = cancel.cancelled() => return Err(Cancelled.into()),
    };
    if !text.trim_start_matches('\u{feff}').trim_start().starts_with("#EXTM3U") {
        bail!("not a valid HLS playlist");
    }
    let mut separate_audio_url: Option<String> = None;
    if text.contains("#EXT-X-STREAM-INF") {
        let (variant, audio) = best_variant_with_audio(&url, &text)?.ok_or_else(|| anyhow!("no video variant found"))?;
        separate_audio_url = audio;
        (text, url) = tokio::select! {
            r = fetch_text(&shared, &job, &variant) => r?,
            _ = cancel.cancelled() => return Err(Cancelled.into()),
        };
    }
    let playlist = parse_media(&url, &text)?;
    if !playlist.ended {
        bail!("live streams are not supported (the playlist has no end)");
    }
    if playlist.parts.is_empty() {
        bail!("the playlist has no parts");
    }
    // a part of the video: only the parts that play then
    let (chosen, first_at) = match job.clip {
        Some((a, b)) => {
            let (c, at) = playlist.parts_between(a, b);
            if c.is_empty() {
                bail!("the part asked for is after the end of the video");
            }
            (c, at)
        }
        None => ((0..playlist.parts.len()).collect(), 0.0),
    };
    std::fs::create_dir_all(&job.temp_dir)?;

    // 2. keys (usually one for the whole stream)
    let mut keys: HashMap<String, Vec<u8>> = HashMap::new();
    for p in chosen.iter().map(|&i| &playlist.parts[i]) {
        if let Some(k) = &p.key {
            if !keys.contains_key(&k.uri) {
                let bytes = tokio::select! {
                    r = fetch_bytes(&shared, &job, &k.uri) => r.context("could not load key")?,
                    _ = cancel.cancelled() => return Err(Cancelled.into()),
                };
                keys.insert(k.uri.clone(), bytes);
            }
        }
    }
    let keys = Arc::new(keys);
    let parts = Arc::new(playlist.parts);
    let chosen = Arc::new(chosen);

    // 3. parts, several at a time; finished parts survive pause/resume
    let total = chosen.len();
    progress.parts_total.store(total as u32, Ordering::Relaxed);
    let mut done_bytes = 0u64;
    let mut done = 0u32;
    for &i in chosen.iter() {
        if let Ok(m) = std::fs::metadata(part_file(&job.temp_dir, i)) {
            done += 1;
            done_bytes += m.len();
        }
    }
    progress.parts_done.store(done, Ordering::Relaxed);
    progress.bytes.store(done_bytes, Ordering::Relaxed);

    let next = Arc::new(AtomicUsize::new(0));
    let child = cancel.child_token();
    let mut set = JoinSet::new();
    for _ in 0..job.connections.clamp(1, 16) {
        let (shared, job, progress, child, next, parts, keys, chosen) = (
            shared.clone(),
            job.clone(),
            progress.clone(),
            child.clone(),
            next.clone(),
            parts.clone(),
            keys.clone(),
            chosen.clone(),
        );
        set.spawn(async move {
            loop {
                let n = next.fetch_add(1, Ordering::Relaxed);
                if n >= chosen.len() {
                    return Ok::<(), anyhow::Error>(());
                }
                let i = chosen[n];
                let path = part_file(&job.temp_dir, i);
                if path.exists() {
                    continue;
                }
                let mut attempt = 0;
                loop {
                    let fut = async {
                        let _g = ConnGuard::new(&progress);
                        let mut data = fetch_full(&shared, &job, &parts[i].url, parts[i].range).await?.0;
                        shared.limiter.acquire(data.len()).await;
                        job.limiter.acquire(data.len()).await;
                        if let Some(k) = &parts[i].key {
                            let key = keys.get(&k.uri).ok_or_else(|| anyhow!("missing key"))?;
                            let iv = k
                                .iv
                                .unwrap_or_else(|| (parts[i].sequence as u128).to_be_bytes());
                            decrypt(key, &iv, &mut data)?;
                        }
                        // on the disk before it counts as there (a power
                        // cut left empty pieces that were taken as done)
                        let n = data.len() as u64;
                        let path2 = path.clone();
                        tokio::task::spawn_blocking(move || -> anyhow::Result<()> {
                            let tmp = path2.with_extension("tmp");
                            {
                                let mut f = std::fs::File::create(&tmp)?;
                                f.write_all(&data)?;
                                f.sync_data()?;
                            }
                            std::fs::rename(&tmp, &path2)?;
                            Ok(())
                        })
                        .await??;
                        Ok::<u64, anyhow::Error>(n)
                    };
                    let r = tokio::select! {
                        r = fut => r,
                        _ = child.cancelled() => return Err(Cancelled.into()),
                    };
                    match r {
                        Ok(n) => {
                            progress.bytes.fetch_add(n, Ordering::Relaxed);
                            progress.parts_done.fetch_add(1, Ordering::Relaxed);
                            break;
                        }
                        Err(e) if e.is::<Cancelled>() => return Err(e),
                        Err(e) => {
                            attempt += 1;
                            if attempt > job.retries {
                                return Err(e);
                            }
                            tokio::select! {
                                _ = tokio::time::sleep(Duration::from_secs((attempt as u64 * 2).min(20))) => {}
                                _ = child.cancelled() => return Err(Cancelled.into()),
                            }
                        }
                    }
                }
            }
        });
    }
    let mut first_error = None;
    while let Some(r) = set.join_next().await {
        let r = r.map_err(|e| anyhow!("worker crashed: {e}")).and_then(|r| r);
        if let Err(e) = r {
            if first_error.is_none() && !cancel.is_cancelled() {
                first_error = Some(e);
            }
            child.cancel();
        }
    }
    if cancel.is_cancelled() {
        return Err(Cancelled.into());
    }
    if let Some(e) = first_error {
        return Err(e);
    }

    // 4. join everything into one file
    progress.assembling.store(true, Ordering::Relaxed);
    let init = match &playlist.init_url {
        Some(u) => Some(tokio::select! {
            r = fetch_full(&shared, &job, u, playlist.init_range) => r?.0,
            _ = cancel.cancelled() => return Err(Cancelled.into()),
        }),
        None => None,
    };
    let video_out = if separate_audio_url.is_some() && crate::mux::find_ffmpeg().is_some() {
        job.temp_dir.join("video.stream")
    } else {
        job.output.clone()
    };
    let temp_dir = job.temp_dir.clone();
    let v_out = video_out.clone();
    let keep_temp = separate_audio_url.is_some() && crate::mux::find_ffmpeg().is_some();
    tokio::task::spawn_blocking(move || -> anyhow::Result<()> {
        if let Some(parent) = v_out.parent() {
            std::fs::create_dir_all(parent)?;
        }
        let mut out = std::io::BufWriter::new(std::fs::File::create(&v_out)?);
        if let Some(init) = init {
            out.write_all(&init)?;
        }
        for &i in chosen.iter() {
            let mut f = std::fs::File::open(part_file(&temp_dir, i))?;
            std::io::copy(&mut f, &mut out)?;
        }
        out.flush()?;
        drop(out);
        if !keep_temp {
            let _ = std::fs::remove_dir_all(&temp_dir);
        }
        Ok(())
    })
    .await??;
    // 5. If master playlist had a separate audio rendition and ffmpeg is present, fetch & mux it
    if let (Some(audio_url), true) = (separate_audio_url, keep_temp) {
        let audio_out = job.temp_dir.join("audio.stream");
        let audio_job = HlsJob {
            url: audio_url,
            headers: job.headers.clone(),
            user_agent: job.user_agent.clone(),
            output: audio_out.clone(),
            temp_dir: job.temp_dir.join("audio_parts"),
            connections: job.connections,
            retries: job.retries,
            limiter: job.limiter.clone(),
            clip: job.clip,
        };
        let audio_prog = Arc::new(Progress::default());
        let mux_ok = if Box::pin(run(shared.clone(), audio_job, audio_prog, cancel.clone())).await.is_ok() {
            let out_path = job.output.clone();
            let v = video_out.clone();
            let a = audio_out.clone();
            let name = out_path.file_name().and_then(|n| n.to_str()).unwrap_or("video.mp4").to_string();
            let c2 = cancel.clone();
            tokio::task::spawn_blocking(move || {
                if let Some(parent) = out_path.parent() {
                    let _ = std::fs::create_dir_all(parent);
                }
                crate::mux::merge(&v, &a, &out_path, &name, &|_| {}, Some(&c2)).is_ok()
            })
            .await
            .unwrap_or(false)
        } else {
            false
        };
        if !mux_ok {
            if let Some(parent) = job.output.parent() {
                let _ = std::fs::create_dir_all(parent);
            }
            let _ = std::fs::rename(&video_out, &job.output);
        }
        let _ = std::fs::remove_dir_all(&job.temp_dir);
    }
    progress.assembling.store(false, Ordering::Relaxed);
    Ok(first_at)
}
