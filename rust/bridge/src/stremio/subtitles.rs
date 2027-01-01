//! What the installed addons have as subtitles for a video. Each addon is asked by itself: one that needs long (it unpacks
//! archives first, or its server has to wake up) takes nothing from the others, and its files come when they come.

use stremio_core::constants::{VIDEO_FILENAME_EXTRA_PROP, VIDEO_SIZE_EXTRA_PROP};
use stremio_core::types::addon::ResourceRequest;

use super::*;

/// An addon that did not answer is asked once more after this.
const AGAIN_AFTER: Duration = Duration::from_secs(if cfg!(test) { 0 } else { 2 });
/// For a download, all addons together. The video does not wait for it.
const ALL_TIMEOUT: Duration = Duration::from_secs(45);
/// A longer one is no file name.
const FILENAME_MAX: usize = 512;

impl Stremio {
    /// The addons that can have subtitles for this video, by their addresses, in addon order. No network.
    pub fn subtitle_addons(&self, kind: &str, video_id: &str) -> Vec<String> {
        self.subtitle_plan(kind, video_id).into_iter().map(|(_, request)| request.base.to_string()).collect()
    }

    fn subtitle_plan(&self, kind: &str, video_id: &str) -> Vec<(String, ResourceRequest)> {
        let addons = self.askable();
        let plan = AggrRequest::AllOfResource(ResourcePath::without_extra(SUBTITLES_RESOURCE_NAME, kind, video_id)).plan(&addons);
        plan.into_iter().map(|(addon, request)| (addons::addon_name(addon), request)).collect()
    }

    /// What one of the `subtitle_addons` has. `stream`: what is played or loaded, as far as that is known. Subtitles are an
    /// extra and the video plays without them, so this never fails.
    pub async fn subtitles_of(&self, addon_url: &str, kind: &str, video_id: &str, stream: Option<&StreamItem>) -> Vec<SubtitleTrack> {
        let plan = self.subtitle_plan(kind, video_id);
        match plan.into_iter().enumerate().find(|(_, (_, request))| request.base.as_str() == addon_url) {
            Some((place, (name, request))) => ask(place, &name, request, &details(stream)).await,
            None => Vec::new(),
        }
    }

    /// What all of them have, in addon order.
    pub async fn subtitles(&self, kind: &str, video_id: &str, stream: Option<&StreamItem>) -> Vec<SubtitleTrack> {
        let details = details(stream);
        let plan = self.subtitle_plan(kind, video_id).into_iter().enumerate();
        let asks = plan.map(|(place, (name, request))| ask(place, &name, request, &details));
        answered_within(asks, ALL_TIMEOUT).await.into_iter().flatten().flatten().collect()
    }
}

fn ask<'a>(place: usize, name: &str, request: ResourceRequest, details: &'a [ExtraValue]) -> impl std::future::Future<Output = Vec<SubtitleTrack>> + Send + 'a {
    let name = name.to_owned();
    async move {
        // (The second time without the details: a simple addon has only one page for each video.)
        for (again, extra) in [(false, details), (true, &[])] {
            if again {
                tokio::time::sleep(AGAIN_AFTER).await;
            }
            let path = ResourcePath { extra: extra.to_vec(), ..request.path.clone() };
            if let Ok(ResourceResponse::Subtitles { subtitles }) = resource(&request.base, &path, STREAM_TIMEOUT).await {
                return map::subtitle_tracks(&subtitles, &format!("a{place}"), &name);
            }
        }
        Vec::new()
    }
}

/// The name and the size of the file, as Stremio sends them: by these an addon finds the subtitles that were made for it.
fn details(stream: Option<&StreamItem>) -> Vec<ExtraValue> {
    let Some(stream) = stream else { return Vec::new() };
    let named = stream.filename.clone().or_else(|| match &stream.source {
        StreamSource::Url { url } => file_in(url),
        _ => None,
    });
    let extra = |name: &str, value: String| ExtraValue { name: name.to_owned(), value };
    let filename = named.filter(|n| n.len() <= FILENAME_MAX).map(|n| extra(&VIDEO_FILENAME_EXTRA_PROP.name, n));
    let size = stream.size_bytes.filter(|s| *s > 0).map(|s| extra(&VIDEO_SIZE_EXTRA_PROP.name, s.to_string()));
    filename.into_iter().chain(size).collect()
}

/// The file at the end of a link, if that is a video. (Another end can be a key.)
fn file_in(url: &str) -> Option<String> {
    const VIDEOS: [&str; 9] = [".mkv", ".mp4", ".avi", ".m4v", ".mov", ".webm", ".ts", ".m2ts", ".wmv"];
    let url = Url::parse(url).ok()?;
    let name = percent_encoding::percent_decode_str(url.path_segments()?.next_back()?).decode_utf8().ok()?.into_owned();
    VIDEOS.iter().any(|end| name.to_ascii_lowercase().ends_with(end)).then_some(name)
}

#[cfg(test)]
mod unit {
    use super::*;

    #[test]
    fn the_file_is_named_as_far_as_it_is_known() {
        let origin = map::StreamOrigin { external: false, addon_url: "", addon_name: "", kind: "movie", meta_id: "tt1", video_id: "tt1", id_prefix: "0", torrents: true };
        let said = |json: &str| {
            let stream = map::stream_item(&serde_json::from_str(json).unwrap(), 0, &origin);
            details(Some(&stream)).into_iter().map(|e| format!("{}={}", e.name, e.value)).collect::<Vec<_>>()
        };
        assert_eq!(
            said(r#"{"url":"https://a.example/x?k=1","behaviorHints":{"filename":"A & B.mkv","videoSize":7}}"#),
            ["filename=A & B.mkv", "videoSize=7"]
        );
        assert_eq!(said(r#"{"url":"https://a.example/k3y/A%20Film.MKV?t=1"}"#), ["filename=A Film.MKV"]);
        assert!(said(r#"{"url":"https://a.example/play/s3cret"}"#).is_empty());
        assert!(said(r#"{"infoHash":"0123456789abcdef0123456789abcdef01234567"}"#).is_empty());
        assert!(details(None).is_empty());
    }
}
