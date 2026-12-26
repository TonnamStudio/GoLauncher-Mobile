use crate::models::{
    ContentType, ModLoaderType, ModpackVersionEntry, ProjectDetailsInfo, ProjectGalleryImage,
    SourceMatch, UnifiedSearchItem,
};
use serde::Deserialize;
use serde_json::Value;

const MODRINTH_API: &str = "https://api.modrinth.com/v2";

#[derive(Debug, Clone)]
pub struct ResolvedDownloadFile {
    pub project_id: String,
    pub version_id: String,
    pub version_name: String,
    pub project_title: String,
    pub author: Option<String>,
    pub icon_url: Option<String>,
    pub file_name: String,
    pub download_url: String,
    pub sha512: Option<String>,
    pub required_dependencies: Vec<String>,
}

#[derive(Deserialize)]
struct ModrinthSearchResponse {
    hits: Vec<ModrinthHit>,
}

#[derive(Deserialize)]
struct ModrinthHit {
    project_id: String,
    slug: String,
    title: String,
    author: String,
    description: String,
    icon_url: Option<String>,
    downloads: u64,
    categories: Option<Vec<String>>,
    versions: Option<Vec<String>>,
    date_modified: Option<String>,
}

pub fn content_type_to_modrinth(ct: &ContentType) -> &'static str {
    match ct {
        ContentType::Mod => "mod",
        ContentType::Modpack => "modpack",
        ContentType::ResourcePack => "resourcepack",
        ContentType::Shader => "shader",
        ContentType::Datapack | ContentType::World => "datapack",
    }
}

pub async fn search_modrinth(
    client: &reqwest::Client,
    query: &str,
    content_type: &ContentType,
    mc_version: Option<&str>,
    loader: Option<&ModLoaderType>,
    limit: usize,
) -> anyhow::Result<Vec<UnifiedSearchItem>> {
    let mut facets: Vec<Vec<String>> = vec![vec![format!(
        "project_type:{}",
        content_type_to_modrinth(content_type)
    )]];

    if let Some(ver) = mc_version.filter(|v| !v.is_empty()) {
        facets.push(vec![format!("versions:{ver}")]);
    }

    // Filter by loader only for Mods and Modpacks (Shaders/ResourcePacks are loader-agnostic)
    if matches!(content_type, ContentType::Mod | ContentType::Modpack) {
        if let Some(ld) = loader {
            if *ld != ModLoaderType::Vanilla {
                facets.push(vec![format!("categories:{}", ld.as_str())]);
            }
        }
    }

    let facets_json = serde_json::to_string(&facets)?;
    let url = format!(
        "{MODRINTH_API}/search?query={}&facets={}&limit={}",
        urlencoding::encode(query),
        urlencoding::encode(&facets_json),
        limit.clamp(1, 50)
    );

    let resp: ModrinthSearchResponse = client
        .get(&url)
        .send()
        .await?
        .error_for_status()?
        .json()
        .await?;

    let known_loaders = ["fabric", "forge", "neoforge", "quilt"];
    let mut out = Vec::with_capacity(resp.hits.len());

    for hit in resp.hits {
        let cats = hit.categories.unwrap_or_default();
        let loaders: Vec<String> = cats
            .iter()
            .filter(|c| known_loaders.contains(&c.as_str()))
            .cloned()
            .collect();

        out.push(UnifiedSearchItem {
            unified_id: format!("mr:{}", hit.project_id),
            title: hit.title,
            slug: hit.slug.clone(),
            author: hit.author,
            description: hit.description,
            icon_url: hit.icon_url,
            content_type: content_type.clone(),
            total_downloads: hit.downloads,
            categories: cats,
            loaders,
            game_versions: hit.versions.unwrap_or_default(),
            sources: vec![SourceMatch {
                source: "modrinth".to_string(),
                project_id: hit.project_id.clone(),
                slug: hit.slug.clone(),
                url: Some(format!("https://modrinth.com/{}/{}", content_type_to_modrinth(content_type), hit.slug)),
                downloads: hit.downloads,
                latest_version_id: None,
            }],
            primary_source: "modrinth".to_string(),
            updated_at: hit.date_modified,
        });
    }

    Ok(out)
}

