//! Signing in on Stremio's page, against Stremio's real services, without an account: a made-up
//! key is left under the code, as their page does with a real one.

use super::*;

#[test]
#[ignore = "asks Stremio's services"]
fn a_made_up_key_goes_all_the_way_and_is_refused() {
    let s = stremio().clone();
    let login = crate::ctx::runtime().block_on(async {
        let login = s.start_browser_login().await.unwrap();
        assert!(login.login_page.starts_with("https://www.stremio.com/login?code="));
        let r = s
            .ctx
            .http
            .post(format!("https://link.stremio.com/api/write?code={}", login.code))
            .body(r#"{"authKey":"made-up-for-a-test"}"#)
            .send()
            .await
            .unwrap();
        assert!(r.status().is_success());
        login
    });
    let begun = Instant::now();
    let r = crate::ctx::runtime().block_on(stremio().finish_browser_login(login.code));
    assert!(matches!(r, Err(CoreError::Auth { .. })), "{r:?}");
    assert!(begun.elapsed() < Duration::from_secs(20));
    assert_eq!(stremio().user(), None);
    println!("{r:?}");
}
