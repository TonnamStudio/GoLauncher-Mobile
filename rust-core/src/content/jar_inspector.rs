use base64::{engine::general_purpose::STANDARD as BASE64, Engine as _};
use chrono::{DateTime, Local};
use serde_json::Value;
use std::fs;
use std::io::Read;
use std::path::Path;

#[derive(Debug, Clone, Default)]
pub struct ExtractedJarMetadata {
    pub name: Option<String>,
    pub version: Option<String>,
    pub author: Option<String>,
    pub icon_data_url: Option<String>,
}

/// Detects image MIME type from magic bytes and encodes to a `data:image/...;base64,...` URI.
pub fn image_bytes_to_data_url(bytes: &[u8]) -> Option<String> {
    if bytes.len() < 8 || bytes.len() > 4 * 1024 * 1024 {
        return None;
    }
    let mime = if bytes.starts_with(&[0x89, b'P', b'N', b'G', 0x0D, 0x0A, 0x1A, 0x0A]) {
        "image/png"
    } else if bytes.starts_with(&[0xFF, 0xD8, 0xFF]) {
        "image/jpeg"
    } else if bytes.starts_with(b"GIF87a") || bytes.starts_with(b"GIF89a") {
        "image/gif"
    } else if bytes.len() >= 12 && &bytes[0..4] == b"RIFF" && &bytes[8..12] == b"WEBP" {
        "image/webp"
    } else if bytes.starts_with(&[0x00, 0x00, 0x01, 0x00]) {
        "image/x-icon"
    } else if bytes.starts_with(b"<svg") || bytes.starts_with(b"<?xml") {
        "image/svg+xml"
    } else {
        return None;
    };

    Some(format!("data:{mime};base64,{}", BASE64.encode(bytes)))
}

pub fn image_file_to_data_url(path: &Path) -> Option<String> {
    let bytes = fs::read(path).ok()?;
    image_bytes_to_data_url(&bytes)
}

/// Formats a file's last-modified timestamp in Prism Launcher style (e.g. `6/7/26 5:08 PM`).
pub fn format_file_modified(path: &Path) -> Option<String> {
    let modified = fs::metadata(path).ok()?.modified().ok()?;
    let dt: DateTime<Local> = modified.into();
    // Format month/day without leading zeros like Prism: e.g. 6/7/26 5:08 PM
    Some(
        dt.format("%m/%d/%y %I:%M %p")
            .to_string()
            .trim_start_matches('0')
            .replace("/0", "/")
            .replace(" 0", " "),
    )
}

