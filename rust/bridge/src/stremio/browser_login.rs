//! Signing in on Stremio's own page: for accounts made with Facebook or Apple, which have no
//! password, and for whoever does not want to type theirs into an app.
//!
//! Stremio's link service gives a short code. The user signs in at `/login?code=...` (or makes an
//! account at `/register?code=...`), and Stremio's page then leaves the account's key under that
//! code, where this asks for it. The same way as Stremio's own apps on a TV; the app sees no
//! password. The code is as good as the key while it is in use: it is never logged.

use std::future::Future;
use std::time::Duration;

use stremio_core::runtime::EnvError;
use stremio_core::types::api::{fetch_api, APIResult, AuthRequest, LinkAuthKey, LinkCodeResponse, LinkDataResponse, LinkRequest};
use tokio::time::Instant;

use super::env::AppEnv;
use super::{env_reason, Stremio};
use crate::types::*;

const PAGE: &str = "https://www.stremio.com";
/// Between two questions whether the user is done.
const ASK_EVERY: Duration = Duration::from_secs(2);
/// One question. Short: a request that was under way when the phone put the app to sleep (the
/// user is in the browser) must not hold up the ones after it.
const ASK_TIMEOUT: Duration = Duration::from_secs(8);
/// The user gave up, or closed the page. Stremio does not say when a code runs out.
const LIMIT: Duration = Duration::from_secs(15 * 60);

/// Codes are letters and digits: nothing else gets into an address.
fn is_code(code: &str) -> bool {
    (1..=64).contains(&code.len()) && code.bytes().all(|b| b.is_ascii_alphanumeric())
}

fn gone() -> CoreError {
    CoreError::not_found("The sign-in was not finished in time. Try again.")
}

/// Asks until there is a key. "Not yet", "no such code" and "run out" are one answer of Stremio's;
/// no network is no reason to give up (the phone may cut the app off while it is in the back).
async fn wait_for_key<F: Future<Output = Result<APIResult<LinkDataResponse>, EnvError>>>(until: Instant, mut ask: impl FnMut() -> F) -> CoreResult<String> {
    loop {
        if let Ok(Ok(APIResult::Ok(LinkDataResponse::AuthKey(LinkAuthKey { auth_key })))) = tokio::time::timeout(ASK_TIMEOUT, ask()).await {
            if !auth_key.is_empty() {
                return Ok(auth_key);
            }
        }
        if Instant::now() + ASK_EVERY >= until {
            return Err(gone());
        }
        tokio::time::sleep(ASK_EVERY).await;
    }
}

/// Signs in with the key. The user is done with the page: a network that is just coming back does
/// not send them there again.
async fn sign_in<F: Future<Output = CoreResult<User>>>(until: Instant, mut attempt: impl FnMut() -> F) -> CoreResult<User> {
    loop {
        match attempt().await {
            Err(CoreError::Network { .. }) if Instant::now() + ASK_EVERY < until => tokio::time::sleep(ASK_EVERY).await,
            r => return r,
        }
    }
}

impl Stremio {
    pub async fn start_browser_login(&self) -> CoreResult<BrowserLogin> {
        let answer = fetch_api::<AppEnv, _, _, LinkCodeResponse>(&LinkRequest::Create)
            .await
            .map_err(|e| CoreError::network(format!("Cannot reach Stremio: {}", env_reason(&e))))?;
        match answer {
            APIResult::Ok(LinkCodeResponse { code, .. }) if is_code(&code) => Ok(BrowserLogin {
                login_page: format!("{PAGE}/login?code={code}"),
                register_page: format!("{PAGE}/register?code={code}"),
                code,
            }),
            _ => Err(CoreError::network("Stremio cannot start the sign-in just now. Try again.")),
        }
    }

    pub async fn finish_browser_login(&self, code: String) -> CoreResult<User> {
        if !is_code(&code) {
            return Err(gone());
        }
        let until = Instant::now() + LIMIT;
        let request = LinkRequest::Read { code };
        let key = wait_for_key(until, || fetch_api::<AppEnv, _, _, LinkDataResponse>(&request)).await?;
        sign_in(until, || self.authenticate(AuthRequest::LoginWithToken { token: key.clone() })).await
    }
}

#[cfg(test)]
mod tests {
    use std::sync::atomic::{AtomicUsize, Ordering};

    use stremio_core::types::api::APIError;

    use super::*;

    fn not_yet() -> Result<APIResult<LinkDataResponse>, EnvError> {
        Ok(APIResult::Err(APIError { message: "Invalid or expired token".into(), code: 101 }))
    }

    fn user() -> User {
        User { id: "u".into(), email: "a@example.org".into(), avatar: None }
    }

    #[tokio::test(start_paused = true)]
    async fn asks_until_there_is_a_key() {
        let asked = AtomicUsize::new(0);
        let begun = Instant::now();
        let key = wait_for_key(begun + LIMIT, || {
            let n = asked.fetch_add(1, Ordering::Relaxed);
            async move {
                match n {
                    // The phone put the app to sleep in the middle of a request.
                    0 => std::future::pending().await,
                    1 => Err(EnvError::Fetch("cannot connect to the server".into())),
                    2 => Ok(serde_json::from_str(r#"{"result":{"authKey":"","success":true}}"#).unwrap()),
                    3..=5 => not_yet(),
                    // As Stremio's service answers.
                    _ => Ok(serde_json::from_str(r#"{"result":{"authKey":"made-up","success":true}}"#).unwrap()),
                }
            }
        })
        .await;
        assert_eq!(key.unwrap(), "made-up");
        assert_eq!(asked.load(Ordering::Relaxed), 7);
        assert_eq!(begun.elapsed(), ASK_TIMEOUT + 6 * ASK_EVERY);
    }

    #[tokio::test(start_paused = true)]
    async fn gives_up_in_the_end() {
        let begun = Instant::now();
        let r = wait_for_key(begun + LIMIT, || async { not_yet() }).await;
        assert!(matches!(r, Err(CoreError::NotFound { .. })), "{r:?}");
        assert!(begun.elapsed() <= LIMIT && begun.elapsed() > LIMIT - 2 * ASK_EVERY);
    }

    #[tokio::test(start_paused = true)]
    async fn a_short_loss_of_network_does_not_lose_the_sign_in() {
        let tries = AtomicUsize::new(0);
        let until = Instant::now() + LIMIT;
        let r = sign_in(until, || {
            let n = tries.fetch_add(1, Ordering::Relaxed);
            async move { if n < 2 { Err(CoreError::network("gone")) } else { Ok(user()) } }
        })
        .await;
        assert_eq!(r.unwrap(), user());
        // A key that Stremio refuses is refused at once.
        let r = sign_in(until, || async { Err(CoreError::auth("Session does not exist")) }).await;
        assert!(matches!(r, Err(CoreError::Auth { .. })));
    }

    #[test]
    fn codes() {
        assert!(is_code("3H7C") && !is_code("") && !is_code("a&b=1") && !is_code("a/../b") && !is_code(&"a".repeat(65)));
        let login = BrowserLogin { code: "3H7C".into(), login_page: "https://x/3H7C".into(), register_page: "https://x/3H7C".into() };
        assert!(!format!("{login:?}").contains("3H7C"));
    }
}
