//! Recent searches: stremio-core's search history (kept on the device, forgotten at a login to
//! another account and at a logout). stremio-core can add a search and clear all of them; taking
//! one out and a limit are done here, in its own list.

use chrono::{DateTime, Utc};
use stremio_core::types::search_history::SearchHistoryBucket;

use super::*;

/// Kept, and shown at most.
const SEARCHES_KEPT: usize = 20;
/// A longer text is not something to search again.
const SEARCH_MAX_CHARS: usize = 100;

/// The newest first.
fn newest_first(history: &SearchHistoryBucket) -> Vec<String> {
    let mut items: Vec<(&String, &DateTime<Utc>)> = history.items.iter().collect();
    items.sort_by(|(a, x), (b, y)| y.cmp(x).then_with(|| a.cmp(b)));
    items.into_iter().map(|(query, _)| query.clone()).collect()
}

/// Puts `query` first. The same words written otherwise ("the wire", "The Wire") are one search.
fn remember(history: &mut SearchHistoryBucket, query: &str, now: DateTime<Utc>) -> bool {
    let query = query.split_whitespace().collect::<Vec<_>>().join(" ");
    if query.is_empty() || query.chars().count() > SEARCH_MAX_CHARS {
        return false;
    }
    history.items.retain(|q, _| q.to_lowercase() != query.to_lowercase());
    history.items.insert(query, now);
    for old in newest_first(history).into_iter().skip(SEARCHES_KEPT) {
        history.items.remove(&old);
    }
    true
}

impl Stremio {
    /// What was searched for lately, the newest first. No network.
    pub fn recent_searches(&self) -> Vec<String> {
        let mut searches = newest_first(&self.core.model().search_history);
        searches.truncate(SEARCHES_KEPT);
        searches
    }

    pub fn remember_search(&self, query: &str) {
        self.core.edit(|model| remember(&mut model.search_history, query, AppEnv::now()), Internal::SearchHistoryChanged);
    }

    /// Takes one search out, or with None all of them.
    pub fn forget_search(&self, query: Option<&str>) {
        match query {
            Some(query) => self.core.edit(|model| model.search_history.items.remove(query).is_some(), Internal::SearchHistoryChanged),
            None => self.core.action(ActionCtx::ClearSearchHistory),
        }
    }
}

#[cfg(test)]
mod unit {
    use super::*;

    #[test]
    fn a_search_goes_first_and_is_there_once() {
        let start = Utc::now();
        let at = |n: i64| start + chrono::Duration::seconds(n);
        let mut history = SearchHistoryBucket::new(None);
        assert!(remember(&mut history, "the  wire ", at(1)));
        assert!(remember(&mut history, "sintel", at(2)));
        assert_eq!(newest_first(&history), ["sintel", "the wire"]);
        assert!(remember(&mut history, "The Wire", at(3)));
        assert_eq!(newest_first(&history), ["The Wire", "sintel"]);
        assert!(!remember(&mut history, "  ", at(4)));
        assert!(!remember(&mut history, &"x".repeat(101), at(4)));
        for n in 0..50 {
            remember(&mut history, &format!("query {n}"), at(10 + n));
        }
        assert_eq!(history.items.len(), SEARCHES_KEPT);
        assert_eq!(newest_first(&history)[0], "query 49");
    }
}
