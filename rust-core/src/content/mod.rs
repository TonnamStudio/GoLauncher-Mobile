pub mod fingerprint;
pub mod jar_inspector;

use crate::api::curseforge::{
    identify_by_murmur2, resolve_curseforge_download, resolve_curseforge_specific_file,
    search_curseforge,
};
use crate::api::github::resolve_github_or_direct_url;
use crate::api::modrinth::{
    identify_by_sha512, resolve_modrinth_download, search_modrinth, ResolvedDownloadFile,
};
use crate::content::fingerprint::compute_file_fingerprints;
use crate::content::jar_inspector::{
    format_file_modified, image_bytes_to_data_url, image_file_to_data_url, inspect_jar_or_pack,
};
use crate::db::Database;
use crate::downloader::{download_batch, download_single_file, DownloadTaskItem};
use crate::models::{
    ContentType, GameProfile, InstalledContent, ModLoaderType, SavedServerEntry, ScreenshotEntry,
    WorldSaveEntry,
};
use crate::paths::LauncherPaths;
use crate::progress::ProgressHub;
use flate2::{read::GzDecoder, write::GzEncoder, Compression};
use serde_json::Value;
use std::collections::{HashMap, HashSet, VecDeque};
use std::fs;
use std::io::{Read, Write};
use std::path::Path;

pub async fn resolve_across_sources(
    client: &reqwest::Client,
    primary_source: &str,
    primary_id: &str,
    fallbacks: &[(String, String)],
    content_type: &ContentType,
    game_version: &str,
    loader: &ModLoaderType,
    cf_key: &str,
) -> anyhow::Result<(String, String, ResolvedDownloadFile)> {
    let mut attempts: Vec<(String, String)> =
        vec![(primary_source.to_lowercase(), primary_id.to_string())];
    for (s, id) in fallbacks {
        let sl = s.to_lowercase();
        if !attempts.iter().any(|(es, _)| es == &sl) {
            attempts.push((sl, id.clone()));
        }
    }

    let mut last_err = None;
    for (src, pid) in attempts {
        let res = match src.as_str() {
            "modrinth" => {
                resolve_modrinth_download(client, &pid, content_type, game_version, loader).await
            }
            "curseforge" => {
                resolve_curseforge_download(
                    client,
                    cf_key,
                    &pid,
                    content_type,
                    game_version,
                    loader,
                )
                .await
            }
            "github" => resolve_github_or_direct_url(client, &pid, game_version).await,
            _ => Err(anyhow::anyhow!("Unsupported content source: {src}")),
        };
        match res {
            Ok(file) => return Ok((src, pid, file)),
            Err(e) => last_err = Some(e),
        }
    }
    Err(last_err.unwrap_or_else(|| anyhow::anyhow!("No compatible file found for this version")))
}

