use crate::content::{
    install_content_with_dependencies, list_saved_servers, sync_profile_disk_content,
    write_saved_servers,
};
use crate::db::Database;
use crate::models::{
    CloudInstallationEntry, ContentType, GameProfile, GoSyncCloudItem, GoSyncCloudManifest,
    GoogleDriveStatus,
};
use crate::paths::LauncherPaths;
use crate::progress::ProgressHub;
use base64::Engine as _;
use serde_json::{json, Value};
use sha2::{Digest, Sha256};
use std::collections::HashSet;
use std::fs;
use std::io::{Read, Write};
use std::path::{Path, PathBuf};
use std::sync::Arc;
use tokio::io::{AsyncReadExt, AsyncWriteExt};
use tokio::net::TcpListener;
use zip::write::SimpleFileOptions;

pub const GOSYNC_CLOUD_SCHEMA_VERSION: u32 = 2;
const DRIVE_FOLDER_NAME: &str = "GoLauncher Sync";
const BUILTIN_GOOGLE_CLIENT_ID: Option<&str> = option_env!("GOLAUNCHER_GOOGLE_CLIENT_ID");
const BUILTIN_GOOGLE_CLIENT_SECRET: Option<&str> = option_env!("GOLAUNCHER_GOOGLE_CLIENT_SECRET");
const GOOGLE_AUTH_ENDPOINT: &str = "https://accounts.google.com/o/oauth2/v2/auth";
const GOOGLE_TOKEN_ENDPOINT: &str = "https://oauth2.googleapis.com/token";
const GOOGLE_USERINFO_ENDPOINT: &str = "https://www.googleapis.com/oauth2/v2/userinfo";
const GOOGLE_DRIVE_FILES_API: &str = "https://www.googleapis.com/drive/v3/files";
const GOOGLE_DRIVE_UPLOAD_API: &str = "https://www.googleapis.com/upload/drive/v3/files";

pub fn generate_pkce_pair() -> (String, String) {
    let verifier = format!(
        "{}{}",
        uuid::Uuid::new_v4().simple(),
        uuid::Uuid::new_v4().simple()
    );
    let mut hasher = Sha256::new();
    hasher.update(verifier.as_bytes());
    let digest = hasher.finalize();
    let challenge = base64::engine::general_purpose::URL_SAFE_NO_PAD.encode(digest);
    (verifier, challenge)
}

fn resolve_google_oauth_credentials(db: &Database) -> (String, String) {
    let saved_id = db
        .get_raw_setting("google_client_id")
        .unwrap_or_default()
        .trim()
        .to_string();
    let saved_secret = db
        .get_raw_setting("google_client_secret")
        .unwrap_or_default()
        .trim()
        .to_string();

    let client_id = if !saved_id.is_empty() {
        saved_id
    } else {
        BUILTIN_GOOGLE_CLIENT_ID.unwrap_or_default().trim().to_string()
    };
    let client_secret = if !saved_secret.is_empty() {
        saved_secret
    } else {
        BUILTIN_GOOGLE_CLIENT_SECRET.unwrap_or_default().trim().to_string()
    };
    (client_id, client_secret)
}

pub fn get_google_drive_status(db: &Database) -> GoogleDriveStatus {
    let refresh_token = db
        .get_raw_setting("google_refresh_token")
        .unwrap_or_default();
    let access_token = db
        .get_raw_setting("google_access_token")
        .unwrap_or_default();
    let email = db
        .get_raw_setting("google_email")
        .filter(|s| !s.trim().is_empty());
    let name = db
        .get_raw_setting("google_name")
        .filter(|s| !s.trim().is_empty());
    let avatar_url = db
        .get_raw_setting("google_avatar_url")
        .filter(|s| !s.trim().is_empty());
    let auth_error = db
        .get_raw_setting("google_auth_error")
        .filter(|s| !s.trim().is_empty());

    let connected = (!refresh_token.is_empty() || !access_token.is_empty()) && email.is_some();
    GoogleDriveStatus {
        connected,
        email,
        name,
        avatar_url,
        auth_error,
    }
}

pub fn sign_out_google_drive(db: &Database) -> anyhow::Result<GoogleDriveStatus> {
    for key in [
        "google_access_token",
        "google_refresh_token",
        "google_expires_at",
        "google_email",
        "google_name",
        "google_avatar_url",
        "google_auth_error",
    ] {
        db.set_raw_setting(key, "")?;
    }
    Ok(get_google_drive_status(db))
}

