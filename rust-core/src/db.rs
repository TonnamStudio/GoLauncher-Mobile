use crate::auth::offline_uuid_v3;
use crate::models::{
    ContentType, GameProfile, InstalledContent, MobileLauncherSettings, ModLoaderType,
    PlayerAccount,
};
use rusqlite::{params, Connection};
use std::path::Path;
use std::sync::Mutex;

pub struct Database {
    pub conn: Mutex<Connection>,
}

impl Database {
    pub fn open(db_path: &Path, data_dir_str: &str) -> anyhow::Result<Self> {
        let conn = Connection::open(db_path)?;
        conn.execute_batch(
            "PRAGMA journal_mode = WAL;
             PRAGMA synchronous = NORMAL;
             PRAGMA foreign_keys = ON;

             CREATE TABLE IF NOT EXISTS settings (
                 key TEXT PRIMARY KEY,
                 value TEXT NOT NULL
             );

             CREATE TABLE IF NOT EXISTS profiles (
                 id TEXT PRIMARY KEY,
                 sync_uuid TEXT NOT NULL,
                 sync_revision INTEGER NOT NULL DEFAULT 1,
                 name TEXT NOT NULL,
                 slug TEXT NOT NULL UNIQUE,
                 game_version TEXT NOT NULL,
                 loader TEXT NOT NULL,
                 loader_version TEXT,
                 icon TEXT,
                 memory_mb INTEGER NOT NULL DEFAULT 3072,
                 renderer_backend TEXT NOT NULL DEFAULT 'auto',
                 resolution_scale INTEGER NOT NULL DEFAULT 85,
                 gc_mode TEXT NOT NULL DEFAULT 'auto',
                 jvm_args TEXT,
                 last_played TEXT,
                 created_at TEXT NOT NULL,
                 playtime_seconds INTEGER NOT NULL DEFAULT 0,
                 sort_order INTEGER NOT NULL DEFAULT 0
             );

             CREATE TABLE IF NOT EXISTS accounts (
                 id TEXT PRIMARY KEY,
                 username TEXT NOT NULL,
                 uuid TEXT NOT NULL,
                 account_type TEXT NOT NULL,
                 access_token TEXT,
                 refresh_token TEXT,
                 expires_at INTEGER,
                 skin_url TEXT,
                 is_active INTEGER NOT NULL DEFAULT 0
             );

             CREATE TABLE IF NOT EXISTS installed_content (
                 id TEXT PRIMARY KEY,
                 profile_id TEXT NOT NULL,
                 content_type TEXT NOT NULL,
                 name TEXT NOT NULL,
                 file_name TEXT NOT NULL,
                 version_name TEXT NOT NULL,
                 source TEXT NOT NULL,
                 source_project_id TEXT,
                 source_version_id TEXT,
                 download_url TEXT,
                 sha512 TEXT,
                 murmur2 INTEGER,
                 icon_url TEXT,
                 author TEXT,
                 modified_at TEXT,
                 enabled INTEGER NOT NULL DEFAULT 1,
                 FOREIGN KEY(profile_id) REFERENCES profiles(id) ON DELETE CASCADE
             );",
        )?;

        let db = Self {
            conn: Mutex::new(conn),
        };
        db.ensure_defaults(data_dir_str)?;
        Ok(db)
    }