#[allow(clippy::too_many_arguments)]
pub async fn install_content_with_dependencies(
    progress: &ProgressHub,
    client: &reqwest::Client,
    db: &Database,
    paths: &LauncherPaths,
    profile: &GameProfile,
    source: &str,
    project_id: &str,
    fallback_sources: &[(String, String)],
    content_type: ContentType,
    curseforge_api_key: &str,
    auto_deps: bool,
) -> anyhow::Result<Vec<InstalledContent>> {
    let profile_dir = paths.ensure_profile_dirs(&profile.slug)?;
    let mut installed_out = Vec::new();
    let mut visited: HashSet<String> = HashSet::new();

    for existing in db.list_installed_content(&profile.id)? {
        if let Some(pid) = existing.source_project_id {
            visited.insert(format!("{}:{}", existing.source, pid));
        }
    }

    let mut queue: VecDeque<(String, String, Vec<(String, String)>, ContentType)> =
        VecDeque::new();
    queue.push_back((
        source.to_lowercase(),
        project_id.to_string(),
        fallback_sources.to_vec(),
        content_type,
    ));

    while let Some((src, pid, fallbacks, ct)) = queue.pop_front() {
        let visit_key = format!("{src}:{pid}");
        if !visited.insert(visit_key) {
            continue;
        }

        let (winning_source, winning_pid, resolved) = resolve_across_sources(
            client,
            &src,
            &pid,
            &fallbacks,
            &ct,
            &profile.game_version,
            &profile.loader,
            curseforge_api_key,
        )
        .await?;

        visited.insert(format!("{winning_source}:{winning_pid}"));

        let dest_folder = profile_dir.join(ct.target_subfolder());
        fs::create_dir_all(&dest_folder)?;
        let dest_file = dest_folder.join(&resolved.file_name);

        progress.emit(
            "content-install",
            &format!("Installing {}", resolved.project_title),
            &resolved.file_name,
            35,
            100,
            false,
            None,
        );

        download_single_file(
            client,
            &DownloadTaskItem {
                url: resolved.download_url.clone(),
                dest: dest_file.clone(),
                sha1: None,
                sha512: resolved.sha512.clone(),
                expected_size: None,
                fast_exist_check: false,
            },
        )
        .await?;

        let (sha512_calc, murmur2_calc) = compute_file_fingerprints(&dest_file)
            .map(|(s, m)| (Some(s), Some(m)))
            .unwrap_or((resolved.sha512.clone(), None));
        let jar_meta = inspect_jar_or_pack(&dest_file);
        let modified_at = format_file_modified(&dest_file);

        let record = InstalledContent {
            id: uuid::Uuid::new_v4().to_string(),
            profile_id: profile.id.clone(),
            content_type: ct.clone(),
            name: resolved.project_title.clone(),
            file_name: resolved.file_name.clone(),
            version_name: resolved.version_name.clone(),
            source: winning_source.clone(),
            source_project_id: Some(winning_pid),
            source_version_id: Some(resolved.version_id.clone()),
            download_url: Some(resolved.download_url.clone()),
            sha512: sha512_calc,
            murmur2: murmur2_calc,
            icon_url: resolved.icon_url.clone().or(jar_meta.icon_data_url),
            author: resolved.author.clone().or(jar_meta.author),
            modified_at,
            enabled: true,
            has_update: false,
            latest_version_id: None,
            latest_version_name: None,
            latest_source: None,
        };

        db.upsert_installed_content(&record)?;
        installed_out.push(record);

        if auto_deps && ct == ContentType::Mod {
            for dep_id in resolved.required_dependencies {
                let mut dep_fallbacks = Vec::new();
                if winning_source == "modrinth" && !curseforge_api_key.trim().is_empty() {
                    if let Ok(cf_hits) = search_curseforge(
                        client,
                        curseforge_api_key,
                        &dep_id,
                        &ContentType::Mod,
                        Some(&profile.game_version),
                        Some(&profile.loader),
                        2,
                    )
                    .await
                    {
                        if let Some(first) = cf_hits.first() {
                            if let Some(sm) = first.sources.first() {
                                dep_fallbacks.push(("curseforge".to_string(), sm.project_id.clone()));
                            }
                        }
                    }
                } else if winning_source == "curseforge" {
                    if let Ok(mr_hits) = search_modrinth(
                        client,
                        &dep_id,
                        &ContentType::Mod,
                        Some(&profile.game_version),
                        Some(&profile.loader),
                        2,
                    )
                    .await
                    {
                        if let Some(first) = mr_hits.first() {
                            if let Some(sm) = first.sources.first() {
                                dep_fallbacks.push(("modrinth".to_string(), sm.project_id.clone()));
                            }
                        }
                    }
                }
                queue.push_back((winning_source.clone(), dep_id, dep_fallbacks, ContentType::Mod));
            }
        }
    }

    progress.emit(
        "content-install",
        "Content Installed",
        "All files verified",
        100,
        100,
        true,
        None,
    );
    Ok(installed_out)
}

#[allow(clippy::too_many_arguments)]
pub async fn install_specific_content_version(
    progress: &ProgressHub,
    client: &reqwest::Client,
    db: &Database,
    paths: &LauncherPaths,
    profile: &GameProfile,
    content_type: ContentType,
    source: &str,
    project_id: &str,
    version_id: &str,
    version_name: &str,
    title: &str,
    file_name: &str,
    download_url: &str,
    sha512: Option<String>,
    icon_url: Option<String>,
) -> anyhow::Result<InstalledContent> {
    let profile_dir = paths.ensure_profile_dirs(&profile.slug)?;
    let dest_folder = profile_dir.join(content_type.target_subfolder());
    fs::create_dir_all(&dest_folder)?;
    let dest_file = dest_folder.join(file_name);

    progress.emit(
        "content-specific",
        &format!("Installing {title}"),
        file_name,
        30,
        100,
        false,
        None,
    );

    download_single_file(
        client,
        &DownloadTaskItem {
            url: download_url.to_string(),
            dest: dest_file.clone(),
            sha1: None,
            sha512: sha512.clone(),
            expected_size: None,
            fast_exist_check: false,
        },
    )
    .await?;

    let (sha512_calc, murmur2_calc) = compute_file_fingerprints(&dest_file)
        .map(|(s, m)| (Some(s), Some(m)))
        .unwrap_or((sha512, None));
    let jar_meta = inspect_jar_or_pack(&dest_file);

    let record = InstalledContent {
        id: uuid::Uuid::new_v4().to_string(),
        profile_id: profile.id.clone(),
        content_type,
        name: title.to_string(),
        file_name: file_name.to_string(),
        version_name: version_name.to_string(),
        source: source.to_lowercase(),
        source_project_id: Some(project_id.to_string()),
        source_version_id: Some(version_id.to_string()),
        download_url: Some(download_url.to_string()),
        sha512: sha512_calc,
        murmur2: murmur2_calc,
        icon_url: icon_url.or(jar_meta.icon_data_url),
        author: jar_meta.author,
        modified_at: format_file_modified(&dest_file),
        enabled: true,
        has_update: false,
        latest_version_id: None,
        latest_version_name: None,
        latest_source: None,
    };
    db.upsert_installed_content(&record)?;

    progress.emit("content-specific", "Installed", file_name, 100, 100, true, None);
    Ok(record)
}