/// Starts an asynchronous localhost loopback listener for Google OAuth 2.0 + PKCE and returns the browser URL immediately!
pub async fn start_google_drive_oauth_session(
    rt: &tokio::runtime::Handle,
    db: Arc<Database>,
    http: reqwest::Client,
) -> anyhow::Result<String> {
    let (client_id, _client_secret) = resolve_google_oauth_credentials(&db);
    if client_id.is_empty() {
        anyhow::bail!("Google OAuth Client ID is not configured in this build.");
    }

    let _ = db.set_raw_setting("google_auth_error", "");
    let _ = db.set_raw_setting("google_pending_code", "");
    let _ = db.set_raw_setting("google_pending_redirect", "");
    let _ = db.set_raw_setting("google_pending_verifier", "");

    let listener = TcpListener::bind("127.0.0.1:0").await?;
    let port = listener.local_addr()?.port();
    let redirect_uri = format!("http://localhost:{port}/callback");
    let (verifier, challenge) = generate_pkce_pair();
    let state_token = uuid::Uuid::new_v4().simple().to_string();

    let scope = "https://www.googleapis.com/auth/drive.file openid email profile";
    let auth_url = format!(
        "{GOOGLE_AUTH_ENDPOINT}?client_id={}&redirect_uri={}&response_type=code&scope={}&access_type=offline&prompt=consent&state={}&code_challenge={}&code_challenge_method=S256",
        urlencoding::encode(&client_id),
        urlencoding::encode(&redirect_uri),
        urlencoding::encode(scope),
        urlencoding::encode(&state_token),
        urlencoding::encode(&challenge),
    );

    // Spawn background loopback receiver: saves auth code locally so token exchange runs in FOREGROUND
    // (avoids Android 13-15 Samsung One UI background outbound network restriction!).
    let _ = http;
    rt.spawn(async move {
        let res = receive_google_oauth_code_loopback(
            listener,
            &db,
            redirect_uri,
            verifier,
            state_token,
        )
        .await;
        if let Err(err) = res {
            let _ = db.set_raw_setting("google_auth_error", &format!("{err:#}"));
        }
    });

    Ok(auth_url)
}

async fn receive_google_oauth_code_loopback(
    listener: TcpListener,
    db: &Database,
    redirect_uri: String,
    verifier: String,
    state_token: String,
) -> anyhow::Result<()> {
    let (mut socket, _) =
        tokio::time::timeout(std::time::Duration::from_secs(240), listener.accept())
            .await
            .map_err(|_| anyhow::anyhow!("Google Sign-In timed out"))??;

    let mut buf = vec![0u8; 8192];
    let n = socket.read(&mut buf).await?;
    let req_str = String::from_utf8_lossy(&buf[..n]);
    let first_line = req_str.lines().next().unwrap_or_default();
    let req_path = first_line.split_whitespace().nth(1).unwrap_or_default();
    let query_str = req_path.split_once('?').map(|x| x.1).unwrap_or_default();

    let mut auth_code: Option<String> = None;
    let mut returned_state: Option<String> = None;
    let mut oauth_error: Option<String> = None;

    for pair in query_str.split('&') {
        if let Some((k, v)) = pair.split_once('=') {
            let decoded = urlencoding::decode(v)
                .map(|c| c.into_owned())
                .unwrap_or_else(|_| v.to_string());
            match k {
                "code" => auth_code = Some(decoded),
                "state" => returned_state = Some(decoded),
                "error" => oauth_error = Some(decoded),
                _ => {}
            }
        }
    }

    let html_body = if oauth_error.is_some() || auth_code.is_none() {
        "<html><meta name='viewport' content='width=device-width,initial-scale=1'><body style='background:#0b0f17;color:#f8fafc;font-family:system-ui;display:flex;align-items:center;justify-content:center;height:100vh;margin:0;padding:20px;text-align:center'><div><h2>Sign-In Cancelled</h2><p>Return to GoLauncher Mobile.</p></div></body></html>"
    } else {
        "<html><meta name='viewport' content='width=device-width,initial-scale=1'><body style='background:#0b0f17;color:#f8fafc;font-family:system-ui;display:flex;align-items:center;justify-content:center;height:100vh;margin:0;padding:20px;text-align:center'><div><h2 style='color:#34d399'>Google Account Approved!</h2><p>Switch back to GoLauncher Mobile to finish connecting.</p></div></body></html>"
    };
    let http_resp = format!(
        "HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{}",
        html_body.len(),
        html_body
    );
    let _ = socket.write_all(http_resp.as_bytes()).await;
    let _ = socket.shutdown().await;

    if let Some(err) = oauth_error {
        anyhow::bail!("Google OAuth error: {err}");
    }
    let code = auth_code.ok_or_else(|| anyhow::anyhow!("No authorization code received"))?;
    if returned_state.as_deref() != Some(state_token.as_str()) {
        anyhow::bail!("OAuth state mismatch; please try again");
    }

    db.set_raw_setting("google_pending_redirect", &redirect_uri)?;
    db.set_raw_setting("google_pending_verifier", &verifier)?;
    db.set_raw_setting("google_pending_code", &code)?;
    Ok(())
}

