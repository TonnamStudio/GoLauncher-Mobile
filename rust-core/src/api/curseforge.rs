use crate::api::modrinth::ResolvedDownloadFile;
use crate::models::{
    ContentType, ModLoaderType, ModpackVersionEntry, ProjectDetailsInfo, ProjectGalleryImage,
    SourceMatch, UnifiedSearchItem,
};
use serde_json::{json, Value};

const CF_API: &str = "https://api.curseforge.com/v1";
const MINECRAFT_GAME_ID: u32 = 432;

pub fn content_type_to_cf_class(ct: &ContentType) -> u32 {
    match ct {
        ContentType::Mod => 6,
        ContentType::Modpack => 4471,
        ContentType::ResourcePack => 12,
        ContentType::Shader => 6552,
        ContentType::World => 17,
        ContentType::Datapack => 6945,
    }
}

pub fn loader_to_cf_type(loader: &ModLoaderType) -> Option<u32> {
    match loader {
        ModLoaderType::Forge => Some(1),
        ModLoaderType::Fabric => Some(4),
        ModLoaderType::Quilt => Some(5),
        ModLoaderType::Neoforge => Some(6),
        ModLoaderType::Vanilla => None,
    }
}

pub async fn search_curseforge(
    client: &reqwest::Client,
    api_key: &str,
    query: &str,
    content_type: &ContentType,
    mc_version: Option<&str>,
    loader: Option<&ModLoaderType>,
    limit: usize,
) -> anyhow::Result<Vec<UnifiedSearchItem>> {
    let key = api_key.trim();
    if key.is_empty() {
        return Ok(vec![]);
    }

    let class_id = content_type_to_cf_class(content_type);
    let mut url = format!(
        "{CF_API}/mods/search?gameId={MINECRAFT_GAME_ID}&classId={class_id}&searchFilter={}&pageSize={}&sortField=2&sortOrder=desc",
        urlencoding::encode(query),
        limit.clamp(1, 50)
    );

    if let Some(ver) = mc_version.filter(|v| !v.is_empty()) {
        url.push_str(&format!("&gameVersion={}", urlencoding::encode(ver)));
    }

    if matches!(content_type, ContentType::Mod | ContentType::Modpack) {
        if let Some(ld) = loader.and_then(loader_to_cf_type) {
            url.push_str(&format!("&modLoaderType={ld}"));
        }
    }

    let resp = client
        .get(&url)
        .header("x-api-key", key)
        .header("Accept", "application/json")
        .send()
        .await?;

    if !resp.status().is_success() {
        return Ok(vec![]);
    }

    let body: Value = resp.json().await?;
    let Some(items) = body.get("data").and_then(|v| v.as_array()) else {
        return Ok(vec![]);
    };

    let mut out = Vec::with_capacity(items.len());
    for item in items {
        let id = item
            .get("id")
            .and_then(|v| v.as_u64())
            .unwrap_or_default()
            .to_string();
        let title = item
            .get("name")
            .and_then(|v| v.as_str())
            .unwrap_or("Unknown")
            .to_string();
        let slug = item
            .get("slug")
            .and_then(|v| v.as_str())
            .unwrap_or(&id)
            .to_string();
        let summary = item
            .get("summary")
            .and_then(|v| v.as_str())
            .unwrap_or_default()
            .to_string();
        let downloads = item
            .get("downloadCount")
            .and_then(|v| v.as_f64())
            .unwrap_or(0.0) as u64;
        let author = item
            .get("authors")
            .and_then(|v| v.as_array())
            .and_then(|a| a.first())
            .and_then(|o| o.get("name"))
            .and_then(|v| v.as_str())
            .unwrap_or("Unknown")
            .to_string();
        let icon_url = item
            .pointer("/logo/thumbnailUrl")
            .or_else(|| item.pointer("/logo/url"))
            .and_then(|v| v.as_str())
            .map(|s| s.to_string());
        let web_url = item
            .pointer("/links/websiteUrl")
            .and_then(|v| v.as_str())
            .map(|s| s.to_string());

        let categories: Vec<String> = item
            .get("categories")
            .and_then(|v| v.as_array())
            .map(|arr| {
                arr.iter()
                    .filter_map(|c| c.get("name").and_then(|v| v.as_str()))
                    .map(|s| s.to_string())
                    .collect()
            })
            .unwrap_or_default();

        out.push(UnifiedSearchItem {
            unified_id: format!("cf:{id}"),
            title,
            slug: slug.clone(),
            author,
            description: summary,
            icon_url,
            content_type: content_type.clone(),
            total_downloads: downloads,
            categories,
            loaders: vec![],
            game_versions: vec![],
            sources: vec![SourceMatch {
                source: "curseforge".to_string(),
                project_id: id,
                slug,
                url: web_url,
                downloads,
                latest_version_id: None,
            }],
            primary_source: "curseforge".to_string(),
            updated_at: item
                .get("dateModified")
                .and_then(|v| v.as_str())
                .map(|s| s.to_string()),
        });
    }

    Ok(out)
}

