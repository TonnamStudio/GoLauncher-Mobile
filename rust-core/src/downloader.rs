use crate::progress::ProgressHub;
use futures_util::stream::{self, StreamExt};
use sha1::{Digest, Sha1};
use sha2::Sha512;
use std::fs;
use std::io::Read;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicU64, AtomicUsize, Ordering};
use std::sync::Arc;
use std::time::{Duration, Instant};
use tokio::io::AsyncWriteExt;

#[derive(Debug, Clone)]
pub struct DownloadTaskItem {
    pub url: String,
    pub dest: PathBuf,
    pub sha1: Option<String>,
    pub sha512: Option<String>,
    pub expected_size: Option<u64>,
    pub fast_exist_check: bool,
}

impl DownloadTaskItem {
    pub fn new(url: String, dest: PathBuf) -> Self {
        Self {
            url,
            dest,
            sha1: None,
            sha512: None,
            expected_size: None,
            fast_exist_check: true,
        }
    }
}

pub fn verify_file_sha1(path: &Path, expected_hex: &str) -> bool {
    let Ok(mut file) = fs::File::open(path) else {
        return false;
    };
    let mut hasher = Sha1::new();
    let mut buf = [0u8; 65536];
    loop {
        match file.read(&mut buf) {
            Ok(0) => break,
            Ok(n) => hasher.update(&buf[..n]),
            Err(_) => return false,
        }
    }
    hex::encode(hasher.finalize()).eq_ignore_ascii_case(expected_hex)
}

pub fn verify_file_sha512(path: &Path, expected_hex: &str) -> bool {
    let Ok(mut file) = fs::File::open(path) else {
        return false;
    };
    let mut hasher = Sha512::new();
    let mut buf = [0u8; 65536];
    loop {
        match file.read(&mut buf) {
            Ok(0) => break,
            Ok(n) => hasher.update(&buf[..n]),
            Err(_) => return false,
        }
    }
    hex::encode(hasher.finalize()).eq_ignore_ascii_case(expected_hex)
}

pub fn is_file_valid(item: &DownloadTaskItem) -> bool {
    let Ok(meta) = fs::metadata(&item.dest) else {
        return false;
    };
    if meta.len() == 0 {
        return false;
    }
    if let Some(exp_size) = item.expected_size {
        if exp_size > 0 && meta.len() != exp_size {
            return false;
        }
    }
    if item.fast_exist_check {
        return true;
    }
    if let Some(ref s512) = item.sha512 {
        if !s512.is_empty() {
            return verify_file_sha512(&item.dest, s512);
        }
    }
    if let Some(ref s1) = item.sha1 {
        if !s1.is_empty() {
            return verify_file_sha1(&item.dest, s1);
        }
    }
    true
}

pub async fn download_single_file(
    client: &reqwest::Client,
    item: &DownloadTaskItem,
) -> anyhow::Result<u64> {
    if is_file_valid(item) {
        return Ok(0);
    }
    if let Some(parent) = item.dest.parent() {
        tokio::fs::create_dir_all(parent).await?;
    }

    let tmp_path = item.dest.with_extension("part");
    let mut last_err = None;

    for attempt in 0..3u64 {
        if attempt > 0 {
            tokio::time::sleep(Duration::from_millis(300 * attempt)).await;
        }
        match fetch_to_part(client, &item.url, &tmp_path).await {
            Ok(written) => {
                if let Some(ref s512) = item.sha512 {
                    if !s512.is_empty() && !verify_file_sha512(&tmp_path, s512) {
                        let _ = tokio::fs::remove_file(&tmp_path).await;
                        last_err = Some(anyhow::anyhow!("SHA-512 mismatch for {}", item.url));
                        continue;
                    }
                }
                if let Some(ref s1) = item.sha1 {
                    if !s1.is_empty() && !verify_file_sha1(&tmp_path, s1) {
                        let _ = tokio::fs::remove_file(&tmp_path).await;
                        last_err = Some(anyhow::anyhow!("SHA-1 mismatch for {}", item.url));
                        continue;
                    }
                }
                tokio::fs::rename(&tmp_path, &item.dest).await?;
                return Ok(written);
            }
            Err(e) => {
                let _ = tokio::fs::remove_file(&tmp_path).await;
                last_err = Some(e);
            }
        }
    }
    Err(last_err.unwrap_or_else(|| anyhow::anyhow!("Download failed: {}", item.url)))
}

async fn fetch_to_part(
    client: &reqwest::Client,
    url: &str,
    tmp_path: &Path,
) -> anyhow::Result<u64> {
    let resp = client.get(url).send().await?.error_for_status()?;
    let mut stream = resp.bytes_stream();
    let mut file = tokio::fs::File::create(tmp_path).await?;
    let mut total_written = 0u64;
    while let Some(chunk) = stream.next().await {
        let bytes = chunk?;
        file.write_all(&bytes).await?;
        total_written += bytes.len() as u64;
    }
    file.flush().await?;
    Ok(total_written)
}