/// Exchanges any pending Google OAuth authorization code while GoLauncher Mobile is in the foreground!
pub async fn finish_pending_google_auth(
    db: &Database,
    http: &reqwest::Client,
) -> anyhow::Result<GoogleDriveStatus> {
    let code = db
        .get_raw_setting("google_pending_code")
        .unwrap_or_default()
        .trim()
        .to_string();
    if code.is_empty() {
        return Ok(get_google_drive_status(db));
    }

    let redirect_uri = db
        .get_raw_setting("google_pending_redirect")
        .unwrap_or_default();
    let verifier = db
        .get_raw_setting("google_pending_verifier")
        .unwrap_or_default();
    let (client_id, client_secret) = resolve_google_oauth_credentials(db);

    let mut form: Vec<(&str, String)> = vec![
        ("grant_type", "authorization_code".to_string()),
        ("code", code),
        ("client_id", client_id),
        ("redirect_uri", redirect_uri),
        ("code_verifier", verifier),
    ];
    if !client_secret.is_empty() {
        form.push(("client_secret", client_secret));
    }

    let resp = match http.post(GOOGLE_TOKEN_ENDPOINT).form(&form).send().await {
        Ok(r) => r,
        Err(e) => {
            // Keep pending code intact so next poll when app returns to foreground retries cleanly!
            anyhow::bail!("Waiting for network ({e:#})");
        }
    };

    // Clear pending code once Google server actually received it
    let _ = db.set_raw_setting("google_pending_code", "");
    let _ = db.set_raw_setting("google_pending_redirect", "");
    let _ = db.set_raw_setting("google_pending_verifier", "");

    let token_resp: Value = resp.json().await?;
    if let Some(err) = token_resp.get("error").and_then(|v| v.as_str()) {
        let desc = token_resp
            .get("error_description")
            .and_then(|v| v.as_str())
            .unwrap_or(err);
        let msg = format!("Google token exchange failed: {desc}");
        let _ = db.set_raw_setting("google_auth_error", &msg);
        anyhow::bail!("{msg}");
    }

    let access_token = token_resp
        .get("access_token")
        .and_then(|v| v.as_str())
        .ok_or_else(|| anyhow::anyhow!("Google did not return an access_token"))?;
    let refresh_token = token_resp
        .get("refresh_token")
        .and_then(|v| v.as_str())
        .unwrap_or_default();
    let expires_in = token_resp
        .get("expires_in")
        .and_then(|v| v.as_i64())
        .unwrap_or(3600);
    let expires_at = chrono::Utc::now().timestamp() + expires_in;

    db.set_raw_setting("google_access_token", access_token)?;
    if !refresh_token.is_empty() {
        db.set_raw_setting("google_refresh_token", refresh_token)?;
    }
    db.set_raw_setting("google_expires_at", &expires_at.to_string())?;

    let userinfo: Value = http
        .get(GOOGLE_USERINFO_ENDPOINT)
        .bearer_auth(access_token)
        .send()
        .await?
        .json()
        .await?;

    let email = userinfo
        .get("email")
        .and_then(|v| v.as_str())
        .unwrap_or("Google User");
    let name = userinfo
        .get("name")
        .and_then(|v| v.as_str())
        .unwrap_or(email);
    let picture = userinfo
        .get("picture")
        .and_then(|v| v.as_str())
        .unwrap_or_default();

    db.set_raw_setting("google_email", email)?;
    db.set_raw_setting("google_name", name)?;
    db.set_raw_setting("google_avatar_url", picture)?;
    db.set_raw_setting("google_auth_error", "")?;
    Ok(get_google_drive_status(db))
}

async fn parse_google_json_or_err(resp: reqwest::Response) -> anyhow::Result<Value> {
    let status = resp.status();
    let text = resp.text().await.unwrap_or_default();
    if !status.is_success() {
        if let Ok(v) = serde_json::from_str::<Value>(&text) {
            if let Some(msg) = v.pointer("/error/message").and_then(|m| m.as_str()) {
                anyhow::bail!("Google Drive API ({}): {}", status.as_u16(), msg);
            }
            if let Some(err) = v
                .get("error_description")
                .or_else(|| v.get("error"))
                .and_then(|m| m.as_str())
            {
                anyhow::bail!("Google API ({}): {}", status.as_u16(), err);
            }
        }
        anyhow::bail!(
            "Google Drive API error ({}): {}",
            status.as_u16(),
            text.chars().take(240).collect::<String>()
        );
    }
    if text.trim().is_empty() {
        return Ok(json!({}));
    }
    Ok(serde_json::from_str(&text)?)
}