pub async fn resolve_curseforge_download(
    client: &reqwest::Client,
    api_key: &str,
    mod_id: &str,
    content_type: &ContentType,
    mc_version: &str,
    loader: &ModLoaderType,
) -> anyhow::Result<ResolvedDownloadFile> {
    let key = api_key.trim();
    if key.is_empty() {
        anyhow::bail!("Please enter your CurseForge API Key in Options & Accounts to download from CurseForge.");
    }

    let mod_resp: Value = client
        .get(format!("{CF_API}/mods/{mod_id}"))
        .header("x-api-key", key)
        .send()
        .await?
        .error_for_status()?
        .json()
        .await?;

    let mod_data = mod_resp
        .get("data")
        .ok_or_else(|| anyhow::anyhow!("ไม่พบข้อมูลมอด CurseForge #{mod_id}"))?;
    let project_title = mod_data
        .get("name")
        .and_then(|v| v.as_str())
        .unwrap_or(mod_id)
        .to_string();
    let author = mod_data
        .get("authors")
        .and_then(|v| v.as_array())
        .and_then(|a| a.first())
        .and_then(|o| o.get("name"))
        .and_then(|v| v.as_str())
        .map(|s| s.to_string());
    let icon_url = mod_data
        .pointer("/logo/thumbnailUrl")
        .and_then(|v| v.as_str())
        .map(|s| s.to_string());

    let mut files_url = format!("{CF_API}/mods/{mod_id}/files?pageSize=20");
    if !mc_version.trim().is_empty() {
        files_url.push_str(&format!(
            "&gameVersion={}",
            urlencoding::encode(mc_version.trim())
        ));
    }
    if matches!(content_type, ContentType::Mod | ContentType::Modpack) {
        if let Some(ld) = loader_to_cf_type(loader) {
            files_url.push_str(&format!("&modLoaderType={ld}"));
        }
    }

    let files_resp: Value = client
        .get(&files_url)
        .header("x-api-key", key)
        .send()
        .await?
        .error_for_status()?
        .json()
        .await?;

    let mut files_arr = files_resp
        .get("data")
        .and_then(|v| v.as_array())
        .cloned()
        .unwrap_or_default();

    // Fallback without strict gameVersion filter for Shaders / ResourcePacks
    if files_arr.is_empty()
        && matches!(
            content_type,
            ContentType::ResourcePack | ContentType::Shader | ContentType::World
        )
    {
        let fb: Value = client
            .get(format!("{CF_API}/mods/{mod_id}/files?pageSize=10"))
            .header("x-api-key", key)
            .send()
            .await?
            .error_for_status()?
            .json()
            .await?;
        files_arr = fb
            .get("data")
            .and_then(|v| v.as_array())
            .cloned()
            .unwrap_or_default();
    }

    let chosen = files_arr.first().ok_or_else(|| {
        anyhow::anyhow!(
            "No compatible CurseForge file found for '{}' on Minecraft {} ({})",
            project_title,
            mc_version,
            loader.as_str()
        )
    })?;

    extract_cf_file_info(mod_id, &project_title, author, icon_url, chosen)
}

pub async fn resolve_curseforge_specific_file(
    client: &reqwest::Client,
    api_key: &str,
    mod_id: u64,
    file_id: u64,
) -> anyhow::Result<ResolvedDownloadFile> {
    let key = api_key.trim();
    if key.is_empty() {
        anyhow::bail!("A CurseForge API Key is required to download CurseForge modpack files.");
    }

    let file_resp: Value = client
        .get(format!("{CF_API}/mods/{mod_id}/files/{file_id}"))
        .header("x-api-key", key)
        .send()
        .await?
        .error_for_status()?
        .json()
        .await?;

    let chosen = file_resp
        .get("data")
        .ok_or_else(|| anyhow::anyhow!("ไม่พบไฟล์ CurseForge {mod_id}/{file_id}"))?;

    let title = chosen
        .get("displayName")
        .or_else(|| chosen.get("fileName"))
        .and_then(|v| v.as_str())
        .unwrap_or("CurseForge Mod")
        .to_string();

    extract_cf_file_info(&mod_id.to_string(), &title, None, None, chosen)
}