pub async fn resolve_modrinth_download(
    client: &reqwest::Client,
    project_id_or_slug: &str,
    content_type: &ContentType,
    mc_version: &str,
    loader: &ModLoaderType,
) -> anyhow::Result<ResolvedDownloadFile> {
    // Fetch project details for title & icon
    let proj_url = format!(
        "{MODRINTH_API}/project/{}",
        urlencoding::encode(project_id_or_slug)
    );
    let proj: Value = client
        .get(&proj_url)
        .send()
        .await?
        .error_for_status()?
        .json()
        .await?;

    let project_id = proj
        .get("id")
        .and_then(|v| v.as_str())
        .unwrap_or(project_id_or_slug)
        .to_string();
    let project_title = proj
        .get("title")
        .and_then(|v| v.as_str())
        .unwrap_or(project_id_or_slug)
        .to_string();
    let icon_url = proj
        .get("icon_url")
        .and_then(|v| v.as_str())
        .map(|s| s.to_string());

    let mut query_params: Vec<String> = Vec::new();
    if !mc_version.trim().is_empty() {
        let gv_param = serde_json::to_string(&vec![mc_version.trim()])?;
        query_params.push(format!("game_versions={}", urlencoding::encode(&gv_param)));
    }

    if matches!(content_type, ContentType::Mod | ContentType::Modpack)
        && *loader != ModLoaderType::Vanilla
    {
        let loaders_vec = if *loader == ModLoaderType::Quilt {
            vec!["quilt", "fabric"]
        } else {
            vec![loader.as_str()]
        };
        let ld_param = serde_json::to_string(&loaders_vec)?;
        query_params.push(format!("loaders={}", urlencoding::encode(&ld_param)));
    }

    let ver_url = if query_params.is_empty() {
        format!(
            "{MODRINTH_API}/project/{}/version",
            urlencoding::encode(&project_id)
        )
    } else {
        format!(
            "{MODRINTH_API}/project/{}/version?{}",
            urlencoding::encode(&project_id),
            query_params.join("&")
        )
    };

    let mut versions: Vec<Value> = client
        .get(&ver_url)
        .send()
        .await?
        .error_for_status()?
        .json()
        .await?;

    // Fallback for ResourcePacks/Shaders if exact game_version tag wasn't set by author
    if versions.is_empty()
        && matches!(
            content_type,
            ContentType::ResourcePack | ContentType::Shader | ContentType::Datapack
        )
    {
        let fallback_url = format!(
            "{MODRINTH_API}/project/{}/version",
            urlencoding::encode(&project_id)
        );
        versions = client
            .get(&fallback_url)
            .send()
            .await?
            .error_for_status()?
            .json()
            .await?;
    }

    let chosen = versions.first().ok_or_else(|| {
        anyhow::anyhow!(
            "No compatible Modrinth file found for '{}' on Minecraft {} ({})",
            project_title,
            mc_version,
            loader.as_str()
        )
    })?;

    let version_id = chosen
        .get("id")
        .and_then(|v| v.as_str())
        .unwrap_or_default()
        .to_string();
    let version_name = chosen
        .get("version_number")
        .or_else(|| chosen.get("name"))
        .and_then(|v| v.as_str())
        .unwrap_or("latest")
        .to_string();

    let files = chosen
        .get("files")
        .and_then(|v| v.as_array())
        .ok_or_else(|| anyhow::anyhow!("ไม่พบรายการไฟล์ดาวน์โหลดจาก Modrinth"))?;

    let primary_file = files
        .iter()
        .find(|f| f.get("primary").and_then(|v| v.as_bool()) == Some(true))
        .or_else(|| files.first())
        .ok_or_else(|| anyhow::anyhow!("รายการไฟล์ของ Modrinth ว่างเปล่า"))?;

    let file_name = primary_file
        .get("filename")
        .and_then(|v| v.as_str())
        .unwrap_or("mod.jar")
        .to_string();
    let download_url = primary_file
        .get("url")
        .and_then(|v| v.as_str())
        .ok_or_else(|| anyhow::anyhow!("ไม่พบ URL ดาวน์โหลดจาก Modrinth"))?
        .to_string();
    let sha512 = primary_file
        .pointer("/hashes/sha512")
        .and_then(|v| v.as_str())
        .map(|s| s.to_string());

    let mut required_dependencies = Vec::new();
    if let Some(deps) = chosen.get("dependencies").and_then(|v| v.as_array()) {
        for dep in deps {
            if dep.get("dependency_type").and_then(|v| v.as_str()) == Some("required") {
                if let Some(dep_pid) = dep.get("project_id").and_then(|v| v.as_str()) {
                    required_dependencies.push(dep_pid.to_string());
                }
            }
        }
    }

    Ok(ResolvedDownloadFile {
        project_id,
        version_id,
        version_name,
        project_title,
        author: None,
        icon_url,
        file_name,
        download_url,
        sha512,
        required_dependencies,
    })
}