async fn get_valid_access_token(
    db: &Database,
    http: &reqwest::Client,
) -> anyhow::Result<String> {
    let access = db.get_raw_setting("google_access_token").unwrap_or_default();
    let refresh = db
        .get_raw_setting("google_refresh_token")
        .unwrap_or_default();
    let expires_at = db
        .get_raw_setting("google_expires_at")
        .and_then(|s| s.parse::<i64>().ok())
        .unwrap_or(0);

    let now = chrono::Utc::now().timestamp();
    if !access.is_empty() && now < expires_at - 90 {
        return Ok(access);
    }
    if refresh.is_empty() {
        anyhow::bail!("Google Drive session expired. Please sign in again.");
    }

    let (client_id, client_secret) = resolve_google_oauth_credentials(db);
    let mut form: Vec<(&str, String)> = vec![
        ("grant_type", "refresh_token".to_string()),
        ("refresh_token", refresh),
        ("client_id", client_id),
    ];
    if !client_secret.trim().is_empty() {
        form.push(("client_secret", client_secret));
    }

    let resp: Value = http
        .post(GOOGLE_TOKEN_ENDPOINT)
        .form(&form)
        .send()
        .await?
        .json()
        .await?;

    if let Some(err) = resp.get("error").and_then(|v| v.as_str()) {
        anyhow::bail!("Failed to refresh Google Drive token ({err}). Please sign in again.");
    }

    let new_token = resp
        .get("access_token")
        .and_then(|v| v.as_str())
        .ok_or_else(|| anyhow::anyhow!("Google token refresh returned no access_token"))?
        .to_string();
    let expires_in = resp
        .get("expires_in")
        .and_then(|v| v.as_i64())
        .unwrap_or(3600);
    db.set_raw_setting("google_access_token", &new_token)?;
    db.set_raw_setting(
        "google_expires_at",
        &(chrono::Utc::now().timestamp() + expires_in).to_string(),
    )?;
    Ok(new_token)
}

async fn ensure_sync_folder(http: &reqwest::Client, token: &str) -> anyhow::Result<String> {
    let q = format!(
        "name='{}' and mimeType='application/vnd.google-apps.folder' and trashed=false",
        DRIVE_FOLDER_NAME
    );
    let url = format!(
        "{GOOGLE_DRIVE_FILES_API}?q={}&fields=files(id,name)&spaces=drive",
        urlencoding::encode(&q)
    );
    let list_resp = http.get(&url).bearer_auth(token).send().await?;
    let list = parse_google_json_or_err(list_resp).await?;

    if let Some(id) = list
        .pointer("/files/0/id")
        .and_then(|v| v.as_str())
        .filter(|s| !s.is_empty())
    {
        return Ok(id.to_string());
    }

    let created_resp = http
        .post(GOOGLE_DRIVE_FILES_API)
        .bearer_auth(token)
        .json(&json!({
            "name": DRIVE_FOLDER_NAME,
            "mimeType": "application/vnd.google-apps.folder"
        }))
        .send()
        .await?;
    let created = parse_google_json_or_err(created_resp).await?;
    created
        .get("id")
        .and_then(|v| v.as_str())
        .map(|s| s.to_string())
        .ok_or_else(|| anyhow::anyhow!("Failed to create GoLauncher Sync folder on Google Drive"))
}

pub async fn list_cloud_installations(
    db: &Database,
    http: &reqwest::Client,
) -> anyhow::Result<Vec<CloudInstallationEntry>> {
    let token = get_valid_access_token(db, http).await?;
    let folder_id = ensure_sync_folder(http, &token).await?;

    let q = format!("'{}' in parents and trashed=false", folder_id);
    let url = format!(
        "{GOOGLE_DRIVE_FILES_API}?q={}&orderBy=modifiedTime%20desc&fields=files(id,name,size,modifiedTime,appProperties)&spaces=drive",
        urlencoding::encode(&q)
    );
    let raw_resp = http.get(&url).bearer_auth(&token).send().await?;
    let resp = parse_google_json_or_err(raw_resp).await?;

    let mut out = Vec::new();
    if let Some(files) = resp.get("files").and_then(|v| v.as_array()) {
        for f in files {
            let file_name = f.get("name").and_then(|v| v.as_str()).unwrap_or_default();
            if !file_name.ends_with(".gosync.zip") {
                continue;
            }
            let file_id = f
                .get("id")
                .and_then(|v| v.as_str())
                .unwrap_or_default()
                .to_string();
            let props = f.get("appProperties");
            let prop_str = |k: &str| -> String {
                props
                    .and_then(|p| p.get(k))
                    .and_then(|v| v.as_str())
                    .unwrap_or_default()
                    .to_string()
            };

            let sync_uuid = prop_str("syncUuid");
            let profile_name = {
                let p = prop_str("profileName");
                if p.is_empty() {
                    file_name.trim_end_matches(".gosync.zip").to_string()
                } else {
                    p
                }
            };
            let game_version = prop_str("gameVersion");
            let loader = prop_str("loader");
            let loader_version = {
                let lv = prop_str("loaderVersion");
                if lv.is_empty() { None } else { Some(lv) }
            };
            let mod_count = prop_str("modCount").parse::<usize>().unwrap_or(0);
            let has_worlds = prop_str("hasWorlds") == "true";
            let origin_platform = {
                let p = prop_str("originPlatform");
                if p.is_empty() { "unknown".to_string() } else { p }
            };
            let origin_device = {
                let d = prop_str("originDevice");
                if d.is_empty() { "GoLauncher Device".to_string() } else { d }
            };
            let revision = prop_str("revision").parse::<u64>().unwrap_or(1);
            let size_bytes = f
                .get("size")
                .and_then(|v| v.as_str())
                .and_then(|s| s.parse::<u64>().ok())
                .unwrap_or(0);
            let updated_at = f
                .get("modifiedTime")
                .and_then(|v| v.as_str())
                .unwrap_or_default()
                .to_string();

            out.push(CloudInstallationEntry {
                file_id,
                sync_uuid,
                profile_name,
                game_version,
                loader,
                loader_version,
                mod_count,
                has_worlds,
                origin_platform,
                origin_device,
                revision,
                size_bytes,
                updated_at,
            });
        }
    }
    Ok(out)
}

