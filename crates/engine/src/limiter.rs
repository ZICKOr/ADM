//! Global speed limiter (token bucket) shared by every connection.

use crate::sync::LockOk;
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::Mutex;
use std::time::{Duration, Instant};

pub struct SpeedLimiter {
    /// bytes per second, 0 = unlimited
    rate: AtomicU64,
    bucket: Mutex<(f64, Instant)>,
}

impl SpeedLimiter {
    pub fn new(bytes_per_sec: u64) -> Self {
        SpeedLimiter {
            rate: AtomicU64::new(bytes_per_sec),
            bucket: Mutex::new((bytes_per_sec as f64, Instant::now())),
        }
    }

    /// bytes per second now (0 = no limit)
    pub fn rate(&self) -> u64 {
        self.rate.load(Ordering::Relaxed)
    }

    pub fn set_rate(&self, bytes_per_sec: u64) {
        let prev = self.rate.swap(bytes_per_sec, Ordering::Relaxed);
        if prev != bytes_per_sec {
            let mut b = self.bucket.lock_ok();
            let cap = bytes_per_sec as f64;
            b.0 = b.0.min(cap);
            b.1 = Instant::now();
        }
    }

    /// Account for `n` bytes; sleeps when we are over budget.
    /// Drains only available tokens without erasing debt so many concurrent
    /// connections stay within the configured aggregate rate.
    pub async fn acquire(&self, mut need: usize) {
        while need > 0 {
            let rate = self.rate.load(Ordering::Relaxed);
            if rate == 0 {
                return;
            }
            let wait = {
                let mut b = self.bucket.lock_ok();
                let now = Instant::now();
                let elapsed = now.duration_since(b.1).as_secs_f64();
                b.1 = now;
                let cap = (rate as f64).max(1.0);
                b.0 = (b.0 + elapsed * cap).min(cap);
                if b.0 >= 1.0 {
                    let take = (need as f64).min(b.0.floor());
                    b.0 -= take;
                    need = need.saturating_sub(take as usize);
                    if need == 0 {
                        0.0
                    } else {
                        ((need as f64) / cap).clamp(0.005, 0.2)
                    }
                } else {
                    let want = (need as f64).min(cap * 0.2).max(1.0);
                    ((want - b.0) / cap).clamp(0.005, 0.2)
                }
            };
            if wait > 0.0 {
                tokio::time::sleep(Duration::from_secs_f64(wait)).await;
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::sync::Arc;

    #[tokio::test]
    async fn no_long_stalls_with_many_connections() {
        let l = SpeedLimiter::new(1_000_000);
        let start = Instant::now();
        // 32 connections asking for a big piece each at the same moment
        for _ in 0..32 {
            l.acquire(64 * 1024).await;
        }
        // about 2 MB at 1 MB/s: roughly one to two seconds, never many times that
        assert!(start.elapsed() < Duration::from_secs(4));
        let t = Instant::now();
        l.acquire(1).await;
        assert!(t.elapsed() < Duration::from_millis(1100), "one more small piece waits at most about a second");
    }

    #[tokio::test]
    async fn concurrent_connections_respect_aggregate_rate() {
        let l = Arc::new(SpeedLimiter::new(200_000));
        // drain initial 1s burst
        l.acquire(200_000).await;
        let start = Instant::now();
        let mut set = tokio::task::JoinSet::new();
        // 8 concurrent connections x 50 KB = 400 KB at 200 KB/s => ~2.0s
        for _ in 0..8 {
            let l = l.clone();
            set.spawn(async move {
                l.acquire(50_000).await;
            });
        }
        while set.join_next().await.is_some() {}
        let elapsed = start.elapsed();
        assert!(elapsed >= Duration::from_millis(1600), "aggregate rate exceeded: {elapsed:?}");
        assert!(elapsed < Duration::from_secs(4), "took too long: {elapsed:?}");
    }
}