/// Lists all available versions of a Modrinth Modpack (or project) for the version selector modal.
pub async fn list_modrinth_versions(
    client: &reqwest::Client,
    project_id_or_slug: &str,
) -> anyhow::Result<Vec<ModpackVersionEntry>> {
    let url = format!(
        "{MODRINTH_API}/project/{}/version",
        urlencoding::encode(project_id_or_slug)
    );
    let versions: Vec<Value> = client
        .get(&url)
        .send()
        .await?
        .error_for_status()?
        .json()
        .await?;

    let mut out = Vec::with_capacity(versions.len());
    for v in versions {
        let Some(files) = v.get("files").and_then(|f| f.as_array()) else {
            continue;
        };
        let Some(primary) = files
            .iter()
            .find(|f| f.get("primary").and_then(|b| b.as_bool()) == Some(true))
            .or_else(|| files.first())
        else {
            continue;
        };
        let Some(download_url) = primary.get("url").and_then(|u| u.as_str()) else {
            continue;
        };

        let version_id = v
            .get("id")
            .and_then(|s| s.as_str())
            .unwrap_or_default()
            .to_string();
        let version_number = v
            .get("version_number")
            .and_then(|s| s.as_str())
            .unwrap_or("1.0.0")
            .to_string();
        let name = v
            .get("name")
            .and_then(|s| s.as_str())
            .unwrap_or(&version_number)
            .to_string();
        let release_type = v
            .get("version_type")
            .and_then(|s| s.as_str())
            .unwrap_or("release")
            .to_lowercase();
        let published_at = v
            .get("date_published")
            .and_then(|s| s.as_str())
            .unwrap_or_default()
            .chars()
            .take(10)
            .collect::<String>();

        let game_versions: Vec<String> = v
            .get("game_versions")
            .and_then(|a| a.as_array())
            .map(|arr| {
                arr.iter()
                    .filter_map(|x| x.as_str().map(|s| s.to_string()))
                    .collect()
            })
            .unwrap_or_default();

        let loaders: Vec<String> = v
            .get("loaders")
            .and_then(|a| a.as_array())
            .map(|arr| {
                arr.iter()
                    .filter_map(|x| x.as_str().map(|s| s.to_string()))
                    .collect()
            })
            .unwrap_or_default();

        let file_name = primary
            .get("filename")
            .and_then(|s| s.as_str())
            .unwrap_or("modpack.mrpack")
            .to_string();
        let sha512 = primary
            .pointer("/hashes/sha512")
            .and_then(|s| s.as_str())
            .map(|s| s.to_string());

        out.push(ModpackVersionEntry {
            version_id,
            name,
            version_number,
            release_type,
            game_versions,
            loaders,
            published_at,
            file_name,
            download_url: download_url.to_string(),
            sha512,
            source: "modrinth".to_string(),
        });
    }

    Ok(out)
}