pub fn toggle_content_enabled(
    db: &Database,
    paths: &LauncherPaths,
    profile: &GameProfile,
    item_id: &str,
    enable: bool,
) -> anyhow::Result<()> {
    let items = db.list_installed_content(&profile.id)?;
    let item = items
        .into_iter()
        .find(|i| i.id == item_id)
        .ok_or_else(|| anyhow::anyhow!("Installed item not found"))?;
    let folder = paths
        .profile_dir(&profile.slug)
        .join(item.content_type.target_subfolder());
    let current_path = folder.join(&item.file_name);

    let new_file_name = if enable {
        item.file_name
            .strip_suffix(".disabled")
            .unwrap_or(&item.file_name)
            .to_string()
    } else if item.file_name.ends_with(".disabled") {
        item.file_name.clone()
    } else {
        format!("{}.disabled", item.file_name)
    };

    let target_path = folder.join(&new_file_name);
    if current_path.exists() && current_path != target_path {
        fs::rename(&current_path, &target_path)?;
    }
    db.update_installed_enabled(&profile.id, &item.id, &new_file_name, enable)?;
    Ok(())
}

pub fn remove_installed_content(
    db: &Database,
    paths: &LauncherPaths,
    profile: &GameProfile,
    item_id: &str,
) -> anyhow::Result<()> {
    let items = db.list_installed_content(&profile.id)?;
    if let Some(item) = items.into_iter().find(|i| i.id == item_id) {
        let path = paths
            .profile_dir(&profile.slug)
            .join(item.content_type.target_subfolder())
            .join(&item.file_name);
        if path.exists() {
            let _ = fs::remove_file(path);
        }
        db.delete_installed_content(&profile.id, &item.id)?;
    }
    Ok(())
}

/// Scans `mods/`, `resourcepacks/`, and `shaderpacks/` on disk and reconciles with SQLite + extracts embedded `.jar` icons!
pub fn sync_profile_disk_content(
    db: &Database,
    profile_id: &str,
    profile_dir: &Path,
) -> anyhow::Result<Vec<InstalledContent>> {
    let existing = db.list_installed_content(profile_id)?;
    let mut existing_by_clean: HashMap<String, InstalledContent> = HashMap::new();
    for item in existing {
        let clean = item
            .file_name
            .strip_suffix(".disabled")
            .unwrap_or(&item.file_name)
            .to_lowercase();
        existing_by_clean.insert(clean, item);
    }

    let folders = [
        ("mods", ContentType::Mod),
        ("resourcepacks", ContentType::ResourcePack),
        ("shaderpacks", ContentType::Shader),
    ];

    for (sub, ct) in folders {
        let dir = profile_dir.join(sub);
        if !dir.exists() {
            continue;
        }
        let Ok(rd) = fs::read_dir(&dir) else {
            continue;
        };
        for entry in rd.flatten() {
            let path = entry.path();
            if !path.is_file() {
                continue;
            }
            let fname = entry.file_name().to_string_lossy().to_string();
            let enabled = !fname.ends_with(".disabled");
            let clean_name = fname.strip_suffix(".disabled").unwrap_or(&fname);
            let low = clean_name.to_lowercase();
            if !low.ends_with(".jar") && !low.ends_with(".zip") {
                continue;
            }

            if let Some(mut known) = existing_by_clean.remove(&low) {
                let mut changed = false;
                if known.icon_url.is_none() || known.modified_at.is_none() {
                    let meta = inspect_jar_or_pack(&path);
                    if known.icon_url.is_none() && meta.icon_data_url.is_some() {
                        known.icon_url = meta.icon_data_url;
                        changed = true;
                    }
                    if known.modified_at.is_none() {
                        known.modified_at = format_file_modified(&path);
                        changed = true;
                    }
                }
                if known.file_name != fname || known.enabled != enabled {
                    known.file_name = fname;
                    known.enabled = enabled;
                    changed = true;
                }
                if changed {
                    let _ = db.upsert_installed_content(&known);
                }
                continue;
            }

            let meta = inspect_jar_or_pack(&path);
            let fallback_stem = clean_name
                .trim_end_matches(".jar")
                .trim_end_matches(".zip")
                .to_string();

            let rec = InstalledContent {
                id: uuid::Uuid::new_v4().to_string(),
                profile_id: profile_id.to_string(),
                content_type: ct.clone(),
                name: meta.name.unwrap_or(fallback_stem),
                file_name: fname,
                version_name: meta.version.unwrap_or_else(|| "Local".into()),
                source: "local".into(),
                source_project_id: None,
                source_version_id: None,
                download_url: None,
                sha512: None,
                murmur2: None,
                icon_url: meta.icon_data_url,
                author: meta.author,
                modified_at: format_file_modified(&path),
                enabled,
                has_update: false,
                latest_version_id: None,
                latest_version_name: None,
                latest_source: None,
            };
            let _ = db.upsert_installed_content(&rec);
        }
    }

    db.list_installed_content(profile_id)
}

