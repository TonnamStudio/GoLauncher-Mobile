use crate::content::{
    install_content_with_dependencies, install_specific_content_version, list_saved_servers,
    sync_profile_disk_content, write_saved_servers,
};
use crate::db::Database;
use crate::models::{GameProfile, GoSyncItemEntry, GoSyncManifest};
use crate::paths::LauncherPaths;
use crate::progress::ProgressHub;
use std::fs;
use std::path::PathBuf;
use tokio::io::{AsyncReadExt, AsyncWriteExt};
use tokio::net::TcpListener;

pub const GOSYNC_SCHEMA_VERSION: u32 = 1;

/// Exports any Installation into a compact ~15 KB `GoSyncManifest` ready for PC <-> Mobile or PC <-> PC sync!
pub fn build_gosync_manifest(
    db: &Database,
    paths: &LauncherPaths,
    profile_id: &str,
) -> anyhow::Result<GoSyncManifest> {
    let profile = db.get_profile(profile_id)?;
    let settings = db.get_settings()?;
    let installed = db.list_installed_content(&profile.id)?;
    let servers = list_saved_servers(paths, &profile.slug);

    let items = installed
        .into_iter()
        .map(|i| GoSyncItemEntry {
            content_type: i.content_type,
            name: i.name,
            file_name: i.file_name,
            version_name: i.version_name,
            source: i.source,
            source_project_id: i.source_project_id,
            source_version_id: i.source_version_id,
            download_url: i.download_url,
            sha512: i.sha512,
            murmur2: i.murmur2,
            icon_url: i.icon_url,
            author: i.author,
            enabled: i.enabled,
        })
        .collect();

    Ok(GoSyncManifest {
        schema_version: GOSYNC_SCHEMA_VERSION,
        sync_uuid: profile.sync_uuid,
        revision: profile.sync_revision,
        exported_at: chrono::Utc::now().to_rfc3339(),
        origin_platform: "android-arm64".to_string(),
        origin_device: settings.gosync_device_name,
        profile_name: profile.name,
        game_version: profile.game_version,
        loader: profile.loader,
        loader_version: profile.loader_version,
        icon: profile.icon,
        items,
        servers,
    })
}

pub fn save_gosync_manifest_file(
    db: &Database,
    paths: &LauncherPaths,
    profile_id: &str,
) -> anyhow::Result<PathBuf> {
    let manifest = build_gosync_manifest(db, paths, profile_id)?;
    let safe: String = manifest
        .profile_name
        .chars()
        .map(|c| if c.is_ascii_alphanumeric() || c == '-' { c } else { '_' })
        .collect();
    let out_path = paths
        .gosync_dir
        .join(format!("{}_rev{}.gosync.json", safe, manifest.revision));
    let json = serde_json::to_string_pretty(&manifest)?;
    fs::write(&out_path, json)?;
    Ok(out_path)
}