fn extract_cf_file_info(
    mod_id: &str,
    project_title: &str,
    author: Option<String>,
    icon_url: Option<String>,
    chosen: &Value,
) -> anyhow::Result<ResolvedDownloadFile> {
    let file_id = chosen
        .get("id")
        .and_then(|v| v.as_u64())
        .ok_or_else(|| anyhow::anyhow!("CurseForge file missing id"))?;
    let file_name = chosen
        .get("fileName")
        .and_then(|v| v.as_str())
        .unwrap_or("mod.jar")
        .to_string();
    let version_name = chosen
        .get("displayName")
        .and_then(|v| v.as_str())
        .unwrap_or(&file_name)
        .to_string();

    let download_url = chosen
        .get("downloadUrl")
        .and_then(|v| v.as_str())
        .map(|s| s.to_string())
        .unwrap_or_else(|| {
            // Standard ForgeCDN fallback structure
            let major = file_id / 1000;
            let minor = file_id % 1000;
            format!(
                "https://edge.forgecdn.net/files/{major}/{minor}/{}",
                urlencoding::encode(&file_name)
            )
        });

    // relationType == 3 means RequiredDependency in CurseForge Core API
    let mut required_dependencies = Vec::new();
    if let Some(deps) = chosen.get("dependencies").and_then(|v| v.as_array()) {
        for dep in deps {
            if dep.get("relationType").and_then(|v| v.as_u64()) == Some(3) {
                if let Some(dep_mod_id) = dep.get("modId").and_then(|v| v.as_u64()) {
                    required_dependencies.push(dep_mod_id.to_string());
                }
            }
        }
    }

    Ok(ResolvedDownloadFile {
        project_id: mod_id.to_string(),
        version_id: file_id.to_string(),
        version_name,
        project_title: project_title.to_string(),
        author,
        icon_url,
        file_name,
        download_url,
        sha512: None,
        required_dependencies,
    })
}

/// Lists all available files/versions of a CurseForge Modpack for the version selector modal.
pub async fn list_curseforge_versions(
    client: &reqwest::Client,
    api_key: &str,
    mod_id: &str,
) -> anyhow::Result<Vec<ModpackVersionEntry>> {
    let key = api_key.trim();
    if key.is_empty() {
        anyhow::bail!(
            "Please configure your CurseForge API Key in Options & Accounts to view CurseForge versions."
        );
    }

    let resp: Value = client
        .get(format!("{CF_API}/mods/{mod_id}/files?pageSize=50"))
        .header("x-api-key", key)
        .send()
        .await?
        .error_for_status()?
        .json()
        .await?;

    let files = resp
        .get("data")
        .and_then(|v| v.as_array())
        .cloned()
        .unwrap_or_default();

    let known_loaders = ["fabric", "forge", "neoforge", "quilt"];
    let mut out = Vec::with_capacity(files.len());

    for f in files {
        let Some(file_id) = f.get("id").and_then(|v| v.as_u64()) else {
            continue;
        };
        let file_name = f
            .get("fileName")
            .and_then(|v| v.as_str())
            .unwrap_or("modpack.zip")
            .to_string();
        let display_name = f
            .get("displayName")
            .and_then(|v| v.as_str())
            .unwrap_or(&file_name)
            .to_string();

        let release_type = match f.get("releaseType").and_then(|v| v.as_u64()).unwrap_or(1) {
            2 => "beta",
            3 => "alpha",
            _ => "release",
        }
        .to_string();

        let published_at = f
            .get("fileDate")
            .and_then(|v| v.as_str())
            .unwrap_or_default()
            .chars()
            .take(10)
            .collect::<String>();

        let mut game_versions = Vec::new();
        let mut loaders = Vec::new();
        if let Some(gv_arr) = f.get("gameVersions").and_then(|v| v.as_array()) {
            for tag in gv_arr.iter().filter_map(|x| x.as_str()) {
                let low = tag.to_lowercase();
                if known_loaders.contains(&low.as_str()) {
                    if !loaders.contains(&low) {
                        loaders.push(low);
                    }
                } else if tag.chars().next().map(|c| c.is_ascii_digit()).unwrap_or(false) {
                    game_versions.push(tag.to_string());
                }
            }
        }

        let download_url = f
            .get("downloadUrl")
            .and_then(|v| v.as_str())
            .map(|s| s.to_string())
            .unwrap_or_else(|| {
                let major = file_id / 1000;
                let minor = file_id % 1000;
                format!(
                    "https://edge.forgecdn.net/files/{major}/{minor}/{}",
                    urlencoding::encode(&file_name)
                )
            });

        out.push(ModpackVersionEntry {
            version_id: file_id.to_string(),
            name: display_name.clone(),
            version_number: display_name,
            release_type,
            game_versions,
            loaders,
            published_at,
            file_name,
            download_url,
            sha512: None,
            source: "curseforge".to_string(),
        });
    }

    Ok(out)
}

