pub mod api;
pub mod auth;
pub mod cloud_sync;
pub mod content;
pub mod db;
pub mod downloader;
pub mod gosync;
pub mod java_runtime;
pub mod launcher;
pub mod models;
pub mod optimizer;
pub mod paths;
pub mod progress;
pub mod updater;

use api::aggregator::search_unified_hub;
use api::curseforge::{fetch_curseforge_project_details, list_curseforge_versions};
use api::modrinth::{fetch_modrinth_project_details, list_modrinth_versions};
use auth::{
    build_desktop_authorize_url, create_offline_account, login_microsoft_from_redirect_url,
    refresh_microsoft_account,
};
use content::jar_inspector::image_file_to_data_url;
use content::{
    check_profile_updates, duplicate_installation, import_local_file_to_profile,
    import_modpack_archive, install_content_with_dependencies, install_specific_content_version,
    list_saved_servers, list_screenshots, list_world_saves, remove_installed_content,
    sync_profile_disk_content, toggle_content_enabled, write_saved_servers,
};
use db::Database;
use downloader::{download_single_file, DownloadTaskItem};
use gosync::{
    apply_gosync_manifest, build_gosync_manifest, host_gosync_lan_one_shot,
    pull_gosync_from_lan_peer, save_gosync_manifest_file,
};
use java_runtime::{
    ensure_mobile_java_runtime, list_java_runtimes, remove_mobile_java_runtime,
};
use jni::objects::{JClass, JString};
use jni::sys::jstring;
use jni::JNIEnv;
use launcher::{
    analyze_mobile_crash_log, fetch_minecraft_versions, fetch_modloader_versions,
    prepare_and_build_mobile_launch_spec,
};
use models::{
    ContentType, GoSyncManifest, MobileLauncherSettings, ModLoaderType, QuickPlayTarget,
    SavedServerEntry,
};
use optimizer::{install_mobile_fps_booster_pack, recommend_gpu_profile};
use paths::LauncherPaths;
use progress::ProgressHub;
use serde::Serialize;
use serde_json::{json, Value};
use std::fs;
use std::path::PathBuf;
use std::sync::{Arc, OnceLock};
use std::time::Duration;
use updater::{check_github_mobile_update, current_mobile_version, download_apk_update};

pub struct CoreEngine {
    pub rt: tokio::runtime::Runtime,
    pub paths: LauncherPaths,
    pub db: Arc<Database>,
    pub http: reqwest::Client,
    pub progress: ProgressHub,
}

static CORE_ENGINE: OnceLock<CoreEngine> = OnceLock::new();

fn ok_json<T: Serialize>(data: T) -> String {
    serde_json::to_string(&json!({ "ok": true, "data": data }))
        .unwrap_or_else(|e| format!("{{\"ok\":false,\"error\":\"{}\"}}", e))
}

fn err_json(msg: impl ToString) -> String {
    serde_json::to_string(&json!({ "ok": false, "error": msg.to_string() }))
        .unwrap_or_else(|_| "{\"ok\":false,\"error\":\"Internal error\"}".to_string())
}

pub fn init_core_engine(base_dir: &str, exec_dir: &str) -> Result<&'static CoreEngine, String> {
    if let Some(existing) = CORE_ENGINE.get() {
        return Ok(existing);
    }

    let exec_target = if exec_dir.trim().is_empty() {
        base_dir
    } else {
        exec_dir
    };
    let paths = LauncherPaths::from_roots(&PathBuf::from(base_dir), &PathBuf::from(exec_target))
        .map_err(|e| e.to_string())?;
    let db = Arc::new(
        Database::open(&paths.db_file, &paths.root.to_string_lossy()).map_err(|e| e.to_string())?,
    );
    let rt = tokio::runtime::Builder::new_multi_thread()
        .worker_threads(4)
        .enable_all()
        .build()
        .map_err(|e| e.to_string())?;
    let http = reqwest::Client::builder()
        .user_agent(concat!(
            "TonnamStudio/GoLauncher-Mobile/",
            env!("CARGO_PKG_VERSION"),
            " (Android; arm64-v8a)"
        ))
        .pool_max_idle_per_host(64)
        .tcp_nodelay(true)
        .connect_timeout(Duration::from_secs(15))
        .build()
        .map_err(|e| e.to_string())?;

    let engine = CoreEngine {
        rt,
        paths,
        db,
        http,
        progress: ProgressHub::new(),
    };
    let _ = CORE_ENGINE.set(engine);
    CORE_ENGINE
        .get()
        .ok_or_else(|| "Failed to initialize CoreEngine".to_string())
}