pub async fn import_local_file_to_profile(
    client: &reqwest::Client,
    db: &Database,
    paths: &LauncherPaths,
    profile: &GameProfile,
    src_path: &Path,
    explicit_type: Option<ContentType>,
    cf_key: &str,
) -> anyhow::Result<InstalledContent> {
    let profile_dir = paths.ensure_profile_dirs(&profile.slug)?;
    let fname = src_path
        .file_name()
        .and_then(|s| s.to_str())
        .ok_or_else(|| anyhow::anyhow!("Invalid file name"))?
        .to_string();
    let ct = explicit_type.unwrap_or_else(|| {
        if fname.to_lowercase().ends_with(".jar") {
            ContentType::Mod
        } else {
            ContentType::ResourcePack
        }
    });

    let dest_dir = profile_dir.join(ct.target_subfolder());
    fs::create_dir_all(&dest_dir)?;
    let dest_file = dest_dir.join(&fname);
    if src_path != dest_file {
        fs::copy(src_path, &dest_file)?;
    }

    let (sha512, murmur2) = compute_file_fingerprints(&dest_file)?;
    let jar_meta = inspect_jar_or_pack(&dest_file);

    let mut source = "local".to_string();
    let mut pid = None;
    let mut vid = None;
    let mut vname = jar_meta.version.unwrap_or_else(|| "Local".into());
    let mut disp_name = jar_meta.name.unwrap_or_else(|| fname.clone());
    let mut icon_url = jar_meta.icon_data_url;

    if let Some((mpid, mvid, mvname, mtitle, micon)) = identify_by_sha512(client, &sha512).await {
        source = "modrinth".into();
        pid = Some(mpid);
        vid = Some(mvid);
        vname = mvname;
        if !mtitle.is_empty() {
            disp_name = mtitle;
        }
        if micon.is_some() {
            icon_url = micon;
        }
    } else if !cf_key.trim().is_empty() {
        if let Some((cpid, cvid, cvname)) = identify_by_murmur2(client, cf_key, murmur2).await {
            source = "curseforge".into();
            pid = Some(cpid);
            vid = Some(cvid);
            vname = cvname;
        }
    }

    let rec = InstalledContent {
        id: uuid::Uuid::new_v4().to_string(),
        profile_id: profile.id.clone(),
        content_type: ct,
        name: disp_name,
        file_name: fname,
        version_name: vname,
        source,
        source_project_id: pid,
        source_version_id: vid,
        download_url: None,
        sha512: Some(sha512),
        murmur2: Some(murmur2),
        icon_url,
        author: jar_meta.author,
        modified_at: format_file_modified(&dest_file),
        enabled: true,
        has_update: false,
        latest_version_id: None,
        latest_version_name: None,
        latest_source: None,
    };
    db.upsert_installed_content(&rec)?;
    Ok(rec)
}

fn extract_embedded_modpack_icon(archive_path: &Path) -> Option<String> {
    let file = fs::File::open(archive_path).ok()?;
    let mut zip = zip::ZipArchive::new(file).ok()?;
    for candidate in ["icon.png", "logo.png", "pack.png", "overrides/icon.png"] {
        if let Ok(mut entry) = zip.by_name(candidate) {
            let mut buf = Vec::new();
            if entry.read_to_end(&mut buf).is_ok() {
                if let Some(uri) = image_bytes_to_data_url(&buf) {
                    return Some(uri);
                }
            }
        }
    }
    None
}