pub async fn fetch_curseforge_project_details(
    client: &reqwest::Client,
    api_key: &str,
    mod_id: &str,
) -> anyhow::Result<ProjectDetailsInfo> {
    let key = api_key.trim();
    if key.is_empty() {
        anyhow::bail!("CurseForge API Key is required to load CurseForge project details.");
    }

    let resp: Value = client
        .get(format!("{CF_API}/mods/{mod_id}"))
        .header("x-api-key", key)
        .send()
        .await?
        .error_for_status()?
        .json()
        .await?;

    let data = resp
        .get("data")
        .ok_or_else(|| anyhow::anyhow!("CurseForge project #{mod_id} not found"))?;

    let title = data
        .get("name")
        .and_then(|v| v.as_str())
        .unwrap_or(mod_id)
        .to_string();
    let summary = data
        .get("summary")
        .and_then(|v| v.as_str())
        .unwrap_or_default()
        .to_string();
    let author = data
        .get("authors")
        .and_then(|v| v.as_array())
        .and_then(|a| a.first())
        .and_then(|o| o.get("name"))
        .and_then(|v| v.as_str())
        .unwrap_or("CurseForge Author")
        .to_string();
    let icon_url = data
        .pointer("/logo/thumbnailUrl")
        .or_else(|| data.pointer("/logo/url"))
        .and_then(|v| v.as_str())
        .map(|s| s.to_string());
    let web_url = data
        .pointer("/links/websiteUrl")
        .and_then(|v| v.as_str())
        .map(|s| s.to_string());
    let downloads = data
        .get("downloadCount")
        .and_then(|v| v.as_f64())
        .unwrap_or(0.0) as u64;

    let categories: Vec<String> = data
        .get("categories")
        .and_then(|v| v.as_array())
        .map(|arr| {
            arr.iter()
                .filter_map(|c| c.get("name").and_then(|v| v.as_str()).map(|s| s.to_string()))
                .collect()
        })
        .unwrap_or_default();

    let gallery: Vec<ProjectGalleryImage> = data
        .get("screenshots")
        .and_then(|v| v.as_array())
        .map(|arr| {
            arr.iter()
                .filter_map(|s| {
                    let url = s.get("url").and_then(|v| v.as_str())?.to_string();
                    let title = s
                        .get("title")
                        .and_then(|v| v.as_str())
                        .filter(|t| !t.is_empty())
                        .map(|t| t.to_string());
                    Some(ProjectGalleryImage { url, title })
                })
                .collect()
        })
        .unwrap_or_default();

    Ok(ProjectDetailsInfo {
        project_id: mod_id.to_string(),
        source: "curseforge".to_string(),
        title,
        author,
        summary: summary.clone(),
        body: summary,
        icon_url,
        web_url,
        downloads,
        categories,
        gallery,
    })
}

/// Identifies a local file by its CurseForge Murmur2 fingerprint.
pub async fn identify_by_murmur2(
    client: &reqwest::Client,
    api_key: &str,
    fingerprint: u32,
) -> Option<(String, String, String)> {
    let key = api_key.trim();
    if key.is_empty() {
        return None;
    }
    let resp: Value = client
        .post(format!("{CF_API}/fingerprints/{MINECRAFT_GAME_ID}"))
        .header("x-api-key", key)
        .json(&json!({ "fingerprints": [fingerprint] }))
        .send()
        .await
        .ok()?
        .json()
        .await
        .ok()?;

    let exact = resp
        .pointer("/data/exactMatches")?
        .as_array()?
        .first()?;
    let mod_id = exact.get("id")?.as_u64()?.to_string();
    let file_obj = exact.get("file")?;
    let file_id = file_obj.get("id")?.as_u64()?.to_string();
    let display_name = file_obj
        .get("displayName")
        .and_then(|v| v.as_str())
        .unwrap_or("CurseForge Mod")
        .to_string();

    Some((mod_id, file_id, display_name))
}
