use crate::models::PlayerAccount;
use md5::{Digest, Md5};
use serde::Deserialize;
use serde_json::json;

pub const MINECRAFT_DESKTOP_CLIENT_ID: &str = "00000000402b5328";
pub const LIVE_AUTHORIZE_URL: &str = "https://login.live.com/oauth20_authorize.srf";
pub const LIVE_TOKEN_URL: &str = "https://login.live.com/oauth20_token.srf";
pub const LIVE_REDIRECT_URI: &str = "https://login.live.com/oauth20_desktop.srf";
pub const LIVE_XBOX_SCOPE: &str = "service::user.auth.xboxlive.com::MBI_SSL";

#[derive(Deserialize)]
struct MsTokenResponse {
    access_token: String,
    refresh_token: Option<String>,
    expires_in: i64,
}

#[derive(Deserialize)]
struct XboxAuthResponse {
    #[serde(rename = "Token")]
    token: String,
    #[serde(rename = "DisplayClaims")]
    display_claims: serde_json::Value,
}

#[derive(Deserialize)]
struct McLoginResponse {
    access_token: String,
    expires_in: i64,
}

#[derive(Deserialize)]
struct McProfileSkin {
    url: String,
    state: Option<String>,
}

#[derive(Deserialize)]
struct McProfileResponse {
    id: String,
    name: String,
    skins: Option<Vec<McProfileSkin>>,
}

pub fn offline_uuid_v3(username: &str) -> String {
    let mut hasher = Md5::new();
    hasher.update(format!("OfflinePlayer:{username}").as_bytes());
    let mut bytes: [u8; 16] = hasher.finalize().into();
    bytes[6] = (bytes[6] & 0x0f) | 0x30;
    bytes[8] = (bytes[8] & 0x3f) | 0x80;
    uuid::Uuid::from_bytes(bytes).to_string()
}

pub fn create_offline_account(username: &str) -> anyhow::Result<PlayerAccount> {
    let clean = username.trim();
    if clean.len() < 3 || clean.len() > 16 {
        anyhow::bail!("Username must be 3–16 characters.");
    }
    if !clean.chars().all(|c| c.is_ascii_alphanumeric() || c == '_') {
        anyhow::bail!("Username may only contain letters, numbers, and underscores (_).");
    }
    let uuid = offline_uuid_v3(clean);
    Ok(PlayerAccount {
        id: format!("offline-{}", clean.to_lowercase()),
        username: clean.to_string(),
        uuid,
        account_type: "offline".to_string(),
        access_token: Some("0".to_string()),
        refresh_token: None,
        expires_at: None,
        skin_url: None,
        is_active: true,
    })
}

pub fn build_desktop_authorize_url() -> String {
    format!(
        "{LIVE_AUTHORIZE_URL}?client_id={MINECRAFT_DESKTOP_CLIENT_ID}&response_type=code&scope={}&redirect_uri={}&prompt=select_account",
        urlencoding::encode(LIVE_XBOX_SCOPE),
        urlencoding::encode(LIVE_REDIRECT_URI)
    )
}

pub async fn login_microsoft_from_redirect_url(
    client: &reqwest::Client,
    redirect_url_or_code: &str,
) -> anyhow::Result<PlayerAccount> {
    let trimmed = redirect_url_or_code.trim();
    if trimmed.is_empty() {
        anyhow::bail!("Empty Microsoft redirect URL or authorization code.");
    }
    let code = if let Some((_, query)) = trimmed.split_once('?') {
        query
            .split('&')
            .find_map(|pair| {
                let (k, v) = pair.split_once('=')?;
                if k == "code" {
                    Some(urlencoding::decode(v).ok()?.into_owned())
                } else {
                    None
                }
            })
            .ok_or_else(|| anyhow::anyhow!("No `code=` parameter found in Microsoft redirect URL."))?
    } else {
        trimmed.to_string()
    };

    let resp = client
        .post(LIVE_TOKEN_URL)
        .form(&[
            ("client_id", MINECRAFT_DESKTOP_CLIENT_ID),
            ("code", code.as_str()),
            ("grant_type", "authorization_code"),
            ("redirect_uri", LIVE_REDIRECT_URI),
            ("scope", LIVE_XBOX_SCOPE),
        ])
        .send()
        .await?
        .error_for_status()?;
    let ms_tok: MsTokenResponse = resp.json().await?;
    exchange_ms_token_to_minecraft(client, &ms_tok, false).await
}