pub fn dispatch_command(method: &str, payload_raw: &str) -> String {
    let Some(core) = CORE_ENGINE.get() else {
        return err_json("GoLauncher Rust Core not initialized yet.");
    };
    let args: Value = if payload_raw.trim().is_empty() {
        json!({})
    } else {
        match serde_json::from_str(payload_raw) {
            Ok(v) => v,
            Err(e) => return err_json(format!("Invalid JSON payload: {e}")),
        }
    };

    match dispatch_inner(core, method, &args) {
        Ok(json_out) => json_out,
        Err(e) => err_json(e),
    }
}

fn str_arg<'a>(args: &'a Value, key: &str) -> Option<&'a str> {
    args.get(key).and_then(|v| v.as_str())
}

fn dispatch_inner(core: &CoreEngine, method: &str, args: &Value) -> anyhow::Result<String> {
    match method {
        "get_version" => Ok(ok_json(current_mobile_version())),

        "get_settings" => Ok(ok_json(core.db.get_settings()?)),

        "save_settings" => {
            let next: MobileLauncherSettings = serde_json::from_value(
                args.get("settings").cloned().unwrap_or_else(|| args.clone()),
            )?;
            core.db.save_settings(&next)?;
            Ok(ok_json(true))
        }

        "recommend_gpu_profile" => {
            let gl_renderer = str_arg(args, "glRenderer").unwrap_or("Adreno");
            let total_ram_mb = args
                .get("totalRamMb")
                .and_then(|v| v.as_u64())
                .unwrap_or(8192) as u32;
            let vulkan_1_3 = args
                .get("vulkanSupported")
                .and_then(|v| v.as_bool())
                .unwrap_or(true);
            let mc_ver = str_arg(args, "gameVersion").unwrap_or("1.21.4");
            Ok(ok_json(recommend_gpu_profile(
                gl_renderer,
                total_ram_mb,
                vulkan_1_3,
                mc_ver,
            )))
        }

        "list_profiles" => Ok(ok_json(core.db.list_profiles()?)),

        "create_profile" => {
            let name = str_arg(args, "name").unwrap_or("New Installation");
            let game_version = str_arg(args, "gameVersion").unwrap_or("1.21.4");
            let loader = ModLoaderType::from_str_lossy(str_arg(args, "loader").unwrap_or("fabric"));
            let loader_version = str_arg(args, "loaderVersion")
                .filter(|s| !s.is_empty())
                .map(|s| s.to_string());
            let icon = str_arg(args, "icon").map(|s| s.to_string());
            let memory_mb = args
                .get("memoryMb")
                .and_then(|v| v.as_u64())
                .unwrap_or(3072) as u32;
            let renderer = str_arg(args, "rendererBackend").map(|s| s.to_string());
            let res_scale = args
                .get("resolutionScale")
                .and_then(|v| v.as_u64())
                .map(|v| v as u32);

            let created = core.db.create_profile(
                name,
                game_version,
                loader,
                loader_version,
                icon,
                memory_mb,
                renderer,
                res_scale,
                None,
            )?;
            core.paths.ensure_profile_dirs(&created.slug)?;
            Ok(ok_json(created))
        }

        "update_profile" => {
            let id = str_arg(args, "id").ok_or_else(|| anyhow::anyhow!("Missing id"))?;
            let existing = core.db.get_profile(id)?;
            let updated = core.db.update_profile_full(
                id,
                str_arg(args, "name").unwrap_or(&existing.name),
                str_arg(args, "gameVersion").unwrap_or(&existing.game_version),
                str_arg(args, "loader")
                    .map(ModLoaderType::from_str_lossy)
                    .unwrap_or(existing.loader),
                args.get("loaderVersion")
                    .and_then(|v| v.as_str())
                    .filter(|s| !s.is_empty())
                    .map(|s| s.to_string()),
                args.get("icon")
                    .and_then(|v| v.as_str())
                    .map(|s| s.to_string()),
                args.get("memoryMb")
                    .and_then(|v| v.as_u64())
                    .map(|v| v as u32)
                    .unwrap_or(existing.memory_mb),
                str_arg(args, "rendererBackend").unwrap_or(&existing.renderer_backend),
                args.get("resolutionScale")
                    .and_then(|v| v.as_u64())
                    .map(|v| v as u32)
                    .unwrap_or(existing.resolution_scale),
                str_arg(args, "gcMode").unwrap_or(&existing.gc_mode),
                args.get("jvmArgs")
                    .and_then(|v| v.as_str())
                    .map(|s| s.to_string()),
            )?;
            Ok(ok_json(updated))
        }

        "delete_profile" => {
            let id = str_arg(args, "id").ok_or_else(|| anyhow::anyhow!("Missing id"))?;
            if let Some(slug) = core.db.delete_profile(id)? {
                let dir = core.paths.profile_dir(&slug);
                if dir.exists() {
                    let _ = fs::remove_dir_all(dir);
                }
            }
            Ok(ok_json(true))
        }

        "duplicate_profile" => {
            let id = str_arg(args, "profileId").ok_or_else(|| anyhow::anyhow!("Missing profileId"))?;
            Ok(ok_json(duplicate_installation(&core.db, &core.paths, id)?))
        }

        "reorder_profiles" => {
            let ids: Vec<String> = serde_json::from_value(
                args.get("orderedIds").cloned().unwrap_or_else(|| json!([])),
            )?;
            core.db.reorder_profiles(&ids)?;
            Ok(ok_json(true))
        }

        "get_minecraft_versions" => {
            let inc = args
                .get("includeSnapshots")
                .and_then(|v| v.as_bool())
                .unwrap_or(false);
            let res = core
                .rt
                .block_on(fetch_minecraft_versions(&core.http, inc))?;
            Ok(ok_json(res))
        }

        "get_modloader_versions" => {
            let loader = ModLoaderType::from_str_lossy(str_arg(args, "loader").unwrap_or("fabric"));
            let gv = str_arg(args, "gameVersion").unwrap_or("1.21.4");
            let res = core
                .rt
                .block_on(fetch_modloader_versions(&core.http, &loader, gv))?;
            Ok(ok_json(res))
        }

        "list_accounts" => Ok(ok_json(core.db.list_accounts()?)),

        "add_offline_account" => {
            let username = str_arg(args, "username").unwrap_or("");
            let acc = create_offline_account(username)?;
            core.db.upsert_account(&acc)?;
            Ok(ok_json(acc))
        }

        "set_active_account" => {
            let id = str_arg(args, "id").ok_or_else(|| anyhow::anyhow!("Missing id"))?;
            core.db.set_active_account(id)?;
            Ok(ok_json(true))
        }

        "remove_account" => {
            let id = str_arg(args, "id").ok_or_else(|| anyhow::anyhow!("Missing id"))?;
            core.db.delete_account(id)?;
            Ok(ok_json(true))
        }

        "get_microsoft_login_url" => Ok(ok_json(build_desktop_authorize_url())),

        "complete_microsoft_login" => {
            let redirect_url = str_arg(args, "redirectUrl")
                .ok_or_else(|| anyhow::anyhow!("Missing redirectUrl"))?;
            let acc = core
                .rt
                .block_on(login_microsoft_from_redirect_url(&core.http, redirect_url))?;
            core.db.upsert_account(&acc)?;
            Ok(ok_json(acc))
        }

        "search_hub" => {
            let settings = core.db.get_settings()?;
            let query = str_arg(args, "query").unwrap_or("");
            let ct = ContentType::from_str_lossy(str_arg(args, "contentType").unwrap_or("mod"));
            let gv = str_arg(args, "gameVersion").filter(|s| !s.is_empty());
            let ld = str_arg(args, "loader")
                .filter(|s| !s.is_empty() && *s != "all")
                .map(ModLoaderType::from_str_lossy);
            let src = str_arg(args, "sourceFilter");

            let items = core.rt.block_on(search_unified_hub(
                &core.http,
                &settings.curseforge_api_key,
                query,
                &ct,
                gv,
                ld.as_ref(),
                src,
            ))?;
            Ok(ok_json(items))
        }

        "get_project_details" => {
            let source = str_arg(args, "source").unwrap_or("modrinth");
            let project_id = str_arg(args, "projectId").unwrap_or("");
            let settings = core.db.get_settings()?;
            let details = core.rt.block_on(async {
                match source.to_lowercase().as_str() {
                    "curseforge" => {
                        fetch_curseforge_project_details(
                            &core.http,
                            &settings.curseforge_api_key,
                            project_id,
                        )
                        .await
                    }
                    _ => fetch_modrinth_project_details(&core.http, project_id).await,
                }
            })?;
            Ok(ok_json(details))
        }

        "get_modpack_versions" => {
            let source = str_arg(args, "source").unwrap_or("modrinth");
            let project_id = str_arg(args, "projectId").unwrap_or("");
            let settings = core.db.get_settings()?;
            let versions = core.rt.block_on(async {
                match source.to_lowercase().as_str() {
                    "curseforge" => {
                        list_curseforge_versions(
                            &core.http,
                            &settings.curseforge_api_key,
                            project_id,
                        )
                        .await
                    }
                    _ => list_modrinth_versions(&core.http, project_id).await,
                }
            })?;
            Ok(ok_json(versions))
        }

        "install_hub_item" => {
            let pid = str_arg(args, "profileId")
                .ok_or_else(|| anyhow::anyhow!("Missing profileId"))?;
            let profile = core.db.get_profile(pid)?;
            let settings = core.db.get_settings()?;
            let source = str_arg(args, "source").unwrap_or("modrinth");
            let project_id = str_arg(args, "projectId").unwrap_or("");
            let ct = ContentType::from_str_lossy(str_arg(args, "contentType").unwrap_or("mod"));
            let fb: Vec<(String, String)> = args
                .get("fallbackSources")
                .and_then(|v| serde_json::from_value(v.clone()).ok())
                .unwrap_or_default();

            let installed = core.rt.block_on(install_content_with_dependencies(
                &core.progress,
                &core.http,
                &core.db,
                &core.paths,
                &profile,
                source,
                project_id,
                &fb,
                ct,
                &settings.curseforge_api_key,
                settings.auto_install_dependencies,
            ))?;
            Ok(ok_json(installed))
        }

        "install_specific_content_file" => {
            let pid = str_arg(args, "profileId")
                .ok_or_else(|| anyhow::anyhow!("Missing profileId"))?;
            let profile = core.db.get_profile(pid)?;
            let ct = ContentType::from_str_lossy(str_arg(args, "contentType").unwrap_or("mod"));
            let source = str_arg(args, "source").unwrap_or("modrinth");
            let project_id = str_arg(args, "projectId").unwrap_or("");
            let version_id = str_arg(args, "versionId").unwrap_or("");
            let version_name = str_arg(args, "versionName").unwrap_or("");
            let title = str_arg(args, "title").unwrap_or("Content");
            let file_name = str_arg(args, "fileName").unwrap_or("mod.jar");
            let download_url = str_arg(args, "downloadUrl")
                .ok_or_else(|| anyhow::anyhow!("Missing downloadUrl"))?;
            let sha512 = str_arg(args, "sha512").map(|s| s.to_string());
            let icon_url = str_arg(args, "iconUrl").map(|s| s.to_string());

            let rec = core.rt.block_on(install_specific_content_version(
                &core.progress,
                &core.http,
                &core.db,
                &core.paths,
                &profile,
                ct,
                source,
                project_id,
                version_id,
                version_name,
                title,
                file_name,
                download_url,
                sha512,
                icon_url,
            ))?;
            Ok(ok_json(rec))
        }

        "install_specific_modpack_version" => {
            let title = str_arg(args, "title").unwrap_or("Modpack");
            let file_name = str_arg(args, "fileName").unwrap_or("modpack.mrpack");
            let download_url = str_arg(args, "downloadUrl")
                .ok_or_else(|| anyhow::anyhow!("Missing downloadUrl"))?;
            let sha512 = str_arg(args, "sha512").map(|s| s.to_string());
            let icon_url = str_arg(args, "iconUrl").map(|s| s.to_string());
            let custom_name = str_arg(args, "customName").filter(|s| !s.trim().is_empty());
            let settings = core.db.get_settings()?;

            let safe_fname: String = file_name
                .chars()
                .map(|c| {
                    if c.is_ascii_alphanumeric() || c == '.' || c == '-' || c == '_' {
                        c
                    } else {
                        '_'
                    }
                })
                .collect();
            let archive_dest = core.paths.cache_downloads.join(&safe_fname);

            let created = core.rt.block_on(async {
                core.progress.emit(
                    "modpack-dl",
                    &format!("Downloading {title}"),
                    &safe_fname,
                    12,
                    100,
                    false,
                    None,
                );
                download_single_file(
                    &core.http,
                    &DownloadTaskItem {
                        url: download_url.to_string(),
                        dest: archive_dest.clone(),
                        sha1: None,
                        sha512,
                        expected_size: None,
                        fast_exist_check: false,
                    },
                )
                .await?;

                import_modpack_archive(
                    &core.progress,
                    &core.http,
                    &core.db,
                    &core.paths,
                    &archive_dest,
                    Some(custom_name.unwrap_or(title)),
                    icon_url,
                    &settings.curseforge_api_key,
                )
                .await
            })?;
            Ok(ok_json(created))
        }

        "import_modpack_file" => {
            let file_path = str_arg(args, "filePath")
                .ok_or_else(|| anyhow::anyhow!("Missing filePath"))?;
            let settings = core.db.get_settings()?;
            let created = core.rt.block_on(import_modpack_archive(
                &core.progress,
                &core.http,
                &core.db,
                &core.paths,
                &PathBuf::from(file_path),
                None,
                None,
                &settings.curseforge_api_key,
            ))?;
            Ok(ok_json(created))
        }

        "install_mobile_fps_pack" => {
            let pid = str_arg(args, "profileId")
                .ok_or_else(|| anyhow::anyhow!("Missing profileId"))?;
            let profile = core.db.get_profile(pid)?;
            let settings = core.db.get_settings()?;
            let installed = core.rt.block_on(install_mobile_fps_booster_pack(
                &core.progress,
                &core.http,
                &core.db,
                &core.paths,
                &profile,
                &settings.curseforge_api_key,
            ))?;
            Ok(ok_json(installed))
        }

        "list_profile_content" => {
            let pid = str_arg(args, "profileId")
                .ok_or_else(|| anyhow::anyhow!("Missing profileId"))?;
            let profile = core.db.get_profile(pid)?;
            let dir = core.paths.ensure_profile_dirs(&profile.slug)?;
            Ok(ok_json(sync_profile_disk_content(&core.db, &profile.id, &dir)?))
        }

        "toggle_profile_content" => {
            let pid = str_arg(args, "profileId")
                .ok_or_else(|| anyhow::anyhow!("Missing profileId"))?;
            let item_id = str_arg(args, "itemId")
                .ok_or_else(|| anyhow::anyhow!("Missing itemId"))?;
            let enabled = args
                .get("enabled")
                .and_then(|v| v.as_bool())
                .unwrap_or(true);
            let profile = core.db.get_profile(pid)?;
            toggle_content_enabled(&core.db, &core.paths, &profile, item_id, enabled)?;
            Ok(ok_json(true))
        }

        "delete_profile_content" => {
            let pid = str_arg(args, "profileId")
                .ok_or_else(|| anyhow::anyhow!("Missing profileId"))?;
            let item_id = str_arg(args, "itemId")
                .ok_or_else(|| anyhow::anyhow!("Missing itemId"))?;
            let profile = core.db.get_profile(pid)?;
            remove_installed_content(&core.db, &core.paths, &profile, item_id)?;
            Ok(ok_json(true))
        }

        "import_local_file" => {
            let pid = str_arg(args, "profileId")
                .ok_or_else(|| anyhow::anyhow!("Missing profileId"))?;
            let file_path = str_arg(args, "filePath")
                .ok_or_else(|| anyhow::anyhow!("Missing filePath"))?;
            let ct = str_arg(args, "contentType").map(ContentType::from_str_lossy);
            let profile = core.db.get_profile(pid)?;
            let settings = core.db.get_settings()?;
            let rec = core.rt.block_on(import_local_file_to_profile(
                &core.http,
                &core.db,
                &core.paths,
                &profile,
                &PathBuf::from(file_path),
                ct,
                &settings.curseforge_api_key,
            ))?;
            Ok(ok_json(rec))
        }

        "check_profile_updates" => {
            let pid = str_arg(args, "profileId")
                .ok_or_else(|| anyhow::anyhow!("Missing profileId"))?;
            let profile = core.db.get_profile(pid)?;
            let settings = core.db.get_settings()?;
            let res = core.rt.block_on(check_profile_updates(
                &core.http,
                &core.db,
                &profile,
                &settings.curseforge_api_key,
            ))?;
            Ok(ok_json(res))
        }

        "encode_image_icon" => {
            let fp = str_arg(args, "filePath").unwrap_or("");
            let uri = image_file_to_data_url(&PathBuf::from(fp))
                .ok_or_else(|| anyhow::anyhow!("Unsupported image file"))?;
            Ok(ok_json(uri))
        }

        "list_profile_worlds" => {
            let pid = str_arg(args, "profileId")
                .ok_or_else(|| anyhow::anyhow!("Missing profileId"))?;
            let profile = core.db.get_profile(pid)?;
            Ok(ok_json(list_world_saves(&core.paths, &profile.slug)))
        }

        "list_profile_servers" => {
            let pid = str_arg(args, "profileId")
                .ok_or_else(|| anyhow::anyhow!("Missing profileId"))?;
            let profile = core.db.get_profile(pid)?;
            Ok(ok_json(list_saved_servers(&core.paths, &profile.slug)))
        }

        "save_profile_servers" => {
            let pid = str_arg(args, "profileId")
                .ok_or_else(|| anyhow::anyhow!("Missing profileId"))?;
            let servers: Vec<SavedServerEntry> = serde_json::from_value(
                args.get("servers").cloned().unwrap_or_else(|| json!([])),
            )?;
            let profile = core.db.get_profile(pid)?;
            write_saved_servers(&core.paths, &profile.slug, &servers)?;
            Ok(ok_json(list_saved_servers(&core.paths, &profile.slug)))
        }

        "list_profile_screenshots" => {
            let pid = str_arg(args, "profileId")
                .ok_or_else(|| anyhow::anyhow!("Missing profileId"))?;
            let profile = core.db.get_profile(pid)?;
            Ok(ok_json(list_screenshots(&core.paths, &profile.slug)))
        }

        "prepare_launch_spec" => {
            let pid = str_arg(args, "profileId")
                .ok_or_else(|| anyhow::anyhow!("Missing profileId"))?;
            let gpu_hint = str_arg(args, "glRenderer").unwrap_or("Adreno");
            let quick_play: Option<QuickPlayTarget> = args
                .get("quickPlay")
                .and_then(|v| serde_json::from_value(v.clone()).ok());

            let profile = core.db.get_profile(pid)?;
            let settings = core.db.get_settings()?;
            let accounts = core.db.list_accounts()?;
            let mut active_account = accounts
                .into_iter()
                .find(|a| a.is_active)
                .ok_or_else(|| anyhow::anyhow!("Select or create a player account first."))?;

            if active_account.account_type == "microsoft" {
                let now = chrono::Utc::now().timestamp();
                if active_account.expires_at.unwrap_or(0) - now < 300 {
                    if let Ok(refreshed) = core
                        .rt
                        .block_on(refresh_microsoft_account(&core.http, &active_account))
                    {
                        let _ = core.db.upsert_account(&refreshed);
                        active_account = refreshed;
                    }
                }
            }

            let _ = core.db.touch_profile_last_played(&profile.id);
            let spec = core.rt.block_on(prepare_and_build_mobile_launch_spec(
                &core.progress,
                &core.http,
                &core.paths,
                &profile,
                &active_account,
                &settings,
                gpu_hint,
                quick_play,
            ))?;
            Ok(ok_json(spec))
        }

        "record_playtime" => {
            let pid = str_arg(args, "profileId").unwrap_or("");
            let secs = args
                .get("seconds")
                .and_then(|v| v.as_u64())
                .unwrap_or(0);
            let _ = core.db.add_profile_playtime(pid, secs);
            Ok(ok_json(true))
        }

        "analyze_crash" => {
            let pid = str_arg(args, "profileId").unwrap_or("");
            let exit_code = args
                .get("exitCode")
                .and_then(|v| v.as_i64())
                .unwrap_or(1) as i32;
            let logs = str_arg(args, "logs").unwrap_or("");
            let profile = core.db.get_profile(pid)?;
            Ok(ok_json(analyze_mobile_crash_log(&profile, exit_code, logs)))
        }

        // GoSync Cross-Platform (PC <-> Mobile & PC <-> PC) Sync Commands!
        "export_gosync_manifest" => {
            let pid = str_arg(args, "profileId")
                .ok_or_else(|| anyhow::anyhow!("Missing profileId"))?;
            let path = save_gosync_manifest_file(&core.db, &core.paths, pid)?;
            let manifest = build_gosync_manifest(&core.db, &core.paths, pid)?;
            Ok(ok_json(json!({
                "filePath": path.to_string_lossy(),
                "manifest": manifest
            })))
        }

        "import_gosync_manifest" => {
            let settings = core.db.get_settings()?;
            let manifest: GoSyncManifest = if let Some(fp) = str_arg(args, "filePath") {
                serde_json::from_str(&fs::read_to_string(fp)?)?
            } else if let Some(raw) = str_arg(args, "manifestJson") {
                serde_json::from_str(raw)?
            } else {
                serde_json::from_value(
                    args.get("manifest")
                        .cloned()
                        .ok_or_else(|| anyhow::anyhow!("Missing manifest"))?,
                )?
            };
            let synced = core.rt.block_on(apply_gosync_manifest(
                &core.progress,
                &core.http,
                &core.db,
                &core.paths,
                manifest,
                &settings.curseforge_api_key,
            ))?;
            Ok(ok_json(synced))
        }

        "host_gosync_lan" => {
            let pid = str_arg(args, "profileId")
                .ok_or_else(|| anyhow::anyhow!("Missing profileId"))?;
            let settings = core.db.get_settings()?;
            let manifest = build_gosync_manifest(&core.db, &core.paths, pid)?;
            let json_str = serde_json::to_string_pretty(&manifest)?;
            let port = settings.gosync_lan_port;
            core.rt.spawn(async move {
                let _ = host_gosync_lan_one_shot(json_str, port).await;
            });
            Ok(ok_json(json!({ "port": port, "syncUuid": manifest.sync_uuid })))
        }

        "pull_gosync_lan" => {
            let peer = str_arg(args, "peerHost")
                .ok_or_else(|| anyhow::anyhow!("Missing peerHost"))?;
            let settings = core.db.get_settings()?;
            let synced = core.rt.block_on(pull_gosync_from_lan_peer(
                &core.progress,
                &core.http,
                &core.db,
                &core.paths,
                peer,
                &settings.curseforge_api_key,
            ))?;
            Ok(ok_json(synced))
        }

        // Google Drive Cloud Sync (100% compatible with GoLauncher PC!)
        "google_drive_get_status" => Ok(ok_json(cloud_sync::get_google_drive_status(&core.db))),

        "google_drive_finish_pending_auth" => {
            let st = core.rt.block_on(cloud_sync::finish_pending_google_auth(
                &core.db,
                &core.http,
            ))?;
            Ok(ok_json(st))
        }

        "google_drive_start_auth" => {
            let db_arc = Arc::clone(&core.db);
            let http = core.http.clone();
            let rt_handle = core.rt.handle().clone();
            let auth_url = core.rt.block_on(cloud_sync::start_google_drive_oauth_session(
                &rt_handle, db_arc, http,
            ))?;
            Ok(ok_json(json!({ "authUrl": auth_url })))
        }

        "google_drive_sign_out" => Ok(ok_json(cloud_sync::sign_out_google_drive(&core.db)?)),

        "google_drive_list" => {
            let list = core.rt.block_on(cloud_sync::list_cloud_installations(
                &core.db,
                &core.http,
            ))?;
            Ok(ok_json(list))
        }

        "google_drive_upload" => {
            let pid = str_arg(args, "profileId")
                .ok_or_else(|| anyhow::anyhow!("Missing profileId"))?;
            let include_worlds = args
                .get("includeWorlds")
                .and_then(|v| v.as_bool())
                .unwrap_or(false);
            let entry = core.rt.block_on(cloud_sync::upload_installation_to_drive(
                &core.progress,
                &core.db,
                &core.paths,
                &core.http,
                pid,
                include_worlds,
            ))?;
            Ok(ok_json(entry))
        }

        "google_drive_download" => {
            let fid = str_arg(args, "fileId")
                .ok_or_else(|| anyhow::anyhow!("Missing fileId"))?;
            let profile = core.rt.block_on(cloud_sync::download_installation_from_drive(
                &core.progress,
                &core.db,
                &core.paths,
                &core.http,
                fid,
            ))?;
            Ok(ok_json(profile))
        }

        "google_drive_delete" => {
            let fid = str_arg(args, "fileId")
                .ok_or_else(|| anyhow::anyhow!("Missing fileId"))?;
            core.rt.block_on(cloud_sync::delete_cloud_installation(
                &core.db,
                &core.http,
                fid,
            ))?;
            Ok(ok_json(true))
        }

        // ARM64 OpenJDK Runtime Manager (Java 8 / 17 / 21 / 25)
        "list_java_runtimes" => Ok(ok_json(list_java_runtimes(&core.paths))),

        "install_java_runtime" => {
            let major = args
                .get("major")
                .and_then(|v| v.as_u64())
                .unwrap_or(21) as u32;
            let force = args
                .get("forceReinstall")
                .and_then(|v| v.as_bool())
                .unwrap_or(false);
            let _installed_dir = core.rt.block_on(ensure_mobile_java_runtime(
                &core.progress,
                &core.http,
                &core.paths,
                major,
                force,
            ))?;
            Ok(ok_json(list_java_runtimes(&core.paths)))
        }

        "remove_java_runtime" => {
            let major = args
                .get("major")
                .and_then(|v| v.as_u64())
                .ok_or_else(|| anyhow::anyhow!("Missing major"))? as u32;
            remove_mobile_java_runtime(&core.paths, major)?;
            Ok(ok_json(list_java_runtimes(&core.paths)))
        }

        // In-App GitHub `.apk` Self-Updater!
        "check_mobile_update" => {
            let repo = str_arg(args, "repo");
            let info = core
                .rt
                .block_on(check_github_mobile_update(&core.http, repo))?;
            Ok(ok_json(info))
        }

        "download_mobile_update" => {
            let url = str_arg(args, "downloadUrl")
                .ok_or_else(|| anyhow::anyhow!("Missing downloadUrl"))?;
            let name = str_arg(args, "assetName").unwrap_or("GoLauncher-Mobile-update.apk");
            let apk_path = core.rt.block_on(download_apk_update(
                &core.progress,
                &core.http,
                &core.paths,
                url,
                name,
            ))?;
            Ok(ok_json(apk_path.to_string_lossy().to_string()))
        }

        _ => anyhow::bail!("Unknown Rust Core method: {method}"),
    }
}