pub fn build_smart_sync_bundle(
    db: &Database,
    paths: &LauncherPaths,
    profile_id: &str,
    include_worlds: bool,
    out_zip_path: &Path,
) -> anyhow::Result<GoSyncCloudManifest> {
    let profile = db.get_profile(profile_id)?;
    let settings = db.get_settings()?;
    let profile_dir = paths.ensure_profile_dirs(&profile.slug)?;
    let _ = sync_profile_disk_content(db, &profile.id, &profile_dir);

    let installed = db.list_installed_content(&profile.id)?;
    let servers = list_saved_servers(paths, &profile.slug);

    let mut manifest_items = Vec::new();
    let mut local_files_to_bundle: Vec<(PathBuf, String)> = Vec::new();

    for item in installed {
        let can_fetch_from_cdn = matches!(item.source.as_str(), "modrinth" | "curseforge")
            && item
                .source_project_id
                .as_deref()
                .map(|s| !s.trim().is_empty())
                .unwrap_or(false);

        let mut bundled = false;
        if !can_fetch_from_cdn {
            let sub = item.content_type.target_subfolder();
            if !sub.is_empty() {
                let candidate = profile_dir.join(sub).join(&item.file_name);
                if candidate.is_file() {
                    local_files_to_bundle.push((
                        candidate,
                        format!("overrides/{}/{}", sub, item.file_name),
                    ));
                    bundled = true;
                }
            }
        }

        manifest_items.push(GoSyncCloudItem {
            content_type: item.content_type,
            name: item.name,
            file_name: item.file_name,
            version_name: item.version_name,
            source: item.source,
            source_project_id: item.source_project_id,
            source_version_id: item.source_version_id,
            sha512: item.sha512,
            murmur2: item.murmur2,
            icon_url: item.icon_url,
            author: item.author,
            enabled: item.enabled,
            bundled_in_zip: bundled,
        });
    }

    let manifest = GoSyncCloudManifest {
        schema_version: GOSYNC_CLOUD_SCHEMA_VERSION,
        sync_uuid: profile.sync_uuid.clone(),
        revision: chrono::Utc::now().timestamp().max(1) as u64,
        exported_at: chrono::Utc::now().to_rfc3339(),
        origin_platform: "android-arm64".to_string(),
        origin_device: settings.gosync_device_name,
        profile_name: profile.name.clone(),
        game_version: profile.game_version.clone(),
        loader: profile.loader.clone(),
        loader_version: profile.loader_version.clone(),
        icon: profile.icon.clone(),
        include_worlds,
        items: manifest_items,
        servers,
    };

    if let Some(parent) = out_zip_path.parent() {
        fs::create_dir_all(parent)?;
    }
    let file = fs::File::create(out_zip_path)?;
    let mut zip = zip::ZipWriter::new(file);
    let opts = SimpleFileOptions::default()
        .compression_method(zip::CompressionMethod::Deflated)
        .unix_permissions(0o644);

    // 1. manifest.gosync.json
    zip.start_file("manifest.gosync.json", opts)?;
    zip.write_all(serde_json::to_string_pretty(&manifest)?.as_bytes())?;

    // 2. All root settings & mod data files
    const SKIP_ROOT_FILES: &[&str] = &[
        "usercache.json",
        "usernamecache.json",
        "launcher_profiles.json",
    ];
    if let Ok(entries) = fs::read_dir(&profile_dir) {
        for entry in entries.flatten() {
            let p = entry.path();
            let name = entry.file_name().to_string_lossy().to_string();
            let low = name.to_lowercase();
            if p.is_file() {
                if SKIP_ROOT_FILES.contains(&low.as_str())
                    || low.ends_with(".log")
                    || low.ends_with(".lock")
                    || low.ends_with(".tmp")
                    || low.starts_with("hs_err_pid")
                    || low.starts_with("replay_pid")
                {
                    continue;
                }
                zip.start_file(format!("overrides/{name}"), opts)?;
                let mut f = fs::File::open(&p)?;
                std::io::copy(&mut f, &mut zip)?;
            }
        }
    }

    // 3. All mod settings & mod data folders (config, defaultconfigs, xaero, XaeroWorldMap, XaeroWaypoints, journeymap, schematics, etc.)
    const EXCLUDED_DIRS: &[&str] = &[
        "mods",
        "resourcepacks",
        "shaderpacks",
        "saves",
        "logs",
        "crash-reports",
        "natives",
        "libraries",
        "versions",
        "assets",
        "cache",
        "downloads",
        "screenshots",
        "tmp",
        "temp",
        "debug",
        "telemetry",
        "webcache",
        "webcache2",
        "jcef",
        ".fabric",
        ".mixin.out",
        ".quilt",
        ".connector",
    ];
    if let Ok(entries) = fs::read_dir(&profile_dir) {
        for entry in entries.flatten() {
            let p = entry.path();
            if !p.is_dir() {
                continue;
            }
            let name = entry.file_name().to_string_lossy().to_string();
            let low = name.to_lowercase();
            if EXCLUDED_DIRS.contains(&low.as_str()) {
                continue;
            }
            add_dir_to_zip(&mut zip, &p, &format!("overrides/{name}"), opts)?;
        }
    }

    // 4. Custom/local mods, resourcepacks, shaders
    for (src_path, zip_entry_name) in local_files_to_bundle {
        if src_path.is_file() {
            zip.start_file(zip_entry_name, opts)?;
            let mut f = fs::File::open(&src_path)?;
            std::io::copy(&mut f, &mut zip)?;
        }
    }

    // 5. Optional Worlds (`saves/`)
    if include_worlds {
        let saves_dir = profile_dir.join("saves");
        if saves_dir.is_dir() {
            add_dir_to_zip(&mut zip, &saves_dir, "overrides/saves", opts)?;
        }
    }

    zip.finish()?;
    Ok(manifest)
}

