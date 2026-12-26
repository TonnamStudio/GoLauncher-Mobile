use crate::api::curseforge::search_curseforge;
use crate::api::github::lookup_github_repo_as_item;
use crate::api::modrinth::search_modrinth;
use crate::models::{ContentType, ModLoaderType, UnifiedSearchItem};
use std::collections::HashMap;

/// Normalizes a project title/slug so identical projects across Modrinth and CurseForge merge into ONE card!
pub fn normalize_dedup_key(title: &str, slug: &str) -> String {
    let clean_title: String = title
        .to_lowercase()
        .replace("(fabric/forge)", "")
        .replace("[fabric/forge]", "")
        .replace("(fabric)", "")
        .replace("(forge)", "")
        .replace("- fabric", "")
        .replace("- forge", "")
        .chars()
        .filter(|c| c.is_ascii_alphanumeric())
        .collect();

    if !clean_title.is_empty() {
        clean_title
    } else {
        slug.to_lowercase()
            .chars()
            .filter(|c| c.is_ascii_alphanumeric())
            .collect()
    }
}

/// Searches Modrinth, CurseForge, and GitHub simultaneously and deduplicates matching projects!
pub async fn search_unified_hub(
    client: &reqwest::Client,
    curseforge_api_key: &str,
    query: &str,
    content_type: &ContentType,
    mc_version: Option<&str>,
    loader: Option<&ModLoaderType>,
    source_filter: Option<&str>, // "all" | "modrinth" | "curseforge" | "github"
) -> anyhow::Result<Vec<UnifiedSearchItem>> {
    let filter = source_filter.unwrap_or("all").to_lowercase();

    let mr_fut = async {
        if filter == "all" || filter == "modrinth" {
            search_modrinth(client, query, content_type, mc_version, loader, 28)
                .await
                .unwrap_or_default()
        } else {
            vec![]
        }
    };

    let cf_fut = async {
        if filter == "all" || filter == "curseforge" {
            search_curseforge(
                client,
                curseforge_api_key,
                query,
                content_type,
                mc_version,
                loader,
                28,
            )
            .await
            .unwrap_or_default()
        } else {
            vec![]
        }
    };

    let gh_fut = async {
        if (filter == "all" || filter == "github") && !query.trim().is_empty() {
            lookup_github_repo_as_item(client, query, content_type).await
        } else {
            None
        }
    };

    let (mr_items, cf_items, gh_item) = tokio::join!(mr_fut, cf_fut, gh_fut);

    let mut merged: Vec<UnifiedSearchItem> = Vec::new();
    let mut key_to_idx: HashMap<String, usize> = HashMap::new();

    if let Some(gh) = gh_item {
        merged.push(gh);
    }

    // Insert Modrinth results first
    for item in mr_items {
        let key = normalize_dedup_key(&item.title, &item.slug);
        key_to_idx.insert(key, merged.len());
        merged.push(item);
    }

    // Merge CurseForge results into matching Modrinth cards or append new CurseForge-exclusive cards!
    for cf_item in cf_items {
        let key = normalize_dedup_key(&cf_item.title, &cf_item.slug);
        if let Some(&idx) = key_to_idx.get(&key) {
            let existing = &mut merged[idx];
            existing.total_downloads = existing.total_downloads.saturating_add(cf_item.total_downloads);
            if existing.icon_url.is_none() {
                existing.icon_url = cf_item.icon_url;
            }
            for src in cf_item.sources {
                if !existing.sources.iter().any(|s| s.source == src.source) {
                    existing.sources.push(src);
                }
            }
        } else {
            key_to_idx.insert(key, merged.len());
            merged.push(cf_item);
        }
    }

    // Sort unified results by relevance + total downloads when query is empty
    if query.trim().is_empty() {
        merged.sort_by(|a, b| b.total_downloads.cmp(&a.total_downloads));
    }

    Ok(merged)
}