pub async fn fetch_modrinth_project_details(
    client: &reqwest::Client,
    project_id_or_slug: &str,
) -> anyhow::Result<ProjectDetailsInfo> {
    let url = format!(
        "{MODRINTH_API}/project/{}",
        urlencoding::encode(project_id_or_slug)
    );
    let proj: Value = client
        .get(&url)
        .send()
        .await?
        .error_for_status()?
        .json()
        .await?;

    let id = proj
        .get("id")
        .and_then(|v| v.as_str())
        .unwrap_or(project_id_or_slug)
        .to_string();
    let slug = proj
        .get("slug")
        .and_then(|v| v.as_str())
        .unwrap_or(&id)
        .to_string();
    let project_type = proj
        .get("project_type")
        .and_then(|v| v.as_str())
        .unwrap_or("mod");

    let title = proj
        .get("title")
        .and_then(|v| v.as_str())
        .unwrap_or(&slug)
        .to_string();
    let summary = proj
        .get("description")
        .and_then(|v| v.as_str())
        .unwrap_or_default()
        .to_string();
    let body = proj
        .get("body")
        .and_then(|v| v.as_str())
        .unwrap_or(&summary)
        .to_string();
    let icon_url = proj
        .get("icon_url")
        .and_then(|v| v.as_str())
        .map(|s| s.to_string());
    let downloads = proj
        .get("downloads")
        .and_then(|v| v.as_u64())
        .unwrap_or(0);

    let categories: Vec<String> = proj
        .get("categories")
        .and_then(|v| v.as_array())
        .map(|arr| {
            arr.iter()
                .filter_map(|x| x.as_str().map(|s| s.to_string()))
                .collect()
        })
        .unwrap_or_default();

    let gallery: Vec<ProjectGalleryImage> = proj
        .get("gallery")
        .and_then(|v| v.as_array())
        .map(|arr| {
            arr.iter()
                .filter_map(|g| {
                    let img_url = g.get("url").and_then(|v| v.as_str())?.to_string();
                    let img_title = g
                        .get("title")
                        .and_then(|v| v.as_str())
                        .filter(|s| !s.is_empty())
                        .map(|s| s.to_string());
                    Some(ProjectGalleryImage {
                        url: img_url,
                        title: img_title,
                    })
                })
                .collect()
        })
        .unwrap_or_default();

    Ok(ProjectDetailsInfo {
        project_id: id,
        source: "modrinth".to_string(),
        title,
        author: "Modrinth Creator".to_string(),
        summary,
        body,
        icon_url,
        web_url: Some(format!("https://modrinth.com/{project_type}/{slug}")),
        downloads,
        categories,
        gallery,
    })
}

/// Identifies a local file by its SHA-512 hash on Modrinth (returns `(project_id, version_id, version_name, title, icon_url)`).
pub async fn identify_by_sha512(
    client: &reqwest::Client,
    sha512: &str,
) -> Option<(String, String, String, String, Option<String>)> {
    let ver_url = format!("{MODRINTH_API}/version_file/{sha512}?algorithm=sha512");
    let ver_json: Value = client.get(&ver_url).send().await.ok()?.json().await.ok()?;
    let project_id = ver_json.get("project_id")?.as_str()?.to_string();
    let version_id = ver_json.get("id")?.as_str()?.to_string();
    let version_name = ver_json
        .get("version_number")
        .and_then(|v| v.as_str())
        .unwrap_or("installed")
        .to_string();

    let proj_url = format!("{MODRINTH_API}/project/{project_id}");
    let proj_json: Value = client.get(&proj_url).send().await.ok()?.json().await.ok()?;
    let title = proj_json
        .get("title")
        .and_then(|v| v.as_str())
        .unwrap_or(&project_id)
        .to_string();
    let icon_url = proj_json
        .get("icon_url")
        .and_then(|v| v.as_str())
        .map(|s| s.to_string());

    Some((project_id, version_id, version_name, title, icon_url))
}