pub async fn upload_installation_to_drive(
    progress: &ProgressHub,
    db: &Database,
    paths: &LauncherPaths,
    http: &reqwest::Client,
    profile_id: &str,
    include_worlds: bool,
) -> anyhow::Result<CloudInstallationEntry> {
    let res = upload_installation_to_drive_inner(progress, db, paths, http, profile_id, include_worlds).await;
    if let Err(ref e) = res {
        progress.emit(
            "cloud-upload",
            "Cloud Sync Failed",
            &e.to_string(),
            100,
            100,
            true,
            Some(e.to_string()),
        );
    }
    res
}

async fn upload_installation_to_drive_inner(
    progress: &ProgressHub,
    db: &Database,
    paths: &LauncherPaths,
    http: &reqwest::Client,
    profile_id: &str,
    include_worlds: bool,
) -> anyhow::Result<CloudInstallationEntry> {
    let profile = db.get_profile(profile_id)?;
    progress.emit(
        "cloud-upload",
        &format!("Cloud Sync: {}", profile.name),
        "Packing Smart Sync bundle (settings + configs + map data)...",
        15,
        100,
        false,
        None,
    );

    let bundle_path = paths
        .cache_downloads
        .join(format!("upload_{}.gosync.zip", profile.id));
    let manifest = build_smart_sync_bundle(db, paths, profile_id, include_worlds, &bundle_path)?;

    progress.emit(
        "cloud-upload",
        &format!("Cloud Sync: {}", profile.name),
        "Connecting to Google Drive...",
        35,
        100,
        false,
        None,
    );

    let token = get_valid_access_token(db, http).await?;
    let folder_id = ensure_sync_folder(http, &token).await?;

    let existing_list = list_cloud_installations(db, http).await.unwrap_or_default();
    let existing_file_id = existing_list
        .into_iter()
        .find(|e| e.sync_uuid == manifest.sync_uuid)
        .map(|e| e.file_id);

    let safe_name: String = manifest
        .profile_name
        .chars()
        .map(|c| if c.is_ascii_alphanumeric() || c == '-' || c == '_' { c } else { '_' })
        .take(40)
        .collect();
    let drive_filename = format!(
        "{}_{}.gosync.zip",
        if safe_name.is_empty() { "installation" } else { &safe_name },
        &manifest.sync_uuid.chars().take(8).collect::<String>()
    );
    let mod_count = manifest
        .items
        .iter()
        .filter(|i| i.content_type == ContentType::Mod)
        .count();

    let mut metadata = json!({
        "name": drive_filename,
        "mimeType": "application/zip",
        "appProperties": {
            "syncUuid": manifest.sync_uuid,
            "profileName": manifest.profile_name,
            "gameVersion": manifest.game_version,
            "loader": manifest.loader.as_str(),
            "loaderVersion": manifest.loader_version.clone().unwrap_or_default(),
            "modCount": mod_count.to_string(),
            "hasWorlds": if include_worlds { "true" } else { "false" },
            "originPlatform": manifest.origin_platform,
            "originDevice": manifest.origin_device,
            "revision": manifest.revision.to_string(),
        }
    });
    if existing_file_id.is_none() {
        metadata["parents"] = json!([folder_id]);
    }

    let zip_bytes = fs::read(&bundle_path)?;
    let size_bytes = zip_bytes.len() as u64;
    let _ = fs::remove_file(&bundle_path);

    progress.emit(
        "cloud-upload",
        &format!("Cloud Sync: {}", profile.name),
        &format!(
            "Uploading {:.1} MB to Google Drive...",
            (size_bytes as f64) / (1024.0 * 1024.0)
        ),
        60,
        100,
        false,
        None,
    );

    let init_resp = if let Some(fid) = &existing_file_id {
        let url = format!("{GOOGLE_DRIVE_UPLOAD_API}/{fid}?uploadType=resumable");
        http.patch(&url)
            .bearer_auth(&token)
            .header("X-Upload-Content-Type", "application/zip")
            .header("X-Upload-Content-Length", size_bytes.to_string())
            .json(&metadata)
            .send()
            .await?
    } else {
        let url = format!("{GOOGLE_DRIVE_UPLOAD_API}?uploadType=resumable");
        http.post(&url)
            .bearer_auth(&token)
            .header("X-Upload-Content-Type", "application/zip")
            .header("X-Upload-Content-Length", size_bytes.to_string())
            .json(&metadata)
            .send()
            .await?
    };

    if !init_resp.status().is_success() {
        let _ = parse_google_json_or_err(init_resp).await?;
        anyhow::bail!("Google Drive upload initiation failed");
    }

    let upload_session_url = init_resp
        .headers()
        .get("location")
        .and_then(|v| v.to_str().ok())
        .ok_or_else(|| anyhow::anyhow!("Google Drive did not return a resumable upload URL"))?
        .to_string();

    let put_resp = http
        .put(&upload_session_url)
        .header("Content-Type", "application/zip")
        .header("Content-Length", size_bytes.to_string())
        .body(zip_bytes)
        .send()
        .await?;
    let uploaded = parse_google_json_or_err(put_resp).await?;

    let final_file_id = uploaded
        .get("id")
        .and_then(|v| v.as_str())
        .or(existing_file_id.as_deref())
        .unwrap_or_default()
        .to_string();

    progress.emit(
        "cloud-upload",
        &format!("Cloud Sync: {}", profile.name),
        "Uploaded to Google Drive!",
        100,
        100,
        true,
        None,
    );

    Ok(CloudInstallationEntry {
        file_id: final_file_id,
        sync_uuid: manifest.sync_uuid,
        profile_name: manifest.profile_name,
        game_version: manifest.game_version,
        loader: manifest.loader.as_str().to_string(),
        loader_version: manifest.loader_version,
        mod_count,
        has_worlds: include_worlds,
        origin_platform: manifest.origin_platform,
        origin_device: manifest.origin_device,
        revision: manifest.revision,
        size_bytes,
        updated_at: chrono::Utc::now().to_rfc3339(),
    })
}