/// Native zero-GC `.mrpack` & CurseForge `manifest.json` `.zip` Modpack Importer!
pub async fn import_modpack_archive(
    progress: &ProgressHub,
    client: &reqwest::Client,
    db: &Database,
    paths: &LauncherPaths,
    archive_path: &Path,
    override_name: Option<&str>,
    override_icon: Option<String>,
    curseforge_api_key: &str,
) -> anyhow::Result<GameProfile> {
    let settings = db.get_settings()?;
    let concurrency = settings.max_concurrent_downloads.clamp(16, 64);

    let mut resolved_icon = override_icon.or_else(|| extract_embedded_modpack_icon(archive_path));
    if resolved_icon.is_none() {
        if let Ok((sha512, _)) = compute_file_fingerprints(archive_path) {
            if let Some((_, _, _, _, mr_icon)) = identify_by_sha512(client, &sha512).await {
                resolved_icon = mr_icon;
            }
        }
    }
    let final_icon = resolved_icon.or_else(|| Some("builtin:modpack".into()));

    let (is_modrinth, index_str) = {
        let file = fs::File::open(archive_path)?;
        let mut zip = zip::ZipArchive::new(file)?;
        let has_mr = zip.file_names().any(|n| n == "modrinth.index.json");
        let has_cf = zip.file_names().any(|n| n == "manifest.json");
        if has_mr {
            let mut mr = zip.by_name("modrinth.index.json")?;
            let mut s = String::new();
            mr.read_to_string(&mut s)?;
            (true, s)
        } else if has_cf {
            let mut cf = zip.by_name("manifest.json")?;
            let mut s = String::new();
            cf.read_to_string(&mut s)?;
            (false, s)
        } else {
            anyhow::bail!("Unsupported modpack archive (missing modrinth.index.json or manifest.json)");
        }
    };

    let meta: Value = serde_json::from_str(&index_str)?;
    if is_modrinth {
        let pack_name = override_name
            .map(|s| s.to_string())
            .or_else(|| meta.get("name").and_then(|v| v.as_str()).map(|s| s.to_string()))
            .unwrap_or_else(|| "Imported Modpack".into());
        let deps = meta.get("dependencies");
        let mc_version = deps
            .and_then(|d| d.get("minecraft"))
            .and_then(|v| v.as_str())
            .unwrap_or("1.21.4")
            .to_string();

        let (loader, loader_ver) = if let Some(v) = deps
            .and_then(|d| d.get("fabric-loader"))
            .and_then(|v| v.as_str())
        {
            (ModLoaderType::Fabric, Some(v.to_string()))
        } else if let Some(v) = deps
            .and_then(|d| d.get("quilt-loader"))
            .and_then(|v| v.as_str())
        {
            (ModLoaderType::Quilt, Some(v.to_string()))
        } else if let Some(v) = deps.and_then(|d| d.get("neoforge")).and_then(|v| v.as_str()) {
            (ModLoaderType::Neoforge, Some(v.to_string()))
        } else if let Some(v) = deps.and_then(|d| d.get("forge")).and_then(|v| v.as_str()) {
            (ModLoaderType::Forge, Some(v.to_string()))
        } else {
            (ModLoaderType::Vanilla, None)
        };

        let profile = db.create_profile(
            &pack_name,
            &mc_version,
            loader,
            loader_ver,
            final_icon,
            settings.default_memory_mb,
            Some(settings.default_renderer.clone()),
            Some(settings.default_resolution_scale),
            None,
        )?;
        let profile_dir = paths.ensure_profile_dirs(&profile.slug)?;

        let mut tasks = Vec::new();
        if let Some(files) = meta.get("files").and_then(|v| v.as_array()) {
            for f in files {
                if f.pointer("/env/client").and_then(|v| v.as_str()) == Some("unsupported") {
                    continue;
                }
                let Some(rel_path) = f.get("path").and_then(|v| v.as_str()) else {
                    continue;
                };
                if rel_path.contains("..") {
                    continue;
                }
                let Some(url) = f
                    .get("downloads")
                    .and_then(|v| v.as_array())
                    .and_then(|a| a.first())
                    .and_then(|v| v.as_str())
                else {
                    continue;
                };
                let sha1 = f
                    .pointer("/hashes/sha1")
                    .and_then(|v| v.as_str())
                    .map(|s| s.to_string());
                let sha512 = f
                    .pointer("/hashes/sha512")
                    .and_then(|v| v.as_str())
                    .map(|s| s.to_string());
                let expected_size = f.get("fileSize").and_then(|v| v.as_u64());
                tasks.push(DownloadTaskItem {
                    url: url.to_string(),
                    dest: profile_dir.join(rel_path),
                    sha1,
                    sha512,
                    expected_size,
                    fast_exist_check: true,
                });
            }
        }

        download_batch(
            progress,
            client,
            "mrpack-files",
            &format!("Installing {pack_name}"),
            "Downloading modpack files...",
            tasks,
            concurrency,
        )
        .await?;

        extract_overrides_from_zip(archive_path, &profile_dir, &["overrides/", "client-overrides/"])?;
        let _ = sync_profile_disk_content(db, &profile.id, &profile_dir);
        db.get_profile(&profile.id)
    } else {
        let pack_name = override_name
            .map(|s| s.to_string())
            .or_else(|| meta.get("name").and_then(|v| v.as_str()).map(|s| s.to_string()))
            .unwrap_or_else(|| "CurseForge Modpack".into());
        let mc_version = meta
            .pointer("/minecraft/version")
            .and_then(|v| v.as_str())
            .unwrap_or("1.20.1")
            .to_string();

        let mut loader = ModLoaderType::Vanilla;
        let mut loader_ver = None;
        if let Some(loaders) = meta
            .pointer("/minecraft/modLoaders")
            .and_then(|v| v.as_array())
        {
            if let Some(primary) = loaders.first().and_then(|l| l.get("id")).and_then(|v| v.as_str())
            {
                if let Some(v) = primary.strip_prefix("fabric-") {
                    loader = ModLoaderType::Fabric;
                    loader_ver = Some(v.to_string());
                } else if let Some(v) = primary.strip_prefix("quilt-") {
                    loader = ModLoaderType::Quilt;
                    loader_ver = Some(v.to_string());
                } else if let Some(v) = primary.strip_prefix("neoforge-") {
                    loader = ModLoaderType::Neoforge;
                    loader_ver = Some(v.to_string());
                } else if let Some(v) = primary.strip_prefix("forge-") {
                    loader = ModLoaderType::Forge;
                    loader_ver = Some(v.to_string());
                }
            }
        }

        let profile = db.create_profile(
            &pack_name,
            &mc_version,
            loader,
            loader_ver,
            final_icon,
            settings.default_memory_mb,
            Some(settings.default_renderer),
            Some(settings.default_resolution_scale),
            None,
        )?;
        let profile_dir = paths.ensure_profile_dirs(&profile.slug)?;

        if let Some(files) = meta.get("files").and_then(|v| v.as_array()) {
            if !files.is_empty() && curseforge_api_key.trim().is_empty() {
                anyhow::bail!("CurseForge API Key is required in Options to download CurseForge .zip modpack files.");
            }
            let mut tasks = Vec::new();
            for entry in files {
                let Some(pid) = entry.get("projectID").and_then(|v| v.as_u64()) else {
                    continue;
                };
                let Some(fid) = entry.get("fileID").and_then(|v| v.as_u64()) else {
                    continue;
                };
                if let Ok(resolved_cf) =
                    resolve_curseforge_specific_file(client, curseforge_api_key, pid, fid).await
                {
                    let sub = if resolved_cf.file_name.ends_with(".zip") {
                        "resourcepacks"
                    } else {
                        "mods"
                    };
                    tasks.push(DownloadTaskItem::new(
                        resolved_cf.download_url,
                        profile_dir.join(sub).join(&resolved_cf.file_name),
                    ));
                }
            }
            download_batch(
                progress,
                client,
                "cfpack-files",
                &format!("Installing {pack_name}"),
                "Downloading CurseForge modpack files...",
                tasks,
                concurrency,
            )
            .await?;
        }

        let ov = meta
            .get("overrides")
            .and_then(|v| v.as_str())
            .unwrap_or("overrides");
        extract_overrides_from_zip(archive_path, &profile_dir, &[&format!("{ov}/")])?;
        let _ = sync_profile_disk_content(db, &profile.id, &profile_dir);
        db.get_profile(&profile.id)
    }
}