    fn ensure_defaults(&self, data_dir_str: &str) -> anyhow::Result<()> {
        let conn = self.conn.lock().unwrap();
        let defaults = [
            ("default_memory_mb", "2560"),
            ("max_concurrent_downloads", "48"),
            ("default_renderer", "auto"),
            ("default_resolution_scale", "85"),
            ("kill_launcher_on_boot", "false"),
            ("pin_performance_cores", "true"),
            ("sustained_performance_mode", "true"),
            ("gyro_aim_enabled", "false"),
            ("touch_hud_opacity", "78"),
            ("touch_hud_scale", "100"),
            ("curseforge_api_key", ""),
            ("auto_install_dependencies", "true"),
            (
                "custom_jvm_args",
                "-XX:+UnlockExperimentalVMOptions -XX:+DisableExplicitGC -Dfml.earlyprogresswindow=false",
            ),
            ("gosync_device_name", "GoLauncher-Android"),
            ("gosync_lan_port", "25588"),
            ("data_dir", data_dir_str),
        ];

        for (k, v) in defaults {
            conn.execute(
                "INSERT OR IGNORE INTO settings (key, value) VALUES (?1, ?2)",
                params![k, v],
            )?;
        }

        // One-time migration for v1.0.3+: disable abrupt launcher-process kill and strip unsafe AlwaysPreTouch
        let migrated: i64 = conn.query_row(
            "SELECT COUNT(*) FROM settings WHERE key = 'v103_safe_boot_migrated'",
            [],
            |r| r.get(0),
        )?;
        if migrated == 0 {
            let _ = conn.execute(
                "UPDATE settings SET value = 'false' WHERE key = 'kill_launcher_on_boot'",
                [],
            );
            let _ = conn.execute(
                "UPDATE settings SET value = '-XX:+UnlockExperimentalVMOptions -XX:+DisableExplicitGC -Dfml.earlyprogresswindow=false' WHERE key = 'custom_jvm_args' AND value LIKE '%AlwaysPreTouch%'",
                [],
            );
            let _ = conn.execute(
                "INSERT OR REPLACE INTO settings (key, value) VALUES ('v103_safe_boot_migrated', '1')",
                [],
            );
        }

        let account_count: i64 =
            conn.query_row("SELECT COUNT(*) FROM accounts", [], |r| r.get(0))?;
        if account_count == 0 {
            let username = "Player";
            let offline_uuid = offline_uuid_v3(username);
            conn.execute(
                "INSERT INTO accounts (id, username, uuid, account_type, is_active)
                 VALUES (?1, ?2, ?3, 'offline', 1)",
                params![uuid::Uuid::new_v4().to_string(), username, offline_uuid],
            )?;
        }
        Ok(())
    }

    pub fn get_settings(&self) -> anyhow::Result<MobileLauncherSettings> {
        let conn = self.conn.lock().unwrap();
        let mut stmt = conn.prepare("SELECT key, value FROM settings")?;
        let rows = stmt.query_map([], |row| {
            Ok((row.get::<_, String>(0)?, row.get::<_, String>(1)?))
        })?;
        let mut map = std::collections::HashMap::new();
        for r in rows.flatten() {
            map.insert(r.0, r.1);
        }

        Ok(MobileLauncherSettings {
            default_memory_mb: map
                .get("default_memory_mb")
                .and_then(|v| v.parse().ok())
                .unwrap_or(3072),
            max_concurrent_downloads: map
                .get("max_concurrent_downloads")
                .and_then(|v| v.parse().ok())
                .unwrap_or(48),
            default_renderer: map
                .get("default_renderer")
                .cloned()
                .unwrap_or_else(|| "auto".into()),
            default_resolution_scale: map
                .get("default_resolution_scale")
                .and_then(|v| v.parse().ok())
                .unwrap_or(85),
            kill_launcher_on_boot: map
                .get("kill_launcher_on_boot")
                .map(|v| v != "false")
                .unwrap_or(true),
            pin_performance_cores: map
                .get("pin_performance_cores")
                .map(|v| v != "false")
                .unwrap_or(true),
            sustained_performance_mode: map
                .get("sustained_performance_mode")
                .map(|v| v != "false")
                .unwrap_or(true),
            gyro_aim_enabled: map
                .get("gyro_aim_enabled")
                .map(|v| v == "true")
                .unwrap_or(false),
            touch_hud_opacity: map
                .get("touch_hud_opacity")
                .and_then(|v| v.parse().ok())
                .unwrap_or(78),
            touch_hud_scale: map
                .get("touch_hud_scale")
                .and_then(|v| v.parse().ok())
                .unwrap_or(100),
            curseforge_api_key: map.get("curseforge_api_key").cloned().unwrap_or_default(),
            auto_install_dependencies: map
                .get("auto_install_dependencies")
                .map(|v| v != "false")
                .unwrap_or(true),
            custom_jvm_args: map.get("custom_jvm_args").cloned().unwrap_or_default(),
            gosync_device_name: map
                .get("gosync_device_name")
                .cloned()
                .unwrap_or_else(|| "GoLauncher-Android".into()),
            gosync_lan_port: map
                .get("gosync_lan_port")
                .and_then(|v| v.parse().ok())
                .unwrap_or(25588),
            data_dir: map.get("data_dir").cloned().unwrap_or_default(),
        })
    }

