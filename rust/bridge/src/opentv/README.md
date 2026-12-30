# OpenTV Live (built-in add-on)

A free live-TV add-on whose server is the app itself, next to the IPTV subscription add-on in PR #3.
It uses the same Stremio add-on logic (`manifest` → `catalog` → `meta` → `stream`, one list per country,
groups, now/next guide) but takes its channels from the free **OpenTV** feed instead of an Xtream login.

- `mod.rs` – manifest, catalogs, meta, stream and the `opentv.streamdl.invalid` request parser.
- `feed.json` – the bundled channel snapshot: channels, their groups/countries, and the Israeli EPG.
- `logo.png` – add-on picture.

## What the user gets

The add-on is the first entry of the app's add-on list (`stremio::addon_collection`). No setup and no
account are needed: install it once and the Stremio account carries the same address to every device.
`AppEnv::fetch` answers its requests locally, so catalogs and details work even before the first network call.

Rows that show on the board:

| Catalog | What it is |
| --- | --- |
| `opentv-live-israel` | **Israel · Live TV** – all Israeli channels (Kan 11, Keshet 12, 13, 14, i24NEWS, 5Sport, FreeTV movie channels, kids…) plus ILTV, JBS, Jewish Life TV and other related channels. Filter by group or search. |
| `opentv-live-israel-news` | **Israel · News** – i24NEWS (English, Hebrew, Arabic, French), Channel 9, Makan 33, Knesset, Economy, ILTV. |
| `opentv-live-world-news` | **World news** – Israeli news plus news from the other included countries. |
| `opentv-library` | **All channels** – the whole library, filterable and searchable. |
| `opentv-live-<country>` | One catalog per other country (US, UK, Canada, Australia, Germany, France, Italy, Spain, Netherlands, Brazil, India, UAE, Saudi Arabia, Turkey, Greece) with a required group filter, exactly like the IPTV subscription add-on. |

Each channel opens with its own HLS address (direct from the broadcaster, with the expected `User-Agent` /
`Referer` in `proxyHeaders`) and, for the 62 Israeli channels covered by the public guide, a description
in the form `Now, until HH:MM: … / Next, at HH:MM: …` — the same shape as the IPTV add-on's guide.

## The feed (`feed.json`)

Generated from the OpenTV data: validated iptv-org streams for Israel, six Israel/Jewish-related channels
from abroad, a probed sample of public channels for 15 other countries, and the merged Israeli XMLTV guide
(free-epg.de + open-epg). Snapshot: 923 channels (80 Israel & related, 199 news across all countries),
62 channels with 4,942 programmes. Programme times in the guide are Unix milliseconds; descriptions are
shown in the device's local time.

To refresh the channels and guide, rebuild `feed.json` from the OpenTV builder and replace the file; the
Rust side needs no changes. Timestamps and programme text are the only things that go stale — when the
guide window is over, `meta` falls back to a short "Live from …" description.

## Tests

- `src/opentv/mod.rs` – feed sanity, request splitting, catalog extra parsing.
- `src/stremio/tests/opentv.rs` – the app's add-on list, install/remove, manifest, every catalog shape
  (Israel, Israel news, world news, library, other countries), meta with guide/fallback, and stream URLs.