fn extract_overrides_from_zip(
    archive_path: &Path,
    dest_root: &Path,
    prefixes: &[&str],
) -> anyhow::Result<()> {
    let file = fs::File::open(archive_path)?;
    let mut zip = zip::ZipArchive::new(file)?;
    for idx in 0..zip.len() {
        let mut entry = zip.by_index(idx)?;
        let raw_name = entry.name().replace('\\', "/");
        let stripped = prefixes.iter().find_map(|p| raw_name.strip_prefix(p));
        let Some(rel) = stripped else {
            continue;
        };
        if rel.is_empty() || rel.contains("..") {
            continue;
        }
        let target = dest_root.join(rel);
        if entry.is_dir() {
            fs::create_dir_all(&target)?;
        } else {
            if let Some(parent) = target.parent() {
                fs::create_dir_all(parent)?;
            }
            let mut out = fs::File::create(&target)?;
            std::io::copy(&mut entry, &mut out)?;
        }
    }
    Ok(())
}

pub async fn check_profile_updates(
    client: &reqwest::Client,
    db: &Database,
    profile: &GameProfile,
    cf_key: &str,
) -> anyhow::Result<Vec<InstalledContent>> {
    let mut items = db.list_installed_content(&profile.id)?;
    for item in &mut items {
        let Some(ref pid) = item.source_project_id else {
            continue;
        };
        let latest = match item.source.as_str() {
            "modrinth" => {
                resolve_modrinth_download(
                    client,
                    pid,
                    &item.content_type,
                    &profile.game_version,
                    &profile.loader,
                )
                .await
                .ok()
                .map(|r| ("modrinth".to_string(), r))
            }
            "curseforge" if !cf_key.trim().is_empty() => {
                resolve_curseforge_download(
                    client,
                    cf_key,
                    pid,
                    &item.content_type,
                    &profile.game_version,
                    &profile.loader,
                )
                .await
                .ok()
                .map(|r| ("curseforge".to_string(), r))
            }
            _ => None,
        };
        if let Some((src, res)) = latest {
            let differs = item.source_version_id.as_deref() != Some(res.version_id.as_str())
                && item.file_name.trim_end_matches(".disabled") != res.file_name;
            if differs {
                item.has_update = true;
                item.latest_version_id = Some(res.version_id);
                item.latest_version_name = Some(res.version_name);
                item.latest_source = Some(src);
            }
        }
    }
    Ok(items)
}