    pub fn save_settings(&self, s: &MobileLauncherSettings) -> anyhow::Result<()> {
        let conn = self.conn.lock().unwrap();
        let entries = [
            ("default_memory_mb", s.default_memory_mb.to_string()),
            (
                "max_concurrent_downloads",
                s.max_concurrent_downloads.to_string(),
            ),
            ("default_renderer", s.default_renderer.clone()),
            (
                "default_resolution_scale",
                s.default_resolution_scale.to_string(),
            ),
            ("kill_launcher_on_boot", s.kill_launcher_on_boot.to_string()),
            ("pin_performance_cores", s.pin_performance_cores.to_string()),
            (
                "sustained_performance_mode",
                s.sustained_performance_mode.to_string(),
            ),
            ("gyro_aim_enabled", s.gyro_aim_enabled.to_string()),
            ("touch_hud_opacity", s.touch_hud_opacity.to_string()),
            ("touch_hud_scale", s.touch_hud_scale.to_string()),
            ("curseforge_api_key", s.curseforge_api_key.clone()),
            (
                "auto_install_dependencies",
                s.auto_install_dependencies.to_string(),
            ),
            ("custom_jvm_args", s.custom_jvm_args.clone()),
            ("gosync_device_name", s.gosync_device_name.clone()),
            ("gosync_lan_port", s.gosync_lan_port.to_string()),
        ];
        for (k, v) in entries {
            conn.execute(
                "INSERT INTO settings (key, value) VALUES (?1, ?2)
                 ON CONFLICT(key) DO UPDATE SET value = excluded.value",
                params![k, v],
            )?;
        }
        Ok(())
    }

    pub fn get_raw_setting(&self, key: &str) -> Option<String> {
        let conn = self.conn.lock().unwrap();
        conn.query_row(
            "SELECT value FROM settings WHERE key = ?1",
            params![key],
            |r| r.get::<_, String>(0),
        )
        .ok()
    }

    pub fn set_raw_setting(&self, key: &str, value: &str) -> anyhow::Result<()> {
        let conn = self.conn.lock().unwrap();
        conn.execute(
            "INSERT INTO settings (key, value) VALUES (?1, ?2)
             ON CONFLICT(key) DO UPDATE SET value = excluded.value",
            params![key, value],
        )?;
        Ok(())
    }

    pub fn list_profiles(&self) -> anyhow::Result<Vec<GameProfile>> {
        let conn = self.conn.lock().unwrap();
        let mut stmt = conn.prepare(
            "SELECT p.id, p.sync_uuid, p.sync_revision, p.name, p.slug, p.game_version, p.loader,
                    p.loader_version, p.icon, p.memory_mb, p.renderer_backend, p.resolution_scale,
                    p.gc_mode, p.jvm_args, p.last_played, p.created_at,
                    COALESCE(p.playtime_seconds, 0), COALESCE(p.sort_order, 0),
                    (SELECT COUNT(*) FROM installed_content ic WHERE ic.profile_id = p.id AND ic.content_type = 'mod') as mod_count
             FROM profiles p
             ORDER BY p.sort_order ASC, COALESCE(p.last_played, p.created_at) DESC",
        )?;
        let iter = stmt.query_map([], |row| {
            let loader_str: String = row.get(6)?;
            Ok(GameProfile {
                id: row.get(0)?,
                sync_uuid: row.get(1)?,
                sync_revision: row.get::<_, i64>(2)?.max(1) as u64,
                name: row.get(3)?,
                slug: row.get(4)?,
                game_version: row.get(5)?,
                loader: ModLoaderType::from_str_lossy(&loader_str),
                loader_version: row.get(7)?,
                icon: row.get(8)?,
                memory_mb: row.get(9)?,
                renderer_backend: row.get(10)?,
                resolution_scale: row.get(11)?,
                gc_mode: row.get(12)?,
                jvm_args: row.get(13)?,
                last_played: row.get(14)?,
                created_at: row.get(15)?,
                playtime_seconds: row.get::<_, i64>(16)?.max(0) as u64,
                sort_order: row.get(17)?,
                mod_count: row.get::<_, i64>(18)? as usize,
            })
        })?;
        Ok(iter.filter_map(Result::ok).collect())
    }

