use crate::downloader::{download_single_file_with_progress, DownloadTaskItem};
use crate::models::MobileUpdateInfo;
use crate::paths::LauncherPaths;
use crate::progress::ProgressHub;
use serde::Deserialize;
use serde_json::Value;
use std::fs;
use std::path::PathBuf;
use std::time::Duration;

pub const DEFAULT_MOBILE_GITHUB_REPO: &str = "TonnamStudio/GoLauncher-Mobile";

#[derive(Debug, Clone, Deserialize)]
#[serde(rename_all = "camelCase")]
struct RepoVersionManifest {
    version: String,
    #[serde(default)]
    title: Option<String>,
    #[serde(default)]
    notes: Option<String>,
    #[serde(default)]
    published_at: Option<String>,
    #[serde(default)]
    apk_url: Option<String>,
    #[serde(default)]
    installer_url: Option<String>,
    #[serde(default)]
    asset_name: Option<String>,
}

pub fn current_mobile_version() -> &'static str {
    env!("CARGO_PKG_VERSION")
}

pub fn parse_semver_tuple(ver: &str) -> (u32, u32, u32) {
    let cleaned = ver
        .trim()
        .trim_start_matches('v')
        .trim_start_matches('V')
        .split(['-', '+'])
        .next()
        .unwrap_or("0.0.0");
    let mut parts = cleaned.split('.').map(|s| s.parse::<u32>().unwrap_or(0));
    (
        parts.next().unwrap_or(0),
        parts.next().unwrap_or(0),
        parts.next().unwrap_or(0),
    )
}

pub fn is_newer_version(current: &str, candidate: &str) -> bool {
    parse_semver_tuple(candidate) > parse_semver_tuple(current)
}

async fn check_repo_version_json(
    client: &reqwest::Client,
    repo: &str,
    current: &str,
) -> Option<MobileUpdateInfo> {
    let ts = chrono::Utc::now().timestamp();
    let raw_url = format!("https://raw.githubusercontent.com/{repo}/main/version.json?t={ts}");
    let resp = client
        .get(&raw_url)
        .header("Cache-Control", "no-cache")
        .timeout(Duration::from_secs(12))
        .send()
        .await
        .ok()?;
    if !resp.status().is_success() {
        return None;
    }
    let text = resp.text().await.ok()?;
    let clean = text.trim_start_matches('\u{feff}').trim();
    let manifest: RepoVersionManifest = serde_json::from_str(clean).ok()?;
    let clean_latest = manifest
        .version
        .trim()
        .trim_start_matches('v')
        .trim_start_matches('V')
        .to_string();
    if clean_latest.is_empty() {
        return None;
    }

    let asset_name = manifest
        .asset_name
        .filter(|s| !s.trim().is_empty())
        .unwrap_or_else(|| format!("GoLauncher-Mobile_{clean_latest}_arm64-v8a.apk"));
    let apk_download_url = manifest
        .apk_url
        .or(manifest.installer_url)
        .filter(|s| !s.trim().is_empty())
        .or_else(|| Some(format!("https://github.com/{repo}/raw/main/apk/{asset_name}")));

    Some(MobileUpdateInfo {
        current_version: current.to_string(),
        latest_version: clean_latest.clone(),
        has_update: is_newer_version(current, &clean_latest),
        release_title: manifest
            .title
            .filter(|s| !s.trim().is_empty())
            .unwrap_or_else(|| format!("GoLauncher Mobile {clean_latest}")),
        release_notes: manifest
            .notes
            .filter(|s| !s.trim().is_empty())
            .unwrap_or_else(|| "Performance improvements and bug fixes.".to_string()),
        published_at: manifest.published_at.unwrap_or_default(),
        html_url: format!("https://github.com/{repo}"),
        apk_download_url,
        asset_name: Some(asset_name),
        repo: repo.to_string(),
    })
}