pub fn list_screenshots(paths: &LauncherPaths, slug: &str) -> Vec<ScreenshotEntry> {
    let dir = paths.profile_dir(slug).join("screenshots");
    let Ok(rd) = fs::read_dir(&dir) else {
        return vec![];
    };
    let mut out = Vec::new();
    for entry in rd.flatten() {
        let path = entry.path();
        if !path.is_file() {
            continue;
        }
        let fname = entry.file_name().to_string_lossy().to_string();
        let low = fname.to_lowercase();
        if !low.ends_with(".png") && !low.ends_with(".jpg") && !low.ends_with(".jpeg") {
            continue;
        }
        if let Some(data_url) = image_file_to_data_url(&path) {
            let size_kb = fs::metadata(&path).map(|m| m.len() / 1024).unwrap_or(0);
            out.push(ScreenshotEntry {
                file_name: fname,
                file_path: path.to_string_lossy().to_string(),
                data_url,
                modified_at: format_file_modified(&path).unwrap_or_default(),
                size_kb,
            });
        }
    }
    out.reverse();
    out
}

pub fn list_world_saves(paths: &LauncherPaths, slug: &str) -> Vec<WorldSaveEntry> {
    let saves_dir = paths.profile_dir(slug).join("saves");
    let Ok(rd) = fs::read_dir(&saves_dir) else {
        return vec![];
    };
    let mut out = Vec::new();
    for entry in rd.flatten() {
        let path = entry.path();
        if !path.is_dir() || !path.join("level.dat").exists() {
            continue;
        }
        let folder_name = entry.file_name().to_string_lossy().to_string();
        let display_name =
            read_level_dat_name(&path.join("level.dat")).unwrap_or_else(|| folder_name.clone());
        let icon_data_url = image_file_to_data_url(&path.join("icon.png"));
        let modified_at = format_file_modified(&path.join("level.dat")).unwrap_or_default();
        out.push(WorldSaveEntry {
            folder_name,
            display_name,
            icon_data_url,
            modified_at,
        });
    }
    out
}

fn read_level_dat_name(level_dat: &Path) -> Option<String> {
    let file = fs::File::open(level_dat).ok()?;
    let mut gz = GzDecoder::new(file);
    let mut bytes = Vec::new();
    gz.read_to_end(&mut bytes).ok()?;
    let needle = b"\x08\x00\x09LevelName";
    let pos = bytes.windows(needle.len()).position(|w| w == needle)?;
    let str_pos = pos + needle.len();
    if str_pos + 2 > bytes.len() {
        return None;
    }
    let len = u16::from_be_bytes([bytes[str_pos], bytes[str_pos + 1]]) as usize;
    if str_pos + 2 + len > bytes.len() {
        return None;
    }
    String::from_utf8(bytes[str_pos + 2..str_pos + 2 + len].to_vec()).ok()
}