pub async fn download_installation_from_drive(
    progress: &ProgressHub,
    db: &Database,
    paths: &LauncherPaths,
    http: &reqwest::Client,
    file_id: &str,
) -> anyhow::Result<GameProfile> {
    let res = download_installation_from_drive_inner(progress, db, paths, http, file_id).await;
    if let Err(ref e) = res {
        progress.emit(
            "cloud-download",
            "Cloud Restore Failed",
            &e.to_string(),
            100,
            100,
            true,
            Some(e.to_string()),
        );
    }
    res
}

async fn download_installation_from_drive_inner(
    progress: &ProgressHub,
    db: &Database,
    paths: &LauncherPaths,
    http: &reqwest::Client,
    file_id: &str,
) -> anyhow::Result<GameProfile> {
    progress.emit(
        "cloud-download",
        "Google Drive Restore",
        "Downloading Smart Sync bundle from Google Drive...",
        10,
        100,
        false,
        None,
    );

    let token = get_valid_access_token(db, http).await?;
    let url = format!("{GOOGLE_DRIVE_FILES_API}/{file_id}?alt=media");
    let resp = http.get(&url).bearer_auth(&token).send().await?;
    if !resp.status().is_success() {
        let _ = parse_google_json_or_err(resp).await?;
        anyhow::bail!("Failed to download bundle from Google Drive");
    }
    let bytes = resp.bytes().await?;

    let tmp_zip = paths
        .cache_downloads
        .join(format!("download_{}.gosync.zip", uuid::Uuid::new_v4().simple()));
    fs::write(&tmp_zip, &bytes)?;

    let manifest: GoSyncCloudManifest = {
        let f = fs::File::open(&tmp_zip)?;
        let mut archive = zip::ZipArchive::new(f)?;
        let mut mf = archive.by_name("manifest.gosync.json")?;
        let mut raw = String::new();
        mf.read_to_string(&mut raw)?;
        serde_json::from_str(&raw)?
    };

    let settings = db.get_settings()?;
    // Preserve Mobile-safe RAM, Renderer & Resolution Scale when syncing from PC!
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

    progress.emit(
        "cloud-download",
        &format!("Restoring {}", profile.name),
        "Extracting settings, mod configs, map data & custom files...",
        30,
        100,
        false,
        None,
    );

    extract_overrides_from_zip(&tmp_zip, &profile_dir)?;
    let _ = fs::remove_file(&tmp_zip);

    if !manifest.servers.is_empty() {
        let _ = write_saved_servers(paths, &profile.slug, &manifest.servers);
    }

    let cdn_items: Vec<GoSyncCloudItem> = manifest
        .items
        .into_iter()
        .filter(|i| {
            !i.bundled_in_zip
                && i.source_project_id
                    .as_deref()
                    .map(|s| !s.is_empty())
                    .unwrap_or(false)
        })
        .collect();

    let total_cdn = cdn_items.len();
    let mut existing_filenames: HashSet<String> = HashSet::new();
    for sub in ["mods", "resourcepacks", "shaderpacks"] {
        let d = profile_dir.join(sub);
        if let Ok(entries) = fs::read_dir(&d) {
            for e in entries.flatten() {
                existing_filenames.insert(e.file_name().to_string_lossy().to_string());
            }
        }
    }

    for (idx, item) in cdn_items.into_iter().enumerate() {
        let pct = 35 + (((idx + 1) * 60) / total_cdn.max(1));
        progress.emit(
            "cloud-download",
            &format!("Restoring {}", profile.name),
            &format!("Downloading {} ({}/{})...", item.name, idx + 1, total_cdn),
            pct,
            100,
            false,
            None,
        );

        let clean_name = item
            .file_name
            .strip_suffix(".disabled")
            .unwrap_or(&item.file_name)
            .to_string();
        let disabled_name = format!("{clean_name}.disabled");

        if !existing_filenames.contains(&clean_name) && !existing_filenames.contains(&disabled_name)
        {
            if let Some(pid) = item.source_project_id.as_deref() {
                let _ = install_content_with_dependencies(
                    progress,
                    http,
                    db,
                    paths,
                    &profile,
                    &item.source,
                    pid,
                    &[],
                    item.content_type.clone(),
                    &settings.curseforge_api_key,
                    false,
                )
                .await;
            }
        }

        if !item.enabled {
            let sub = item.content_type.target_subfolder();
            if !sub.is_empty() {
                let active_path = profile_dir.join(sub).join(&clean_name);
                let target_disabled = profile_dir.join(sub).join(&disabled_name);
                if active_path.is_file() && !target_disabled.exists() {
                    let _ = fs::rename(active_path, target_disabled);
                }
            }
        }
    }

    let _ = sync_profile_disk_content(db, &profile.id, &profile_dir);
    progress.emit(
        "cloud-download",
        &format!("Restored {}", profile.name),
        "Installation synchronized from Google Drive!",
        100,
        100,
        true,
        None,
    );
    db.get_profile(&profile.id)
}