pub async fn refresh_microsoft_account(
    client: &reqwest::Client,
    account: &PlayerAccount,
) -> anyhow::Result<PlayerAccount> {
    let Some(ref refresh_tok) = account.refresh_token else {
        anyhow::bail!("No Microsoft refresh token saved.");
    };
    let resp = client
        .post(LIVE_TOKEN_URL)
        .form(&[
            ("client_id", MINECRAFT_DESKTOP_CLIENT_ID),
            ("refresh_token", refresh_tok.as_str()),
            ("grant_type", "refresh_token"),
            ("scope", LIVE_XBOX_SCOPE),
        ])
        .send()
        .await?
        .error_for_status()?;
    let ms_tok: MsTokenResponse = resp.json().await?;
    exchange_ms_token_to_minecraft(client, &ms_tok, false).await
}

async fn exchange_ms_token_to_minecraft(
    client: &reqwest::Client,
    ms_tok: &MsTokenResponse,
    use_d_ticket: bool,
) -> anyhow::Result<PlayerAccount> {
    let rps_ticket = if use_d_ticket {
        format!("d={}", ms_tok.access_token)
    } else {
        ms_tok.access_token.clone()
    };

    let xbl_resp: XboxAuthResponse = client
        .post("https://user.auth.xboxlive.com/user/authenticate")
        .json(&json!({
            "Properties": {
                "AuthMethod": "RPS",
                "SiteName": "user.auth.xboxlive.com",
                "RpsTicket": rps_ticket
            },
            "RelyingParty": "http://auth.xboxlive.com",
            "TokenType": "JWT"
        }))
        .send()
        .await?
        .error_for_status()?
        .json()
        .await?;

    let uhs = xbl_resp
        .display_claims
        .pointer("/xui/0/uhs")
        .and_then(|v| v.as_str())
        .ok_or_else(|| anyhow::anyhow!("Xbox Live uhs claim missing"))?
        .to_string();

    let xsts_resp: XboxAuthResponse = client
        .post("https://xsts.auth.xboxlive.com/xsts/authorize")
        .json(&json!({
            "Properties": {
                "SandboxId": "RETAIL",
                "UserTokens": [xbl_resp.token]
            },
            "RelyingParty": "rp://api.minecraftservices.com/",
            "TokenType": "JWT"
        }))
        .send()
        .await?
        .error_for_status()?
        .json()
        .await?;

    let mc_login: McLoginResponse = client
        .post("https://api.minecraftservices.com/authentication/login_with_xbox")
        .json(&json!({
            "identityToken": format!("XBL3.0 x={};{}", uhs, xsts_resp.token)
        }))
        .send()
        .await?
        .error_for_status()?
        .json()
        .await?;

    let mc_prof: McProfileResponse = client
        .get("https://api.minecraftservices.com/minecraft/profile")
        .bearer_auth(&mc_login.access_token)
        .send()
        .await?
        .error_for_status()?
        .json()
        .await
        .map_err(|_| anyhow::anyhow!("This Microsoft account does not own Minecraft: Java Edition."))?;

    let skin_url = mc_prof.skins.and_then(|skins| {
        skins
            .into_iter()
            .find(|s| s.state.as_deref() == Some("ACTIVE"))
            .map(|s| s.url)
    });

    let formatted_uuid = if mc_prof.id.len() == 32 {
        format!(
            "{}-{}-{}-{}-{}",
            &mc_prof.id[0..8],
            &mc_prof.id[8..12],
            &mc_prof.id[12..16],
            &mc_prof.id[16..20],
            &mc_prof.id[20..32]
        )
    } else {
        mc_prof.id.clone()
    };

    let expires_at = chrono::Utc::now().timestamp() + mc_login.expires_in.min(ms_tok.expires_in);
    Ok(PlayerAccount {
        id: format!("msa-{formatted_uuid}"),
        username: mc_prof.name,
        uuid: formatted_uuid,
        account_type: "microsoft".to_string(),
        access_token: Some(mc_login.access_token),
        refresh_token: ms_tok.refresh_token.clone(),
        expires_at: Some(expires_at),
        skin_url,
        is_active: true,
    })
}
