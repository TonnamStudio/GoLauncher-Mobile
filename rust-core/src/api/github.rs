use crate::api::modrinth::ResolvedDownloadFile;
use crate::models::{ContentType, SourceMatch, UnifiedSearchItem};
use serde_json::Value;

/// Parses `owner/repo` from either `"owner/repo"` or `"https://github.com/owner/repo/..."`
pub fn parse_github_repo(input: &str) -> Option<(String, String)> {
    let trimmed = input.trim().trim_end_matches('/');
    if let Some(rest) = trimmed
        .strip_prefix("https://github.com/")
        .or_else(|| trimmed.strip_prefix("http://github.com/"))
        .or_else(|| trimmed.strip_prefix("github.com/"))
    {
        let parts: Vec<&str> = rest.split('/').collect();
        if parts.len() >= 2 && !parts[0].is_empty() && !parts[1].is_empty() {
            return Some((parts[0].to_string(), parts[1].to_string()));
        }
    } else if trimmed.matches('/').count() == 1 && !trimmed.contains(' ') {
        let (owner, repo) = trimmed.split_once('/')?;
        if !owner.is_empty() && !repo.is_empty() {
            return Some((owner.to_string(), repo.to_string()));
        }
    }
    None
}

pub async fn lookup_github_repo_as_item(
    client: &reqwest::Client,
    query: &str,
    content_type: &ContentType,
) -> Option<UnifiedSearchItem> {
    let (owner, repo) = parse_github_repo(query)?;
    let repo_json: Value = client
        .get(format!("https://api.github.com/repos/{owner}/{repo}"))
        .header("Accept", "application/vnd.github+json")
        .send()
        .await
        .ok()?
        .error_for_status()
        .ok()?
        .json()
        .await
        .ok()?;

    let full_name = format!("{owner}/{repo}");
    let desc = repo_json
        .get("description")
        .and_then(|v| v.as_str())
        .unwrap_or("GitHub Repository Release")
        .to_string();
    let stars = repo_json
        .get("stargazers_count")
        .and_then(|v| v.as_u64())
        .unwrap_or(0);
    let icon = repo_json
        .pointer("/owner/avatar_url")
        .and_then(|v| v.as_str())
        .map(|s| s.to_string());

    Some(UnifiedSearchItem {
        unified_id: format!("gh:{full_name}"),
        title: repo.clone(),
        slug: repo.to_lowercase(),
        author: owner,
        description: desc,
        icon_url: icon,
        content_type: content_type.clone(),
        total_downloads: stars,
        categories: vec!["GitHub Release".to_string()],
        loaders: vec![],
        game_versions: vec![],
        sources: vec![SourceMatch {
            source: "github".to_string(),
            project_id: full_name.clone(),
            slug: repo,
            url: Some(format!("https://github.com/{full_name}")),
            downloads: stars,
            latest_version_id: None,
        }],
        primary_source: "github".to_string(),
        updated_at: repo_json
            .get("updated_at")
            .and_then(|v| v.as_str())
            .map(|s| s.to_string()),
    })
}

pub async fn resolve_github_or_direct_url(
    client: &reqwest::Client,
    repo_or_url: &str,
    mc_version: &str,
) -> anyhow::Result<ResolvedDownloadFile> {
    let trimmed = repo_or_url.trim();

    // Case 1: Direct file URL (.jar, .zip, .mrpack)
    if (trimmed.starts_with("https://") || trimmed.starts_with("http://"))
        && (trimmed.contains(".jar") || trimmed.contains(".zip") || trimmed.contains(".mrpack"))
        && !trimmed.contains("github.com/")
        || trimmed.contains("/releases/download/")
    {
        let clean_path = trimmed.split('?').next().unwrap_or(trimmed);
        let file_name = clean_path
            .rsplit('/')
            .next()
            .filter(|s| !s.is_empty())
            .unwrap_or("downloaded_mod.jar")
            .to_string();
        let title = file_name
            .trim_end_matches(".jar")
            .trim_end_matches(".zip")
            .trim_end_matches(".mrpack")
            .to_string();

        return Ok(ResolvedDownloadFile {
            project_id: trimmed.to_string(),
            version_id: "direct".to_string(),
            version_name: "Direct URL".to_string(),
            project_title: title,
            author: Some("Direct URL".to_string()),
            icon_url: None,
            file_name,
            download_url: trimmed.to_string(),
            sha512: None,
            required_dependencies: vec![],
        });
    }

    // Case 2: GitHub owner/repo Releases
    let (owner, repo) = parse_github_repo(trimmed).ok_or_else(|| {
        anyhow::anyhow!("Invalid URL format. Please enter a direct .jar/.zip/.mrpack URL or GitHub owner/repo.")
    })?;

    let releases: Vec<Value> = client
        .get(format!(
            "https://api.github.com/repos/{owner}/{repo}/releases?per_page=10"
        ))
        .header("Accept", "application/vnd.github+json")
        .send()
        .await?
        .error_for_status()?
        .json()
        .await?;

    for rel in &releases {
        let tag = rel
            .get("tag_name")
            .and_then(|v| v.as_str())
            .unwrap_or("release");
        if let Some(assets) = rel.get("assets").and_then(|v| v.as_array()) {
            // Prefer asset matching mc_version first, otherwise first valid mod/pack asset
            let matching = assets
                .iter()
                .find(|a| {
                    let name = a
                        .get("name")
                        .and_then(|v| v.as_str())
                        .unwrap_or_default()
                        .to_lowercase();
                    is_usable_asset(&name) && name.contains(mc_version)
                })
                .or_else(|| {
                    assets.iter().find(|a| {
                        let name = a
                            .get("name")
                            .and_then(|v| v.as_str())
                            .unwrap_or_default()
                            .to_lowercase();
                        is_usable_asset(&name)
                    })
                });

            if let Some(asset) = matching {
                let file_name = asset
                    .get("name")
                    .and_then(|v| v.as_str())
                    .unwrap_or("github-mod.jar")
                    .to_string();
                let download_url = asset
                    .get("browser_download_url")
                    .and_then(|v| v.as_str())
                    .ok_or_else(|| anyhow::anyhow!("ไม่พบลิงก์ดาวน์โหลด Asset บน GitHub"))?
                    .to_string();

                return Ok(ResolvedDownloadFile {
                    project_id: format!("{owner}/{repo}"),
                    version_id: tag.to_string(),
                    version_name: tag.to_string(),
                    project_title: repo,
                    author: Some(owner),
                    icon_url: None,
                    file_name,
                    download_url,
                    sha512: None,
                    required_dependencies: vec![],
                });
            }
        }
    }

    anyhow::bail!("No .jar / .zip / .mrpack release assets found on GitHub for {owner}/{repo}")
}

fn is_usable_asset(name: &str) -> bool {
    (name.ends_with(".jar") || name.ends_with(".zip") || name.ends_with(".mrpack"))
        && !name.ends_with("-sources.jar")
        && !name.ends_with("-javadoc.jar")
        && !name.ends_with("-dev.jar")
}