pub async fn delete_cloud_installation(
    db: &Database,
    http: &reqwest::Client,
    file_id: &str,
) -> anyhow::Result<()> {
    let token = get_valid_access_token(db, http).await?;
    let url = format!("{GOOGLE_DRIVE_FILES_API}/{file_id}");
    let resp = http.delete(&url).bearer_auth(&token).send().await?;
    if !resp.status().is_success() {
        let _ = parse_google_json_or_err(resp).await?;
        anyhow::bail!("Failed to delete cloud backup");
    }
    Ok(())
}

fn add_dir_to_zip<W: Write + std::io::Seek>(
    zip: &mut zip::ZipWriter<W>,
    src_dir: &Path,
    zip_prefix: &str,
    opts: SimpleFileOptions,
) -> anyhow::Result<()> {
    if !src_dir.is_dir() {
        return Ok(());
    }
    for entry in fs::read_dir(src_dir)?.flatten() {
        let p = entry.path();
        let name = entry.file_name().to_string_lossy().to_string();
        let low = name.to_lowercase();
        if low == "session.lock"
            || low.ends_with(".lock")
            || low.ends_with(".tmp")
            || low.ends_with(".log")
        {
            continue;
        }
        let zip_path = format!("{zip_prefix}/{name}");
        if p.is_dir() {
            if low == "cache" || low == "tmp" || low == "temp" {
                continue;
            }
            add_dir_to_zip(zip, &p, &zip_path, opts)?;
        } else if p.is_file() {
            zip.start_file(zip_path, opts)?;
            let mut f = fs::File::open(&p)?;
            std::io::copy(&mut f, zip)?;
        }
    }
    Ok(())
}

pub fn extract_overrides_from_zip(zip_path: &Path, target_dir: &Path) -> anyhow::Result<()> {
    let f = fs::File::open(zip_path)?;
    let mut archive = zip::ZipArchive::new(f)?;
    for i in 0..archive.len() {
        let mut entry = archive.by_index(i)?;
        let raw_name = entry.name().replace('\\', "/");
        let Some(rel) = raw_name.strip_prefix("overrides/") else {
            continue;
        };
        if rel.is_empty() || rel.contains("..") || rel.starts_with('/') {
            continue;
        }
        let out_path = target_dir.join(rel);
        if entry.is_dir() {
            fs::create_dir_all(&out_path)?;
        } else {
            if let Some(parent) = out_path.parent() {
                fs::create_dir_all(parent)?;
            }
            let mut out_f = fs::File::create(&out_path)?;
            std::io::copy(&mut entry, &mut out_f)?;
        }
    }
    Ok(())
}