/// Inspects a `.jar` or `.zip` archive to extract its embedded mod/pack display name, version, author, and icon!
pub fn inspect_jar_or_pack(path: &Path) -> ExtractedJarMetadata {
    let Ok(file) = fs::File::open(path) else {
        return ExtractedJarMetadata::default();
    };
    let Ok(mut zip) = zip::ZipArchive::new(file) else {
        return ExtractedJarMetadata::default();
    };

    let mut meta = ExtractedJarMetadata::default();
    let mut icon_internal_path: Option<String> = None;

    // 1. Try Fabric: `fabric.mod.json`
    if let Some(raw) = read_zip_text(&mut zip, "fabric.mod.json") {
        if let Some(val) = parse_lenient_json(&raw) {
            meta.name = val
                .get("name")
                .and_then(|v| v.as_str())
                .filter(|s| !s.trim().is_empty())
                .map(|s| s.trim().to_string());
            meta.version = val
                .get("version")
                .and_then(|v| v.as_str())
                .filter(|s| !s.trim().is_empty())
                .map(|s| s.trim().to_string());
            meta.author = extract_json_author(val.get("authors"));
            icon_internal_path = extract_json_icon_path(val.get("icon"));
        }
    }

    // 2. Try Quilt: `quilt.mod.json`
    if meta.name.is_none() {
        if let Some(raw) = read_zip_text(&mut zip, "quilt.mod.json") {
            if let Some(val) = parse_lenient_json(&raw) {
                meta.name = val
                    .pointer("/quilt_loader/metadata/name")
                    .and_then(|v| v.as_str())
                    .map(|s| s.trim().to_string());
                meta.version = val
                    .pointer("/quilt_loader/version")
                    .and_then(|v| v.as_str())
                    .map(|s| s.trim().to_string());
                if icon_internal_path.is_none() {
                    icon_internal_path =
                        extract_json_icon_path(val.pointer("/quilt_loader/metadata/icon"));
                }
            }
        }
    }

    // 3. Try NeoForge / Modern Forge: `META-INF/neoforge.mods.toml` or `META-INF/mods.toml`
    if meta.name.is_none() {
        let toml_raw = read_zip_text(&mut zip, "META-INF/neoforge.mods.toml")
            .or_else(|| read_zip_text(&mut zip, "META-INF/mods.toml"));
        if let Some(raw) = toml_raw {
            let (d_name, d_ver, d_logo, d_auth) = parse_mods_toml_simple(&raw);
            if meta.name.is_none() {
                meta.name = d_name;
            }
            if meta.version.is_none() {
                meta.version = d_ver;
            }
            if meta.author.is_none() {
                meta.author = d_auth;
            }
            if icon_internal_path.is_none() {
                icon_internal_path = d_logo;
            }

            // Resolve `${file.jarVersion}` from META-INF/MANIFEST.MF
            if meta.version.as_deref() == Some("${file.jarVersion}") {
                meta.version = read_manifest_impl_version(&mut zip);
            }
        }
    }

    // 4. Try Legacy Forge: `mcmod.info`
    if meta.name.is_none() {
        if let Some(raw) = read_zip_text(&mut zip, "mcmod.info") {
            if let Some(val) = parse_lenient_json(&raw) {
                let first = val
                    .as_array()
                    .and_then(|a| a.first())
                    .or_else(|| val.get("modList").and_then(|m| m.as_array()).and_then(|a| a.first()));
                if let Some(obj) = first {
                    meta.name = obj
                        .get("name")
                        .and_then(|v| v.as_str())
                        .map(|s| s.trim().to_string());
                    meta.version = obj
                        .get("version")
                        .and_then(|v| v.as_str())
                        .map(|s| s.trim().to_string());
                    if icon_internal_path.is_none() {
                        icon_internal_path = obj
                            .get("logoFile")
                            .and_then(|v| v.as_str())
                            .map(|s| s.trim().to_string());
                    }
                }
            }
        }
    }

    // 5. Extract icon bytes from archive
    if let Some(ref icon_rel) = icon_internal_path {
        let clean = icon_rel.trim_start_matches('/');
        if let Some(bytes) = read_zip_bytes(&mut zip, clean) {
            meta.icon_data_url = image_bytes_to_data_url(&bytes);
        }
    }

    // 6. Fallback icon check: `pack.png` (Resource Packs / Shaders / some Mods) or `assets/*/icon.png` or `icon.png`
    if meta.icon_data_url.is_none() {
        for candidate in ["pack.png", "icon.png", "logo.png"] {
            if let Some(bytes) = read_zip_bytes(&mut zip, candidate) {
                if let Some(url) = image_bytes_to_data_url(&bytes) {
                    meta.icon_data_url = Some(url);
                    break;
                }
            }
        }
    }

    if meta.icon_data_url.is_none() {
        let mut found_entry_name = None;
        for i in 0..zip.len().min(250) {
            if let Ok(entry) = zip.by_index(i) {
                let n = entry.name();
                if (n.starts_with("assets/") && (n.ends_with("/icon.png") || n.ends_with("/logo.png")))
                    || n.ends_with("icon.png")
                {
                    found_entry_name = Some(n.to_string());
                    break;
                }
            }
        }
        if let Some(ename) = found_entry_name {
            if let Some(bytes) = read_zip_bytes(&mut zip, &ename) {
                meta.icon_data_url = image_bytes_to_data_url(&bytes);
            }
        }
    }

    meta
}