pub async fn check_github_mobile_update(
    client: &reqwest::Client,
    repo_override: Option<&str>,
) -> anyhow::Result<MobileUpdateInfo> {
    let repo = repo_override
        .map(|s| s.trim())
        .filter(|s| !s.is_empty() && s.contains('/'))
        .unwrap_or(DEFAULT_MOBILE_GITHUB_REPO);
    let current = current_mobile_version().to_string();
    let api_url = format!("https://api.github.com/repos/{repo}/releases/latest");

    let (rel_res, man_opt) = tokio::join!(
        client
            .get(&api_url)
            .header("Accept", "application/vnd.github+json")
            .header("Cache-Control", "no-cache")
            .timeout(Duration::from_secs(12))
            .send(),
        check_repo_version_json(client, repo, &current)
    );

    let mut rel_opt: Option<MobileUpdateInfo> = None;
    if let Ok(resp) = rel_res {
        if resp.status().is_success() {
            if let Ok(rel) = resp.json::<Value>().await {
                let tag = rel
                    .get("tag_name")
                    .and_then(|v| v.as_str())
                    .unwrap_or(&current);
                let clean_latest = tag
                    .trim_start_matches('v')
                    .trim_start_matches('V')
                    .to_string();
                let mut best_apk: Option<(String, String)> = None;
                if let Some(assets) = rel.get("assets").and_then(|v| v.as_array()) {
                    for a in assets {
                        if let (Some(name), Some(url)) = (
                            a.get("name").and_then(|v| v.as_str()),
                            a.get("browser_download_url").and_then(|v| v.as_str()),
                        ) {
                            if name.to_lowercase().ends_with(".apk") {
                                best_apk = Some((name.to_string(), url.to_string()));
                                break;
                            }
                        }
                    }
                }
                rel_opt = Some(MobileUpdateInfo {
                    current_version: current.clone(),
                    latest_version: clean_latest.clone(),
                    has_update: is_newer_version(&current, &clean_latest),
                    release_title: rel
                        .get("name")
                        .and_then(|v| v.as_str())
                        .filter(|s| !s.is_empty())
                        .unwrap_or(tag)
                        .to_string(),
                    release_notes: rel
                        .get("body")
                        .and_then(|v| v.as_str())
                        .unwrap_or("Performance improvements.")
                        .to_string(),
                    published_at: rel
                        .get("published_at")
                        .and_then(|v| v.as_str())
                        .unwrap_or_default()
                        .chars()
                        .take(10)
                        .collect(),
                    html_url: rel
                        .get("html_url")
                        .and_then(|v| v.as_str())
                        .map(|s| s.to_string())
                        .unwrap_or_else(|| format!("https://github.com/{repo}/releases")),
                    apk_download_url: best_apk.as_ref().map(|(_, u)| u.clone()),
                    asset_name: best_apk.map(|(n, _)| n),
                    repo: repo.to_string(),
                });
            }
        }
    }

    match (rel_opt, man_opt) {
        (Some(r), Some(m)) => {
            if is_newer_version(&r.latest_version, &m.latest_version) {
                Ok(m)
            } else {
                Ok(r)
            }
        }
        (Some(r), None) => Ok(r),
        (None, Some(m)) => Ok(m),
        (None, None) => Ok(MobileUpdateInfo {
            current_version: current.clone(),
            latest_version: current,
            has_update: false,
            release_title: format!("GoLauncher Mobile {}", env!("CARGO_PKG_VERSION")),
            release_notes: "Up to date.".to_string(),
            published_at: String::new(),
            html_url: format!("https://github.com/{repo}/releases"),
            apk_download_url: None,
            asset_name: None,
            repo: repo.to_string(),
        }),
    }
}

pub async fn download_apk_update(
    progress: &ProgressHub,
    client: &reqwest::Client,
    paths: &LauncherPaths,
    download_url: &str,
    asset_name: &str,
) -> anyhow::Result<PathBuf> {
    let updates_dir = paths.cache_downloads.join("apk-updates");
    fs::create_dir_all(&updates_dir)?;
    let safe_name: String = asset_name
        .chars()
        .map(|c| {
            if c.is_ascii_alphanumeric() || c == '.' || c == '-' || c == '_' {
                c
            } else {
                '_'
            }
        })
        .collect();
    let apk_path = updates_dir.join(&safe_name);
    if apk_path.exists() {
        let _ = fs::remove_file(&apk_path);
    }

    let ts = chrono::Utc::now().timestamp_millis();
    let fresh_url = if download_url.contains('?') {
        format!("{download_url}&t={ts}")
    } else {
        format!("{download_url}?t={ts}")
    };

    download_single_file_with_progress(
        progress,
        client,
        "apk-self-update",
        "Updating GoLauncher Mobile",
        &safe_name,
        &DownloadTaskItem {
            url: fresh_url,
            dest: apk_path.clone(),
            sha1: None,
            sha512: None,
            expected_size: None,
            fast_exist_check: false,
        },
    )
    .await?;

    Ok(apk_path)
}