    pub fn get_profile(&self, id: &str) -> anyhow::Result<GameProfile> {
        self.list_profiles()?
            .into_iter()
            .find(|p| p.id == id || p.sync_uuid == id)
            .ok_or_else(|| anyhow::anyhow!("Installation not found ({id})"))
    }

    #[allow(clippy::too_many_arguments)]
    pub fn create_profile(
        &self,
        name: &str,
        game_version: &str,
        loader: ModLoaderType,
        loader_version: Option<String>,
        icon: Option<String>,
        memory_mb: u32,
        renderer_backend: Option<String>,
        resolution_scale: Option<u32>,
        sync_uuid_override: Option<String>,
    ) -> anyhow::Result<GameProfile> {
        let id = uuid::Uuid::new_v4().to_string();
        let sync_uuid = sync_uuid_override.unwrap_or_else(|| uuid::Uuid::new_v4().to_string());
        let base_slug: String = name
            .to_lowercase()
            .chars()
            .map(|c| if c.is_ascii_alphanumeric() { c } else { '-' })
            .collect::<String>()
            .trim_matches('-')
            .to_string();
        let clean_slug = if base_slug.is_empty() {
            format!("profile-{}", &id[..8])
        } else {
            format!("{}-{}", base_slug, &id[..6])
        };
        let now = chrono::Utc::now().to_rfc3339();

        {
            let conn = self.conn.lock().unwrap();
            let min_order: i64 = conn
                .query_row("SELECT COALESCE(MIN(sort_order), 0) - 1 FROM profiles", [], |r| {
                    r.get(0)
                })
                .unwrap_or(0);
            conn.execute(
                "INSERT INTO profiles (id, sync_uuid, sync_revision, name, slug, game_version, loader, loader_version, icon, memory_mb, renderer_backend, resolution_scale, gc_mode, created_at, sort_order)
                 VALUES (?1, ?2, 1, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11, 'auto', ?12, ?13)",
                params![
                    id,
                    sync_uuid,
                    name,
                    clean_slug,
                    game_version,
                    loader.as_str(),
                    loader_version,
                    icon,
                    memory_mb,
                    renderer_backend.unwrap_or_else(|| "auto".into()),
                    resolution_scale.unwrap_or(85).clamp(50, 100),
                    now,
                    min_order
                ],
            )?;
        }
        self.get_profile(&id)
    }

    #[allow(clippy::too_many_arguments)]
    pub fn update_profile_full(
        &self,
        id: &str,
        name: &str,
        game_version: &str,
        loader: ModLoaderType,
        loader_version: Option<String>,
        icon: Option<String>,
        memory_mb: u32,
        renderer_backend: &str,
        resolution_scale: u32,
        gc_mode: &str,
        jvm_args: Option<String>,
    ) -> anyhow::Result<GameProfile> {
        {
            let conn = self.conn.lock().unwrap();
            conn.execute(
                "UPDATE profiles
                 SET name = ?1, game_version = ?2, loader = ?3, loader_version = ?4,
                     icon = COALESCE(?5, icon), memory_mb = ?6, renderer_backend = ?7,
                     resolution_scale = ?8, gc_mode = ?9, jvm_args = ?10,
                     sync_revision = sync_revision + 1
                 WHERE id = ?11",
                params![
                    name,
                    game_version,
                    loader.as_str(),
                    loader_version,
                    icon,
                    memory_mb,
                    renderer_backend,
                    resolution_scale.clamp(50, 100),
                    gc_mode,
                    jvm_args,
                    id
                ],
            )?;
        }
        self.get_profile(id)
    }