/// Imports or updates an Installation from a `GoSyncManifest` (whether created on GoLauncher PC or GoLauncher Mobile!),
/// keeping mobile-safe RAM, Renderer, and Resolution Scale untouched while syncing all Mods, Resource Packs, Shaders & Servers!
pub async fn apply_gosync_manifest(
    progress: &ProgressHub,
    client: &reqwest::Client,
    db: &Database,
    paths: &LauncherPaths,
    manifest: GoSyncManifest,
    curseforge_api_key: &str,
) -> anyhow::Result<GameProfile> {
    let settings = db.get_settings()?;

    // Check if an installation with the same `sync_uuid` already exists on this device!
    let profile = match db.get_profile(&manifest.sync_uuid) {
        Ok(existing) => db.update_profile_full(
            &existing.id,
            &manifest.profile_name,
            &manifest.game_version,
            manifest.loader.clone(),
            manifest.loader_version.clone(),
            manifest.icon.clone(),
            existing.memory_mb,
            &existing.renderer_backend,
            existing.resolution_scale,
            &existing.gc_mode,
            existing.jvm_args.clone(),
        )?,
        Err(_) => db.create_profile(
            &manifest.profile_name,
            &manifest.game_version,
            manifest.loader.clone(),
            manifest.loader_version.clone(),
            manifest.icon.clone(),
            settings.default_memory_mb,
            Some(settings.default_renderer.clone()),
            Some(settings.default_resolution_scale),
            Some(manifest.sync_uuid.clone()),
        )?,
    };

    let profile_dir = paths.ensure_profile_dirs(&profile.slug)?;
    if !manifest.servers.is_empty() {
        let _ = write_saved_servers(paths, &profile.slug, &manifest.servers);
    }

    let total = manifest.items.len();
    for (idx, item) in manifest.items.into_iter().enumerate() {
        progress.emit(
            "gosync-apply",
            &format!("GoSync: {}", profile.name),
            &format!("Syncing {} ({}/{total})...", item.name, idx + 1),
            idx,
            total.max(1),
            false,
            None,
        );

        let clean_fname = item
            .file_name
            .strip_suffix(".disabled")
            .unwrap_or(&item.file_name)
            .to_string();

        if let (Some(url), Some(pid), Some(vid)) = (
            item.download_url.as_deref(),
            item.source_project_id.as_deref(),
            item.source_version_id.as_deref(),
        ) {
            let _ = install_specific_content_version(
                progress,
                client,
                db,
                paths,
                &profile,
                item.content_type,
                &item.source,
                pid,
                vid,
                &item.version_name,
                &item.name,
                &clean_fname,
                url,
                item.sha512,
                item.icon_url,
            )
            .await;
        } else if let Some(pid) = item.source_project_id.as_deref() {
            let _ = install_content_with_dependencies(
                progress,
                client,
                db,
                paths,
                &profile,
                &item.source,
                pid,
                &[],
                item.content_type,
                curseforge_api_key,
                false,
            )
            .await;
        }
    }

    let _ = sync_profile_disk_content(db, &profile.id, &profile_dir);
    progress.emit(
        "gosync-apply",
        "GoSync Complete",
        "Installation synchronized across devices!",
        100,
        100,
        true,
        None,
    );
    db.get_profile(&profile.id)
}

/// Pulls a `GoSyncManifest` directly over local Wi-Fi from a peer PC or Mobile running GoSync (`http://<host>:<port>/gosync`)!
pub async fn pull_gosync_from_lan_peer(
    progress: &ProgressHub,
    client: &reqwest::Client,
    db: &Database,
    paths: &LauncherPaths,
    peer_host_or_url: &str,
    curseforge_api_key: &str,
) -> anyhow::Result<GameProfile> {
    let trimmed = peer_host_or_url.trim();
    let url = if trimmed.starts_with("http://") || trimmed.starts_with("https://") {
        trimmed.to_string()
    } else if trimmed.contains(':') {
        format!("http://{trimmed}/gosync")
    } else {
        format!("http://{trimmed}:25588/gosync")
    };

    let manifest: GoSyncManifest = client
        .get(&url)
        .send()
        .await?
        .error_for_status()?
        .json()
        .await?;

    apply_gosync_manifest(progress, client, db, paths, manifest, curseforge_api_key).await
}

/// Hosts an Installation's `GoSyncManifest` over local Wi-Fi (`0.0.0.0:port/gosync`) for 120 seconds so PC or another phone can pull it!
pub async fn host_gosync_lan_one_shot(
    manifest_json: String,
    port: u16,
) -> anyhow::Result<()> {
    let listener = TcpListener::bind(("0.0.0.0", port)).await?;
    let deadline = tokio::time::Instant::now() + std::time::Duration::from_secs(120);

    while tokio::time::Instant::now() < deadline {
        let accept_res = tokio::time::timeout(
            std::time::Duration::from_secs(120),
            listener.accept(),
        )
        .await;
        let Ok(Ok((mut socket, _addr))) = accept_res else {
            break;
        };
        let mut req_buf = [0u8; 1024];
        let _ = socket.read(&mut req_buf).await;
        let body = manifest_json.as_bytes();
        let header = format!(
            "HTTP/1.1 200 OK\r\nContent-Type: application/json; charset=utf-8\r\nContent-Length: {}\r\nAccess-Control-Allow-Origin: *\r\nConnection: close\r\n\r\n",
            body.len()
        );
        let _ = socket.write_all(header.as_bytes()).await;
        let _ = socket.write_all(body).await;
        let _ = socket.flush().await;
    }
    Ok(())
}