// ============================================================================
// JNI Bindings (`com.tonnamstudio.golauncher.core.RustCoreBridge`)
// ============================================================================

#[no_mangle]
pub extern "system" fn Java_com_tonnamstudio_golauncher_core_RustCoreBridge_nativeInit<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    base_dir: JString<'local>,
    exec_dir: JString<'local>,
) -> jstring {
    let dir_str: String = match env.get_string(&base_dir) {
        Ok(s) => s.into(),
        Err(e) => {
            return env
                .new_string(err_json(e))
                .expect("JNI string")
                .into_raw()
        }
    };
    let exec_str: String = env
        .get_string(&exec_dir)
        .map(Into::into)
        .unwrap_or_else(|_| dir_str.clone());
    let resp = match init_core_engine(&dir_str, &exec_str) {
        Ok(_) => ok_json(json!({
            "version": current_mobile_version(),
            "baseDir": dir_str,
            "execDir": exec_str
        })),
        Err(e) => err_json(e),
    };
    env.new_string(resp).expect("JNI string").into_raw()
}

#[no_mangle]
pub extern "system" fn Java_com_tonnamstudio_golauncher_core_RustCoreBridge_nativeInvoke<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    method: JString<'local>,
    payload_json: JString<'local>,
) -> jstring {
    let m_str: String = env
        .get_string(&method)
        .map(Into::into)
        .unwrap_or_default();
    let p_str: String = env
        .get_string(&payload_json)
        .map(Into::into)
        .unwrap_or_default();
    let resp = dispatch_command(&m_str, &p_str);
    env.new_string(resp).expect("JNI string").into_raw()
}