pub async fn download_single_file_with_progress(
    progress: &ProgressHub,
    client: &reqwest::Client,
    task_id: &str,
    title: &str,
    stage: &str,
    item: &DownloadTaskItem,
) -> anyhow::Result<()> {
    if is_file_valid(item) {
        progress.emit(task_id, title, stage, 100, 100, true, None);
        return Ok(());
    }
    if let Some(parent) = item.dest.parent() {
        tokio::fs::create_dir_all(parent).await?;
    }

    let tmp_path = item.dest.with_extension("part");
    let resp = client.get(&item.url).send().await?.error_for_status()?;
    let total_bytes = resp
        .content_length()
        .or(item.expected_size)
        .unwrap_or(0)
        .max(1);

    let mut stream = resp.bytes_stream();
    let mut file = tokio::fs::File::create(&tmp_path).await?;
    let mut downloaded = 0u64;
    let started = Instant::now();
    let mut last_emit = Instant::now() - Duration::from_secs(1);

    while let Some(chunk) = stream.next().await {
        let bytes = chunk?;
        file.write_all(&bytes).await?;
        downloaded += bytes.len() as u64;

        if last_emit.elapsed() >= Duration::from_millis(120) {
            last_emit = Instant::now();
            let secs = started.elapsed().as_secs_f32().max(0.05);
            let speed_mbps = (downloaded as f32 / (1024.0 * 1024.0)) / secs;
            let pct = ((downloaded as f64 / total_bytes as f64) * 100.0).clamp(1.0, 99.0) as usize;
            progress.emit_with_speed(task_id, title, stage, pct, 100, speed_mbps, false, None);
        }
    }
    file.flush().await?;
    tokio::fs::rename(&tmp_path, &item.dest).await?;
    progress.emit(task_id, title, stage, 100, 100, true, None);
    Ok(())
}

/// Native 64-thread ARM64 async batch downloader — zero JVM GC pressure!
pub async fn download_batch(
    progress: &ProgressHub,
    client: &reqwest::Client,
    task_id: &str,
    title: &str,
    stage: &str,
    items: Vec<DownloadTaskItem>,
    concurrency: usize,
) -> anyhow::Result<()> {
    let total = items.len();
    if total == 0 {
        progress.emit(task_id, title, stage, 0, 0, true, None);
        return Ok(());
    }

    let pending: Vec<DownloadTaskItem> = items
        .into_iter()
        .filter(|item| !is_file_valid(item))
        .collect();

    if pending.is_empty() {
        progress.emit(task_id, title, stage, total, total, true, None);
        return Ok(());
    }

    let already_cached = total - pending.len();
    let completed = Arc::new(AtomicUsize::new(already_cached));
    let bytes_downloaded = Arc::new(AtomicU64::new(0));
    let started_at = Instant::now();
    progress.emit(task_id, title, stage, already_cached, total, false, None);

    let limit = concurrency.clamp(8, 64);
    let results: Vec<anyhow::Result<()>> = stream::iter(pending.into_iter())
        .map(|item| {
            let client = client.clone();
            let completed = Arc::clone(&completed);
            let bytes_dl = Arc::clone(&bytes_downloaded);
            let progress = progress.clone();
            let task_id = task_id.to_string();
            let title = title.to_string();
            let stage = stage.to_string();

            async move {
                let written = download_single_file(&client, &item).await?;
                let total_bytes = bytes_dl.fetch_add(written, Ordering::Relaxed) + written;
                let done = completed.fetch_add(1, Ordering::Relaxed) + 1;
                if done == total || done % 10 == 0 || total <= 64 {
                    let secs = started_at.elapsed().as_secs_f32().max(0.05);
                    let speed_mbps = (total_bytes as f32 / (1024.0 * 1024.0)) / secs;
                    progress.emit_with_speed(
                        &task_id, &title, &stage, done, total, speed_mbps, false, None,
                    );
                }
                Ok(())
            }
        })
        .buffer_unordered(limit)
        .collect()
        .await;

    for r in results {
        if let Err(e) = r {
            let done = completed.load(Ordering::Relaxed);
            progress.emit(task_id, title, stage, done, total, true, Some(e.to_string()));
            return Err(e);
        }
    }

    let secs = started_at.elapsed().as_secs_f32().max(0.05);
    let speed = (bytes_downloaded.load(Ordering::Relaxed) as f32 / (1024.0 * 1024.0)) / secs;
    progress.emit_with_speed(task_id, title, stage, total, total, speed, true, None);
    Ok(())
}