fn read_zip_text(zip: &mut zip::ZipArchive<fs::File>, name: &str) -> Option<String> {
    let mut entry = zip.by_name(name).ok()?;
    let mut buf = Vec::new();
    entry.read_to_end(&mut buf).ok()?;
    Some(String::from_utf8_lossy(&buf).to_string())
}

fn read_zip_bytes(zip: &mut zip::ZipArchive<fs::File>, name: &str) -> Option<Vec<u8>> {
    let mut entry = zip.by_name(name).ok()?;
    if entry.size() > 2 * 1024 * 1024 {
        return None;
    }
    let mut buf = Vec::with_capacity(entry.size() as usize);
    entry.read_to_end(&mut buf).ok()?;
    Some(buf)
}

fn parse_lenient_json(raw: &str) -> Option<Value> {
    if let Ok(v) = serde_json::from_str::<Value>(raw) {
        return Some(v);
    }
    // Some fabric.mod.json files contain raw unescaped newline/tab inside description strings
    let sanitized: String = raw
        .chars()
        .map(|c| if c == '\n' || c == '\r' || c == '\t' { ' ' } else { c })
        .collect();
    serde_json::from_str::<Value>(&sanitized).ok()
}

fn extract_json_icon_path(val: Option<&Value>) -> Option<String> {
    let v = val?;
    if let Some(s) = v.as_str() {
        if !s.trim().is_empty() {
            return Some(s.trim().to_string());
        }
    }
    if let Some(obj) = v.as_object() {
        // Prefer 128 or 64 or highest resolution entry
        for key in ["128", "64", "256", "32"] {
            if let Some(s) = obj.get(key).and_then(|x| x.as_str()) {
                return Some(s.trim().to_string());
            }
        }
        if let Some((_, first_v)) = obj.iter().next() {
            if let Some(s) = first_v.as_str() {
                return Some(s.trim().to_string());
            }
        }
    }
    None
}

fn extract_json_author(val: Option<&Value>) -> Option<String> {
    let arr = val?.as_array()?;
    let first = arr.first()?;
    if let Some(s) = first.as_str() {
        return Some(s.to_string());
    }
    first
        .get("name")
        .and_then(|v| v.as_str())
        .map(|s| s.to_string())
}

fn parse_mods_toml_simple(
    raw: &str,
) -> (Option<String>, Option<String>, Option<String>, Option<String>) {
    let mut display_name = None;
    let mut version = None;
    let mut logo_file = None;
    let mut authors = None;
    let mut in_mods_section = false;

    for line in raw.lines() {
        let trimmed = line.trim();
        if trimmed.starts_with('#') || trimmed.is_empty() {
            continue;
        }
        if trimmed.starts_with("[[mods]]") {
            if in_mods_section && display_name.is_some() {
                break; // Already parsed first [[mods]] block
            }
            in_mods_section = true;
            continue;
        }
        if let Some((k, v)) = trimmed.split_once('=') {
            let key = k.trim();
            let val = v
                .split('#')
                .next()
                .unwrap_or(v)
                .trim()
                .trim_matches('"')
                .trim_matches('\'');
            if val.is_empty() {
                continue;
            }
            match key {
                "displayName" if display_name.is_none() => display_name = Some(val.to_string()),
                "version" if version.is_none() => version = Some(val.to_string()),
                "logoFile" if logo_file.is_none() => logo_file = Some(val.to_string()),
                "authors" if authors.is_none() => authors = Some(val.to_string()),
                _ => {}
            }
        }
    }

    (display_name, version, logo_file, authors)
}

fn read_manifest_impl_version(zip: &mut zip::ZipArchive<fs::File>) -> Option<String> {
    let mf = read_zip_text(zip, "META-INF/MANIFEST.MF")?;
    for line in mf.lines() {
        if let Some(rest) = line.strip_prefix("Implementation-Version:") {
            let v = rest.trim();
            if !v.is_empty() {
                return Some(v.to_string());
            }
        }
    }
    None
}