#[no_mangle]
pub extern "system" fn Java_com_tonnamstudio_golauncher_core_RustCoreBridge_nativePollProgress<
    'local,
>(
    env: JNIEnv<'local>,
    _class: JClass<'local>,
) -> jstring {
    let snap = CORE_ENGINE.get().and_then(|c| c.progress.snapshot());
    let resp = ok_json(snap);
    env.new_string(resp).expect("JNI string").into_raw()
}

#[cfg(test)]
mod tests {
    use crate::api::aggregator::normalize_dedup_key;
    use crate::auth::offline_uuid_v3;
    use crate::content::fingerprint::curseforge_murmur2;
    use crate::launcher::{
        build_mobile_gc_and_perf_flags, is_desktop_native_artifact, required_java_major,
    };
    use crate::optimizer::recommend_gpu_profile;
    use crate::updater::is_newer_version;

    #[test]
    fn test_mobile_java_and_zgc_tuning() {
        assert_eq!(required_java_major("1.12.2"), 8);
        assert_eq!(required_java_major("1.20.1"), 17);
        assert_eq!(required_java_major("1.21.4"), 21);
        assert_eq!(required_java_major("26.4.1"), 25);

        let flags_21 =
            build_mobile_gc_and_perf_flags(21, 4096, "auto", "libmobileglues.so");
        assert!(flags_21.contains(&"-XX:+UseParallelGC".to_string()));
        assert!(flags_21.contains(&"-Dorg.lwjgl.util.NoChecks=true".to_string()));
        assert!(flags_21.contains(&"-Dorg.lwjgl.opengl.libname=libmobileglues.so".to_string()));

        let g1_flags =
            build_mobile_gc_and_perf_flags(17, 3072, "g1gc_mobile", "libmobileglues.so");
        assert!(g1_flags.contains(&"-XX:+UseG1GC".to_string()));
    }

    #[test]
    fn test_gpu_autotuner_and_desktop_native_filter() {
        let rec = recommend_gpu_profile("Adreno (TM) 750", 12288, true, "1.21.4");
        assert_eq!(rec.recommended_renderer, "mobileglues");
        assert_eq!(rec.recommended_gc_mode, "g1gc_mobile");

        let legacy = recommend_gpu_profile("Mali-G78", 6144, false, "1.8.9");
        assert_eq!(legacy.recommended_renderer, "holy_gl4es");

        assert!(is_desktop_native_artifact(
            "org.lwjgl:lwjgl:3.3.3:natives-windows"
        ));
        assert!(!is_desktop_native_artifact("org.lwjgl:lwjgl:3.3.3"));
    }

    #[test]
    fn test_dedup_murmur_uuid_and_updater() {
        assert_eq!(
            normalize_dedup_key("Sodium", "sodium"),
            normalize_dedup_key("Sodium (Fabric)", "sodium-fabric")
        );
        assert_eq!(
            curseforge_murmur2(b"golauncher"),
            curseforge_murmur2(b"go \n launcher")
        );
        assert_eq!(offline_uuid_v3("Tonnam").len(), 36);
        assert!(is_newer_version("1.0.0", "v1.0.1"));
    }
}