    pub fn bump_sync_revision(&self, profile_id: &str) {
        if let Ok(conn) = self.conn.lock() {
            let _ = conn.execute(
                "UPDATE profiles SET sync_revision = sync_revision + 1 WHERE id = ?1",
                params![profile_id],
            );
        }
    }

    pub fn touch_profile_last_played(&self, id: &str) -> anyhow::Result<()> {
        let conn = self.conn.lock().unwrap();
        let now = chrono::Utc::now().to_rfc3339();
        conn.execute(
            "UPDATE profiles SET last_played = ?1 WHERE id = ?2",
            params![now, id],
        )?;
        Ok(())
    }

    pub fn add_profile_playtime(&self, id: &str, elapsed_secs: u64) -> anyhow::Result<()> {
        if elapsed_secs == 0 {
            return Ok(());
        }
        let conn = self.conn.lock().unwrap();
        conn.execute(
            "UPDATE profiles SET playtime_seconds = COALESCE(playtime_seconds, 0) + ?1 WHERE id = ?2",
            params![elapsed_secs as i64, id],
        )?;
        Ok(())
    }

    pub fn reorder_profiles(&self, ordered_ids: &[String]) -> anyhow::Result<()> {
        let conn = self.conn.lock().unwrap();
        for (idx, pid) in ordered_ids.iter().enumerate() {
            conn.execute(
                "UPDATE profiles SET sort_order = ?1 WHERE id = ?2",
                params![idx as i64, pid],
            )?;
        }
        Ok(())
    }

    pub fn delete_profile(&self, id: &str) -> anyhow::Result<Option<String>> {
        let conn = self.conn.lock().unwrap();
        let slug: Option<String> = conn
            .query_row("SELECT slug FROM profiles WHERE id = ?1", params![id], |r| {
                r.get(0)
            })
            .ok();
        conn.execute("DELETE FROM profiles WHERE id = ?1", params![id])?;
        Ok(slug)
    }

    pub fn list_accounts(&self) -> anyhow::Result<Vec<PlayerAccount>> {
        let conn = self.conn.lock().unwrap();
        let mut stmt = conn.prepare(
            "SELECT id, username, uuid, account_type, access_token, refresh_token, expires_at, skin_url, is_active
             FROM accounts ORDER BY is_active DESC, username ASC",
        )?;
        let iter = stmt.query_map([], |row| {
            Ok(PlayerAccount {
                id: row.get(0)?,
                username: row.get(1)?,
                uuid: row.get(2)?,
                account_type: row.get(3)?,
                access_token: row.get(4)?,
                refresh_token: row.get(5)?,
                expires_at: row.get(6)?,
                skin_url: row.get(7)?,
                is_active: row.get::<_, i64>(8)? != 0,
            })
        })?;
        Ok(iter.filter_map(Result::ok).collect())
    }