pub fn list_saved_servers(paths: &LauncherPaths, slug: &str) -> Vec<SavedServerEntry> {
    let dat = paths.profile_dir(slug).join("servers.dat");
    let Ok(raw) = fs::read(&dat) else {
        return vec![];
    };
    let bytes = if raw.starts_with(&[0x1f, 0x8b]) {
        let mut gz = GzDecoder::new(&raw[..]);
        let mut out = Vec::new();
        let _ = gz.read_to_end(&mut out);
        out
    } else {
        raw
    };

    let mut servers = Vec::new();
    let mut idx = 0;
    let mut pending_name: Option<String> = None;
    let mut pending_ip: Option<String> = None;

    while idx + 4 < bytes.len() {
        if bytes[idx] == 8 {
            let klen = u16::from_be_bytes([bytes[idx + 1], bytes[idx + 2]]) as usize;
            if klen <= 16 && idx + 3 + klen + 2 <= bytes.len() {
                if let Ok(key) = std::str::from_utf8(&bytes[idx + 3..idx + 3 + klen]) {
                    if key == "name" || key == "ip" {
                        let vpos = idx + 3 + klen;
                        let vlen = u16::from_be_bytes([bytes[vpos], bytes[vpos + 1]]) as usize;
                        if vpos + 2 + vlen <= bytes.len() {
                            if let Ok(val) = std::str::from_utf8(&bytes[vpos + 2..vpos + 2 + vlen])
                            {
                                if key == "name" {
                                    pending_name = Some(val.to_string());
                                } else {
                                    pending_ip = Some(val.to_string());
                                }
                                if let (Some(n), Some(ip)) =
                                    (pending_name.take(), pending_ip.take())
                                {
                                    servers.push(SavedServerEntry {
                                        name: n,
                                        address: ip,
                                    });
                                }
                                idx = vpos + 2 + vlen;
                                continue;
                            }
                        }
                    }
                }
            }
        } else if bytes[idx] == 0 {
            if let Some(ip) = pending_ip.take() {
                servers.push(SavedServerEntry {
                    name: pending_name.take().unwrap_or_else(|| ip.clone()),
                    address: ip,
                });
            }
        }
        idx += 1;
    }
    servers
}

pub fn write_saved_servers(
    paths: &LauncherPaths,
    slug: &str,
    servers: &[SavedServerEntry],
) -> anyhow::Result<()> {
    let dat = paths.ensure_profile_dirs(slug)?.join("servers.dat");
    let mut nbt = Vec::new();
    nbt.push(10); // TAG_Compound root ""
    nbt.extend_from_slice(&0u16.to_be_bytes());
    nbt.push(9); // TAG_List "servers"
    nbt.extend_from_slice(&7u16.to_be_bytes());
    nbt.extend_from_slice(b"servers");
    nbt.push(10); // element type = TAG_Compound
    nbt.extend_from_slice(&(servers.len() as i32).to_be_bytes());

    for srv in servers {
        for (k, v) in [("name", srv.name.as_str()), ("ip", srv.address.as_str())] {
            nbt.push(8);
            nbt.extend_from_slice(&(k.len() as u16).to_be_bytes());
            nbt.extend_from_slice(k.as_bytes());
            nbt.extend_from_slice(&(v.len() as u16).to_be_bytes());
            nbt.extend_from_slice(v.as_bytes());
        }
        nbt.push(0);
    }
    nbt.push(0);

    let file = fs::File::create(&dat)?;
    let mut gz = GzEncoder::new(file, Compression::default());
    gz.write_all(&nbt)?;
    gz.finish()?;
    Ok(())
}

pub fn duplicate_installation(
    db: &Database,
    paths: &LauncherPaths,
    profile_id: &str,
) -> anyhow::Result<GameProfile> {
    let src = db.get_profile(profile_id)?;
    let cloned = db.create_profile(
        &format!("{} (Copy)", src.name),
        &src.game_version,
        src.loader.clone(),
        src.loader_version.clone(),
        src.icon.clone(),
        src.memory_mb,
        Some(src.renderer_backend.clone()),
        Some(src.resolution_scale),
        None,
    )?;
    let src_dir = paths.profile_dir(&src.slug);
    let dst_dir = paths.ensure_profile_dirs(&cloned.slug)?;
    if src_dir.exists() {
        copy_dir_recursive(&src_dir, &dst_dir)?;
    }
    for mut item in db.list_installed_content(&src.id)? {
        item.id = uuid::Uuid::new_v4().to_string();
        item.profile_id = cloned.id.clone();
        let _ = db.upsert_installed_content(&item);
    }
    db.get_profile(&cloned.id)
}

fn copy_dir_recursive(src: &Path, dst: &Path) -> anyhow::Result<()> {
    fs::create_dir_all(dst)?;
    for entry in fs::read_dir(src)?.flatten() {
        let p = entry.path();
        let target = dst.join(entry.file_name());
        if p.is_dir() {
            copy_dir_recursive(&p, &target)?;
        } else {
            let _ = fs::copy(&p, &target);
        }
    }
    Ok(())
}