    pub fn upsert_account(&self, acc: &PlayerAccount) -> anyhow::Result<()> {
        let conn = self.conn.lock().unwrap();
        if acc.is_active {
            conn.execute("UPDATE accounts SET is_active = 0", [])?;
        }
        conn.execute(
            "INSERT INTO accounts (id, username, uuid, account_type, access_token, refresh_token, expires_at, skin_url, is_active)
             VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9)
             ON CONFLICT(id) DO UPDATE SET
               username = excluded.username,
               uuid = excluded.uuid,
               access_token = excluded.access_token,
               refresh_token = excluded.refresh_token,
               expires_at = excluded.expires_at,
               skin_url = excluded.skin_url,
               is_active = excluded.is_active",
            params![
                acc.id,
                acc.username,
                acc.uuid,
                acc.account_type,
                acc.access_token,
                acc.refresh_token,
                acc.expires_at,
                acc.skin_url,
                if acc.is_active { 1 } else { 0 }
            ],
        )?;
        Ok(())
    }

    pub fn set_active_account(&self, id: &str) -> anyhow::Result<()> {
        let conn = self.conn.lock().unwrap();
        conn.execute("UPDATE accounts SET is_active = 0", [])?;
        conn.execute("UPDATE accounts SET is_active = 1 WHERE id = ?1", params![id])?;
        Ok(())
    }

    pub fn delete_account(&self, id: &str) -> anyhow::Result<()> {
        let conn = self.conn.lock().unwrap();
        conn.execute("DELETE FROM accounts WHERE id = ?1", params![id])?;
        Ok(())
    }

    pub fn list_installed_content(&self, profile_id: &str) -> anyhow::Result<Vec<InstalledContent>> {
        let conn = self.conn.lock().unwrap();
        let mut stmt = conn.prepare(
            "SELECT id, profile_id, content_type, name, file_name, version_name, source,
                    source_project_id, source_version_id, download_url, sha512, murmur2, icon_url, author, modified_at, enabled
             FROM installed_content
             WHERE profile_id = ?1
             ORDER BY name COLLATE NOCASE ASC",
        )?;
        let iter = stmt.query_map(params![profile_id], |row| {
            let ct: String = row.get(2)?;
            Ok(InstalledContent {
                id: row.get(0)?,
                profile_id: row.get(1)?,
                content_type: ContentType::from_str_lossy(&ct),
                name: row.get(3)?,
                file_name: row.get(4)?,
                version_name: row.get(5)?,
                source: row.get(6)?,
                source_project_id: row.get(7)?,
                source_version_id: row.get(8)?,
                download_url: row.get(9)?,
                sha512: row.get(10)?,
                murmur2: row.get::<_, Option<i64>>(11)?.map(|v| v as u32),
                icon_url: row.get(12)?,
                author: row.get(13)?,
                modified_at: row.get(14)?,
                enabled: row.get::<_, i64>(15)? != 0,
                has_update: false,
                latest_version_id: None,
                latest_version_name: None,
                latest_source: None,
            })
        })?;
        Ok(iter.filter_map(Result::ok).collect())
    }

    pub fn upsert_installed_content(&self, item: &InstalledContent) -> anyhow::Result<()> {
        {
            let conn = self.conn.lock().unwrap();
            if let Some(pid) = &item.source_project_id {
                conn.execute(
                    "DELETE FROM installed_content WHERE profile_id = ?1 AND source = ?2 AND source_project_id = ?3",
                    params![item.profile_id, item.source, pid],
                )?;
            }
            conn.execute(
                "DELETE FROM installed_content WHERE profile_id = ?1 AND file_name = ?2",
                params![item.profile_id, item.file_name],
            )?;

            conn.execute(
                "INSERT INTO installed_content
                 (id, profile_id, content_type, name, file_name, version_name, source, source_project_id, source_version_id, download_url, sha512, murmur2, icon_url, author, modified_at, enabled)
                 VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11, ?12, ?13, ?14, ?15, ?16)",
                params![
                    item.id,
                    item.profile_id,
                    item.content_type.as_str(),
                    item.name,
                    item.file_name,
                    item.version_name,
                    item.source,
                    item.source_project_id,
                    item.source_version_id,
                    item.download_url,
                    item.sha512,
                    item.murmur2.map(|v| v as i64),
                    item.icon_url,
                    item.author,
                    item.modified_at,
                    if item.enabled { 1 } else { 0 }
                ],
            )?;
        }
        self.bump_sync_revision(&item.profile_id);
        Ok(())
    }

    pub fn update_installed_enabled(
        &self,
        profile_id: &str,
        id: &str,
        file_name: &str,
        enabled: bool,
    ) -> anyhow::Result<()> {
        {
            let conn = self.conn.lock().unwrap();
            conn.execute(
                "UPDATE installed_content SET file_name = ?1, enabled = ?2 WHERE id = ?3",
                params![file_name, if enabled { 1 } else { 0 }, id],
            )?;
        }
        self.bump_sync_revision(profile_id);
        Ok(())
    }

    pub fn delete_installed_content(&self, profile_id: &str, id: &str) -> anyhow::Result<()> {
        {
            let conn = self.conn.lock().unwrap();
            conn.execute("DELETE FROM installed_content WHERE id = ?1", params![id])?;
        }
        self.bump_sync_revision(profile_id);
        Ok(())
    }
}
