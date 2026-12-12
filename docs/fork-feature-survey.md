# Fork feature survey

What the rest of the CloudStream fork ecosystem has built that this tree does
not. Surveyed December 2026 against `main` at `5bf0abd66` (build 48786983722).

This is a research record, not a roadmap commitment. Every claim points at a
fork, branch, and file or commit so it can be re-checked. Forks move; links rot.

## Method

1. Enumerated all **1,306 forks** of `recloudstream/cloudstream` through the
   GitHub forks API (the repository reports 1,288; the API returned 1,306
   entries).
2. Compared **every fork's default branch** against upstream `master` through
   the fork-network compare API. **229 forks** contain commits upstream does
   not have.
3. Pulled the divergent commit list for those 229 forks: **4,371 commits**,
   filtered of merge/dependabot/translation/rebrand noise.
4. Branch scan on the remaining forks that had been pushed in the last six
   months or whose default branch was unreadable: **367 forks**, **460
   non-default branches**, of which **453** carried commits not in upstream.
   This caught work that never reached a fork's default branch.
5. Deep-dived **32 forks**: full compare file lists, then 42 implementation
   files fetched and read (cloud sync merge logic, Roku bridge, Android Auto
   service, desktop plugin classloader, Stremio addon store, DASH muxer,
   Dolby Vision factory, profile selector, bundled extension installer,
   Anime4K pipeline, watch-together protocol, and others).

Limitations: forks of forks are outside the GitHub fork list; the branch scan
samples recent forks and up to five non-default branches each; commit messages
can overstate what shipped. Features marked "branch only" never reached the
fork's default branch and are usually less finished than default-branch work.

## What this tree already has

So the survey does not recommend duplicates: Chromecast support
(`TvCastManager`, `CastProxyServer`), Kitsu/Simkl/Trakt/MAL/AniList, DNS over
HTTPS, external MX Player/MPV actions, auto frame-rate and tunneled playback,
Dolby Vision capability detection, and resumable HLS/direct downloads. The
gaps below are real gaps against that list.

## TL;DR - ranked opportunities

| # | Feature | Best source | Effort | Why it ranks here |
| --- | --- | --- | --- | --- |
| 1 | Auto-skip intro/outro | [phisher98](https://github.com/phisher98/cloudstream/tree/AutoSkip-Into/Outro) | M | User-visible every episode, no new platform, finished design |
| 2 | Cloud sync (WebDAV + Drive) | [itsemon245](https://github.com/itsemon245/cloudstream) | M | Closes the only backup gap; merge logic already tested |
| 3 | Discover tab + actor filmography | [gogamid](https://github.com/gogamid/cloudstream) | M | Turns TMDB into a browse surface; provider search on credits |
| 4 | DASH download | [parmod19](https://github.com/parmod19/cloudstream) / [trigco](https://github.com/trigco/cloudstream-Pro) | M | Downloads currently stop at HLS/direct |
| 5 | Dolby Vision 7 to HDR10 | [khalsatorrent-droid](https://github.com/khalsatorrent-droid/cloudstreamtv) | H | Fixes 4K remux playback on TVs without DV7 support |
| 6 | Video library + scan downloads | [storm2ak192](https://github.com/storm2ak192/Mycloudstream) / [AryanMir15](https://github.com/AryanMir15/cloudcache) | M | Makes downloaded files first-class, not a hidden folder |
| 7 | Weekly air schedule | [AryanMir15](https://github.com/AryanMir15/cloudcache) | M | Retention feature; TMDB already needed for #3 |
| 8 | AniList Browse filters | [AryanMir15](https://github.com/AryanMir15/cloudcache) | L-M | Extends the tracker account into discovery |
| 9 | Roku companion | [reinansantos9090-debug](https://github.com/reinansantos9090-debug/cloudstream) | H | Whole new TV platform via phone-as-bridge |
| 10 | Watch together | [ilhamgusti](https://github.com/ilhamgusti/cloudstream-nobar) | M-H | Differentiator; needs a sync server |
| 11 | LAN/QR remote play | [forker112](https://github.com/forker112/cloudstream) | L-M | Cheap fallback for TVs without Chromecast |
| 12 | User profiles + per-account plugins | [zevidriz-cmd](https://github.com/zevidriz-cmd/cloudstream), [Rey12p7eu](https://github.com/Rey12p7eu/cloudstream/tree/custom-dns) | H | Profiles exist locally; plugin storage is global |

### Delivery status (December 2026)

Ten of the twelve items have merged code; each "Shipped here" block below names
the PR, the commit and what was deliberately left out. #9 and #10 are declined,
and #12 shipped only its visibility half - per-profile hiding of installed
extensions - while plugin storage isolation stays declined. Those rationales
sit in the catalog entries.

| # | Feature | Status |
| --- | --- | --- |
| 1 | Auto-skip intro/outro | Shipped, #46 + polish #48 |
| 2 | Cloud sync (WebDAV) | Shipped, #41 |
| 3 | Discover + actor filmography | Shipped, #43 + #44 |
| 4 | DASH download | Shipped, #50 |
| 5 | Dolby Vision 7 to HDR10 | Shipped as base-layer fallback, #52 |
| 6 | Video library + scan downloads | Shipped as the read-only local index, #54 |
| 7 | Weekly air schedule | Shipped, #57 |
| 8 | AniList Browse filters | Shipped, #59 |
| 9 | Roku companion | Declined - BrightScript outside the CI gate |
| 10 | Watch together | Declined - needs a sync server |
| 11 | LAN/QR remote play | Shipped, #61 |
| 12 | User profiles + per-account plugins | Partially shipped, #64 (per-profile visibility); plugin storage declined |

## Feature catalog

### Playback

**Auto-skip intro/outro** - `phisher98/cloudstream`, branch
`AutoSkip-Into/Outro` (25 commits, Nov 2026). A `videoskip` module with a
`SkipType` model, plus player and Compose settings wiring. The design is
deliberate: cancelable countdown, configurable duration, per-type switches
(intro vs outro), and a skip margin. Later commits fix the countdown
restarting on buffering/seek events. `AryanMir15` ships a simpler version
("show skip intro until 70%, then next episode"), and `mozarcik` has a
"learned skip intro" chip. Needs an intro/outro source: AniSkip for anime,
chapter markers or plugin hints for the rest. This is the highest
value-per-line item in the survey.

**Shipped here.** The fork already carried the videoskip clients (AniSkip,
TheIntroDB, IntroDb, AnimeSkip) and the manual skip button; #46 adds the
countdown half: `AutoSkipController` as a pure JVM state machine, a 0-10 s
countdown, a per-type multi-select, tap or pause to decline a window,
backward-seek re-arm, and window-exit dismissal. The reference's skip margin
was not needed, and Smart Auto-Binge still owns ending windows that have a
next episode. Stamps for non-anime content still depend on chapter markers or
plugin hints, and no device has exercised the touch or TV path.

**Dolby Vision Profile 7 to HDR10 / Profile 8 handling** -
`khalsatorrent-droid/cloudstreamtv`, default branch. The `dolbyvision`
package (ported from NuvioTV, GPL-3.0, same licence family) converts DV7 to
8.1 at the `TrackOutput` level: rewrites RPU NAL type 62, drops enhancement
layer NALs, rewrites `dvhe.07` to `dvhe.08`. For Matroska it swaps in a
vendored extractor because stock Media3 discards DV7 RPU in
`BlockAdditional`; the same extractor sniffs the first DTS sample to tell
core DTS from DTS-HD MA/DTS:X, which stock Media3 gets wrong. Also ships a
DV8-to-HDR10 option and AV1 HDR10+ stripping. Big, real, and directly
relevant to this project's custom `UpdatedMatroskaExtractor`.

**Shipped here.** #52 takes the HDR10 base-layer half, not the 8.1 conversion.
On TV and emulator layouts a `dvhe.07`/`dvh1.07` video track is relabelled
`video/hevc` with a Main10 codec string and the Dolby-only NALs are dropped:
type 62 (RPU), type 63 (enhancement layer) and any NAL whose `nuh_layer_id` is
non-zero. Matroska and TS samples arrive as Annex-B and are stripped directly;
MP4/fMP4 samples are length-delimited and the width is learned from the first
sample that frames cleanly, because media3 does not expose hvcC's
`lengthSizeMinusOne`. Phones keep native Dolby Vision, profile 8 falls back
only when the new "Dolby Vision 8 as HDR10" player setting is on, DRM-tagged
tracks are never rewritten, and the wrapper is a strict pass-through when it is
inactive. Limits: the native libdovi conversion to 8.1 is out of scope, so the
enhancement layer is discarded rather than folded into a better HDR10 image;
the reference's DTS sniffing and AV1 HDR10+ stripping were not ported; no
device has played a DV7 remux through the path; and HLS/DASH are not covered,
since those streams bypass the container extractor factory.

**Anime4K GPU upscaling** - `AryanMir15/cloudcache`, default branch. Ports
the AVBox media3 Anime4K engine: parser, pass planner, GLES2 adapter,
multi-pass chain, float intermediates with 8-bit fallback, sharpen present
pass, and a player button. The commit history is a debugging log of real
device GLES quirks - useful if adopted, warning if not. Costs battery and
thermal headroom; should be off by default.

**Dual subtitles with translation** - `Deepak12214/cloudstream` (19 commits).
Secondary subtitle track translated through Google Translate, rendered under
the primary, with delay control and independent size multipliers. Aimed at
Hindi/English, but the mechanism is language-agnostic. The implementation
strips cue IDs before sending text and handles translation callbacks, so it
is more than a mock.

**Subtitle correctness pack** - several forks, each small:
`zevidriz-cmd` adds subtitle framerate stretch with smart presets;
`Tawhid5` rewrites subtitle fetch scoring, auto-fetch and caching;
`AryanMir15` persists the chosen subtitle variant across episodes;
`Jayco993` (branch `feature/local-subtitle-file-fixes`) adds ASS/SSA external
subtitle files and click-a-cue-to-sync; `mooncrown35` adds a whole-app font
picker.

**External audio tracks** - `NivinCNC/cloudstream` (7 commits). Adds a
separate audio URL as a synchronized media item through `MainAPI` and
`CS3IPlayer`, with header handling. Useful for providers that serve video and
audio separately outside DASH.

**Live channel zapping** - `Wiojelt/cloudstream-zapping`, branch
`live-zapping` (22 commits). Transient session store, pending navigation
context, player overlay, channel carousel, and a setting. Built for live
categories; niche unless this app grows an IPTV/live surface.

**Background audio** - `LeC-D/cloudstream` branch `BackgroundAudio` (2025,
2 commits): player notification plus PiP-based background play. Old and
minimal; Media3 now has better primitives, so treat it as a sketch.

**See-all rows, source memory, next-episode polish** -
`khalsatorrent-droid` adds a "See all" tile that expands a home row and
retries pagination; `mozarcik` remembers the last source per show, prefers
the previous mirror for the next episode, adds learned skip-intro and
next-episode chips, and edge-to-edge player controls; `imper1aldev` adds a
next-episode card with a credits prompt and corroboration against the current
cut. These are small but high-polish TV wins.

### Downloads, cache, library

**DASH download** - `parmod19/cloudstream` adds `DashDownloader.kt`: ranged
download of a video URL and an audio URL, then `MediaExtractor` +
`MediaMuxer` into one MP4, wired into `DownloadManager`. Works when a plugin
supplies separate URLs; it is not a full MPD parser. `trigco/cloudstream-Pro`
takes the other route: media3 `Transformer` exports DASH to MP4 with the
link's headers, and fixes download extraction so DASH is not excluded. This
tree's downloader handles HLS/direct only, so either route is a real gap.

**Shipped here.** #50 takes the Transformer route: the link is not copied, it
is exported. `DashExport` runs media3 Transformer - the engine that plays the
manifest - against the URL with the link's own headers and writes one
progressive MP4, copied into the normal download folder so SAF never sees
media3. Progress is `mediaPresentationDuration` x top `bandwidth` x1.15, Stop
cancels the export, a failed or stopped export deletes its placeholder entry,
and a stale cache file is removed before each attempt. `LOADTYPE_INAPP_DOWNLOAD`
now admits `DASH`, so the link picker offers these sources. Limits: exports do
not resume or pause, live DASH with unknown duration is out of scope, and
Transformer selects the manifest's highest tracks - a low-quality label on a
manifest that carries every quality downloads the top one. No device has
exercised a manifest export yet.

**Scan for downloads + unified video library** -
`storm2ak192/Mycloudstream` registers a MediaStore-backed video library,
connects the downloads screen to it, preserves nested media folders on
Android 8.1+, and adds 1DM/MX Player actions. `AryanMir15` adds
`DownloadScanner`, `MediaFileSniffer`, `LocalLibraryCacheSimple`,
`DownloadPlaybackGate`, and a cache-management screen with per-entry delete.
The two solve the same problem from different ends: one indexes existing
files, the other manages the cache this app writes.

**Shipped here.** #54 takes the local-index half, not the MediaStore library or
the metadata layer. A **Local library** sheet on the downloads screen walks the
folder configured for downloads (`download_path_key`, SAF tree or plain path)
through the same `SafeFile` layer the downloader writes with, groups videos per
folder and plays them through the existing offline path. Only video extensions
are indexed - hidden files and `.part`/`.tmp` partials are skipped - duplicate
URIs are dropped, names sort naturally (`Episode 2` before `Episode 10`) and a
text filter narrows by folder or file name. The walk is capped at depth 6 and
2000 files and runs on `Dispatchers.IO`; a provider throwing mid-walk returns
the partial index. Grouping, filtering and sorting are pure JVM code with 13
tests. Limits: read-only, so no delete, metadata swap or cache-management
screen; the scan covers the download folder only rather than all device
storage; and the MediaStore path (the default directory goes through
`SafeFile.fromMedia`) has not been exercised on a device.

**Offline cache with metadata swap** - `AryanMir15/cloudcache`. Beyond the
scanner: a `CacheCoordinator`/`CacheKey` layer, metadata swapping (attach a
different show/movie's metadata to a cached file), collision handling,
corruption recovery, and "scan for downloads". The metadata swap is the
unusual part - useful for mislabeled provider files, risky if exposed without
confirmation.

**Download preferences and quality** - `AryanMir15` adds preferred
quality/language for downloads, highest-quality track selection, preferred
sources on direct downloads, and per-entry sync provider. `parmod19` adds a
home featured-banner toggle and a reload button on detail pages.

### Discovery and library

**Discover tab** - `gogamid/cloudstream` (34 commits). A TMDB-backed
`DiscoverFragment`/`DiscoverRepository` with movie/series types, language
filter, sort (popular, top rated, newest, oldest, A-Z), year ranges, genre
multi-select, autoload on scroll and TV focus, and a watchlist. Also
`ActorFilmographyRepository`: actor credits from TMDB with type filters and
provider search. This tree has no TMDB browse surface at all.

**Shipped here.** The actor filmography sheet (#43) and Discover screen (#44)
implement the browse half of this item with a shared `TmdbCatalog`,
`ActorFilmographyRepository` and `DiscoverRepository`. The reference watchlist
is not included; TMDB stays catalogue-only and every card routes to provider
search.

**Weekly schedule** - `AryanMir15/cloudcache`. `WeeklyScheduleManager`,
`ScheduleFragment`, day tabs, high-quality TMDB banners/logos, cache-first
display with stale-while-refresh, title matching with synonyms and
Levenshtein distance, and new-episode notifications. Large implementation
(42 KB manager alone); valuable for ongoing shows.

**Shipped here.** #57 adds a today-forward seven-day sheet behind the Discover
header: `tv/on_the_air` candidates from up to three pages, one `tv/{id}` call
per candidate to read `next_episode_to_air`, and a six-hour JSON cache that
serves stale entries when a refresh fails. Rows start a normal provider search.
Not ported: the reference's Monday-start calendar week, banner/logo art
(posters only), title matching against the provider catalogue and new-episode
notifications.

**AniList Browse filters** - `AryanMir15/cloudcache`. A dedicated Browse tab
with 3-state genre/tag filters, default filter sets, and a large amount of
AniList API hardening (search hang fixes, JSON corruption, OAuth IDs). If
Discover ships first, this is the anime-specific extension of the same idea.

**Shipped here.** #59 adds an AniList anime sheet behind the Discover header:
`Page.media(type: ANIME)` with 3-state genre and tag filters, search, sort,
season, year, format and four built-in presets, on a 10-second transport with
defensive parsing. Rows route to provider search. Not ported: the dedicated
bottom-nav Browse tab, user-saved default filter sets, the full ~430-tag list
and the reference's OAuth-specific search fixes.

**Android TV home channels** - `AryanSingh04/cloudstream` branch
`android-tv-channel-ui`: a `TvChannelUtils` that inserts watch-next programs
into the TV provider in batches. `vijay00git/cloudstream_Off_VJ` goes further:
calendar tasks, Google Calendar sync, a planner widget, LAN NSD sync, and a
TV home channel. Both are long-tail TV features; the channel integration is
cheap, the calendar/planner stack is not.

### Sync and accounts

**Cloud sync engine** - `itsemon245/cloudstream` (57 commits). A real
offline-first design: local journal with tombstones, per-device ids,
`reconcileLocal`/`merge`/`keysToApply` compare-and-set logic, WebDAV and
Google Drive stores, WorkManager scheduling, and tests including a fake
WebDAV server. It explicitly avoids blocking playback on remote writes and
handles unreadable remote files by refusing to overwrite them. This is the
most adoptable cloud sync implementation in the survey. `soyelmismo` adds
OneDrive and S3/R2 providers with tombstones and OAuth PKCE; `ramailo1`
(branch `feature/google-drive-sync`) shards Drive backups into
tracking/progress/metadata; `zevidriz-cmd` uses Firebase Firestore with
realtime listeners.

**User profiles** - `zevidriz-cmd/cloudstream` (66 commits). Profile selector,
editor, adapter, Firebase-backed profiles with realtime sync, TV pairing
fragment, PIN entry, QR scanner, and a `SyncProfile` model. This is the most
complete profile implementation, but it couples profiles to Firebase, which
means a project and `google-services.json` to ship. A local-profile variant
would avoid that; `Rey12p7eu` shows a lighter path: per-account plugin
storage, per-account repositories, and plugin switching on account change.

**Shipped here.** The profile half was already upstream:
`DataStoreHelper.Account` stores a name, image and PIN, and the
`${currentAccount}/...` keys already isolate preferences, watch state, resume,
bookmarks, favourites, subscriptions and hidden items per profile. #64 adds the
missing discovery boundary: an installed extension can be hidden in the current
profile from its detail dialog, the hidden set is account-scoped, and
`filterProviderByPreferredMedia` drops the plugin's APIs from home, quick
search and search. A hidden extension does not load even when it is the
selected home page - the normal auto-pick takes over - and switching to a
profile with a different hidden set reloads home. Ten JVM tests cover the pure
helper. Not ported: plugin *storage* isolation. `PluginManager` still loads one
global folder into global provider maps, so per-account plugins need a
lifecycle refactor (load/unload on switch, per-account repositories, scoped
deletion) that only a device with real plugins can verify. The reference's
Firebase backend is exactly what "What not to copy" rejects.

**Per-account plugin isolation** - `Rey12p7eu/cloudstream`, branch
`custom-dns` (62 commits). Extensions and repositories are stored per
account, unloaded/switched on account change, and deleted only for the
current account. Also adds a custom DNS provider (Tiar DNS) and a
library split into downloads/history/container fragments. The isolation is
the valuable part: it turns the existing account switch into a real profile
boundary without Firebase.

### Platforms

**Roku companion** - `reinansantos9090-debug/cloudstream` (53 commits). The
only complete second-screen TV platform in the survey. An Android foreground
service (`RokuService`) runs `RokuBridge`: a paired LAN HTTP server with
session approval/revoke, provider allowlist, discovery rows, cached
home/search/detail, library and history, playback progress, and media
compatibility rules. The `roku/` folder contains a full BrightScript channel
(`BridgeTask`, `CloudStreamScene`, cache/media probe tasks, poster and
episode cards, player buttons) and its own CI workflow. Pairing is done from
the Android app; the Roku channel is a thin client. This is a large but
self-contained expansion.

**Not ported.** The `roku/` channel is BrightScript, outside this repo's
Kotlin/Android gate: `.github/workflows/ci.yml` cannot compile it, and no Roku
device is on this bench. Shipping a second platform with zero verification
would break the rule that every adopted feature needs a JVM-testable core and a
CI compile proof. Revisit when a BrightScript CI lane and a device exist.

**Android Auto** - `j4ckp0t85/cloudstream`, branch `android-auto` (63
commits). A real `androidx.car.app` integration: `CSCarAppService`,
`automotive_app_desc.xml` with media and template support, and car screens
for home, search, library, downloads, series detail, and a player surface
strategy. Note the manifest registers the service under the navigation
category, which is what makes template apps work in sideloaded builds; a
Play-distributed app would need the media category certified.

**Desktop clients** - three independent approaches:
- `weaponlions/cloudstream` (120 commits): Windows MSI, Compose desktop,
  `androidCompat` module that runs Android extension jars on the JVM by
  generating class stubs for missing Android classes and rewriting missing
  members, shared preferences shim, mpv player, TorrServer magnet streaming,
  Cloudflare via Edge WebView, downloads and library, window state, updater.
- `ABDULAHAD118/cloudstream` (29 commits): macOS app (Intel and Apple
  Silicon) with `ExtensionRuntime`, built-in player, resumable downloads,
  Apple TV-style UI, library, subtitles, IMDb info, ClearKey sports/live DVR,
  and a JVM test suite for extensions and downloads.
- `NassCT/cloudstream` (11 commits): simpler Windows desktop app with a
  built-in VLC player, DNS over HTTPS, more working Android extensions, and a
  log file.

`downhilldom199000-a11y/cloudstream` has two desktop-port branches, evidence
of demand rather than a fourth viable implementation. The desktop problem is
not the UI; it is Android extension compatibility, and `weaponlions` is the
only fork that attacks it at the bytecode level.

**Web client with server transcode** - `ulolol/kaosstream`. Adds
`library/src/webMain` (web actuals for context, logging, coroutines,
subtitles, YouTube extractor), a `server` module with Android stubs, a
challenge server, and commits for Safari MSE transcode fallback and
unsupported-audio transcoding for iPad. This is the only browser-based
client in the survey, and the transcode path is the interesting half.

**iOS client** - `deleteBlack666/cloudstream-ios` (37 commits). SwiftUI app
(`HomeView`, `DetailView`, `LibraryView`, `PlayerView`, `SearchView`,
`SettingsView`, `Theme`, `Store`) plus an `iosShared` KMP module with HTTP,
models, `IosBridge`, and an AnimeON provider. Early but structurally real;
the bridge and SwiftUI split is the reusable idea.

**Rust rewrite** - `Sartuck/ruststream` (37 commits). Not an adoption
candidate, but a useful design reference: Rust core with `MainApi` /
`ExtractorApi` traits, wasmtime plugin runtime for `.cs3`, reqwest+rustls with
DoH, SQLite state, AniList/MAL sync, mpv backend, resumable downloads, Tauri
shell. The wasm plugin host is the only credible long-term replacement for
loading arbitrary Android extension jars.

### Experiences and social

**Watch together** - `ilhamgusti/cloudstream-nobar` (28 commits). Vendors the
syncroom Kotlin SDK (`dev.syncroom`): wire protocol, WebSocket transport,
clock sync, scheduler, room client, and a `SyncController` with co-hosts,
requests, host handover, and room state. Uses the anchor-line model
(position + server time + rate + waiting set), which is the correct way to
sync playback. Adoption needs a syncroom-compatible server or a reimplementation
of the protocol; the client is already written.

**Not ported.** The reference vendors the syncroom SDK (transport, clock sync,
scheduler, room protocol); adoption needs a compatible server or a
reimplementation of it. A new realtime protocol only proves itself with two
live players, which this environment cannot run. Revisit once a server
endpoint, or a LAN protocol with a JVM test harness, is agreed.

**LAN/QR remote play** - `forker112/cloudstream` (28 commits). `RemotePlayServer`
starts an HTTP server, `RemotePlayActivity` shows a QR code with the local IP,
and a TV browser plays through a proxy that forwards headers. `allcooking000-cloud`
takes a similar route with `RemoteCastHelper` and `VideoProxyServer`, and
`omnjeee-wq/VYBE-OTT` adds LG webOS TV casting. This tree already has a cast
proxy for Chromecast, so the gap is narrower than it looks: the new part is
"any TV browser via QR", not the proxy itself.

**Shipped here.** #61 adds the "any TV browser" half. The cast proxy serves
`/play/<token>`, a self-contained HTML page that plays the same proxied stream:
Range for direct files, the rewritten HLS playlist, sidecar WebVTT tracks. The
cast picker gains a "Play in a TV browser" row that registers the current link
or downloaded file, starts the cast service and shows a QR code with the local
URL plus a copy action. Not ported: the reference's separate remote-play
activity and its webOS/LG-specific path; this reuses the existing cast proxy and
QR stack.

**Stremio addon bridge** - `trigco/cloudstream-Pro` (256 commits, but heavily
UI). `stremio/AddonRepository` persists addon manifests (with a built-in
Cinemeta entry), and the fork wires Stremio catalogs/streams into providers.
The same fork adds Nuvio and Sky plugin bridges. High content breadth, high
maintenance and legal surface; the addon manifest layer is the reusable
piece.

### Extensions and hardening

**Bundled extensions** - `smart222tech/DE-FLIX-gpr`. `BundledExtensions.kt`
installs curated `.cs3` files from APK assets on first launch, removes
obsolete bundled files, and preserves user-installed plugins. The pattern is
useful for a regional edition; the provider choice itself is a legal and
product decision, not a technical one.

**Plugin popup blocking** - `AryanMir15/cloudcache`. Blocks plugin-generated
toasts/dialogs/popups, with a universal toggle and a guarded WindowManager
path. Useful if this project keeps running untrusted extension repos.

**STB / low-end TV mode** - `tasirin1/cloudstream-lite` (653 commits of
hardening). `-PforkLite` build flag, per-ABI APKs, crash handler installed in
`attachBaseContext` and logged to the downloads folder, TV-detection
fallback, Conscrypt skipped below API 24 (its BoringSSL aborts on Android 6
STBs), resource slimming, and a large security pass (TLS verification on
downloads, plugin map locking, OAuth tokens AES-GCM encrypted via Keystore,
profile credential purge). Much of this is a mirror of this project's own
hardening work, but the STB build mode and crash-to-downloads behavior are
worth reading.

### TV-first UI

**Native TV UI (Nexo)** - `imper1aldev/cloudstream-lite` (52 commits).
`NexoTvHomeFragment`, `NexoTvResultFragment`, `NexoTvSearchFragment`,
`NexoTvFavoritesFragment`, adapters, focus handling, section dialogs, and a
device acceptance suite (`NexoTvFocusTest`, `NexoTvHomeTest`,
`NexoTvAcceptanceTest`, Mi Box validation). Native views, not Compose. This is
the most test-covered TV UI in the survey.

**Compose phone + TV rewrite** - `mozarcik/cloudstream`, branch `new-ui` (41
commits). A `phone/presentation` and TV presentation layer in Compose:
dashboard nav, home, details, player overlays, downloads, profile screen,
settings, with instrumentation tests for focus, subtitle changes, timeline
layout, and video layers. A rewrite, not a patch; high effort, high ceiling.

**Skia flavor UI** - `rigaz29/cloudstream-skia` (25 commits). A separate
`app/src/skia` source set with Skia home hero, player, search progress and
status, and its own layouts. The interesting idea is the source-set flavor:
one app, two visual systems, no fork-wide divergence.

**Theme presets** - `faizanovansa/AURA-STREAM`, branch `aura/theme-system`
(123 commits). A token-based theme system with presets, legacy view styles,
and Compose palettes. UI-only, but a clean implementation of a theme layer if
this project ever wants one.

## Fork index

Stars and ahead counts are from the survey date; "branch" is the branch the
work lives on.

| Fork | Ahead | Stars | Standout |
| --- | ---: | ---: | --- |
| [AryanMir15/cloudcache](https://github.com/AryanMir15/cloudcache) | 373 | 31 | Cache/metadata swap, schedule, AniList browse, Anime4K, skip intro |
| [tasirin1/cloudstream-lite](https://github.com/tasirin1/cloudstream-lite) | 653 | 1 | STB lite build, crash handling, security hardening, resource slimming |
| [trigco/cloudstream-Pro](https://github.com/trigco/cloudstream-Pro) | 256 | 9 | Stremio/Nuvio/Sky bridges, feed player, DASH export, UI phases |
| [storm2ak192/Mycloudstream](https://github.com/storm2ak192/Mycloudstream) | 140 | 0 | Video library, scan downloads, 1DM/MX actions, cache stats |
| [weaponlions/cloudstream](https://github.com/weaponlions/cloudstream) | 120 | 2 | Windows desktop, Android extension bytecode stubs, mpv, TorrServer |
| [zevidriz-cmd/cloudstream](https://github.com/zevidriz-cmd/cloudstream) | 66 | 0 | Firebase profiles, TV pairing/PIN, subtitle framerate stretch |
| [khalsatorrent-droid/cloudstreamtv](https://github.com/khalsatorrent-droid/cloudstreamtv) | 64 | 1 | Dolby Vision 7 to HDR10, DTS-HD sniffing, frame-rate modes, See-all |
| [j4ckp0t85/cloudstream](https://github.com/j4ckp0t85/cloudstream/tree/android-auto) | 63 | 0 | Android Auto app with car home/search/library/player |
| [itsemon245/cloudstream](https://github.com/itsemon245/cloudstream) | 57 | 0 | WebDAV + Google Drive cloud sync, tested merge, CI status |
| [reinansantos9090-debug/cloudstream](https://github.com/reinansantos9090-debug/cloudstream) | 53 | 0 | Roku channel + LAN bridge + pairing service |
| [imper1aldev/cloudstream-lite](https://github.com/imper1aldev/cloudstream-lite) | 52 | 2 | Native TV UI, focus restoration, device test suite |
| [mozarcik/cloudstream](https://github.com/mozarcik/cloudstream/tree/new-ui) | 41 | 0 | Compose phone+TV rewrite, learned skip intro, source memory |
| [Radhe-9126/CloudX](https://github.com/Radhe-9126/CloudX) | 43 | 16 | Home performance, skeleton loading, resume moved to library |
| [smart222tech/DE-FLIX-gpr](https://github.com/smart222tech/DE-FLIX-gpr) | 43 | 0 | Bundled regional extensions installed from assets |
| [Sartuck/ruststream](https://github.com/Sartuck/ruststream) | 37 | 0 | Rust/Tauri rewrite, wasmtime plugin host, mpv backend |
| [deleteBlack666/cloudstream-ios](https://github.com/deleteBlack666/cloudstream-ios) | 37 | 0 | SwiftUI iOS app + KMP bridge |
| [gogamid/cloudstream](https://github.com/gogamid/cloudstream) | 34 | 1 | TMDB Discover tab, actor filmography, filters |
| [ABDULAHAD118/cloudstream](https://github.com/ABDULAHAD118/cloudstream) | 29 | 0 | macOS app, extension runtime, downloads, live DVR |
| [ilhamgusti/cloudstream-nobar](https://github.com/ilhamgusti/cloudstream-nobar) | 28 | 0 | Watch together over syncroom, co-hosts, host handover |
| [forker112/cloudstream](https://github.com/forker112/cloudstream) | 28 | 0 | QR + LAN remote play server |
| [parmod19/cloudstream](https://github.com/parmod19/cloudstream) | 31 | 0 | DASH downloader, featured banner toggle |
| [rigaz29/cloudstream-skia](https://github.com/rigaz29/cloudstream-skia) | 25 | 2 | Skia UI source-set flavor, search progress |
| [NassCT/cloudstream](https://github.com/NassCT/cloudstream) | 11 | 0 | Windows desktop app with VLC |
| [Deepak12214/cloudstream](https://github.com/Deepak12214/cloudstream) | 19 | 0 | Dual subtitles + Google Translate + delay |
| [NivinCNC/cloudstream](https://github.com/NivinCNC/cloudstream) | 7 | 3 | External audio tracks |
| [Tawhid5/cloudstream](https://github.com/Tawhid5/cloudstream) | 11 | 0 | Subtitle fetch scoring/caching |
| [mooncrown35/cloudstream](https://github.com/Mooncrown35/cloudstream) | 33 | 0 | App-wide font picker |
| [ulolol/kaosstream](https://github.com/ulolol/kaosstream) | 21 | 0 | Web client + JVM server with Android stubs and transcode |
| [vijay00git/cloudstream_Off_VJ](https://github.com/vijay00git/cloudstream_Off_VJ) | 5 | 0 | Calendar/planner, Google Calendar sync, widget, TV channel |

Branch-only work: [phisher98 AutoSkip](https://github.com/phisher98/cloudstream/tree/AutoSkip-Into/Outro),
[Wiojelt live zapping](https://github.com/Wiojelt/cloudstream-zapping/tree/live-zapping),
[Jayco993 local player](https://github.com/Jayco993/cloudstream/tree/feature/local-subtitle-file-fixes),
[AryanSingh04 TV channels](https://github.com/AryanSingh04/cloudstream/tree/android-tv-channel-ui),
[ramailo1 Drive sync](https://github.com/ramailo1/cloudstream/tree/feature/google-drive-sync),
[Rey12p7eu per-account plugins](https://github.com/Rey12p7eu/cloudstream/tree/custom-dns),
[AURA theme system](https://github.com/faizanovansa/AURA-STREAM/tree/aura/theme-system),
[cloudflix design system](https://github.com/iAm-an-iA/cloudflix/tree/cloneflix).

## What not to copy

- **Rebrands.** The majority of the 229 ahead forks add no feature: app
  name, icon, splash, colours, package id, bundled providers. `mooncrown04`
  (260 ahead) is almost entirely resource churn; `treen123/Streamflix`,
  `SolonTidakPas/MOVIE-Z`, `LENY-MOVIES`, `VYBE-OTT` and dozens more are
  identity changes.
- **Stale branches copied from upstream.** `Aria2cStream` (60 forks),
  `Merge-with-main` (60), `action-api` (57), `OnlyPlayer` (51),
  `actor-click-animation` (45) are old upstream branches still present in
  forks, not new work. `aniskip` branches date to 2022 and are superseded by
  `phisher98`'s implementation.
- **Reimplementations of existing features.** `fgmitesh`'s dynamic range
  compressor, `okibcn`'s audio selection, and `JelleSThijs`'s video clock all
  overlap features this tree already has (compressor settings, media track
  selection, TextClock in player layouts).
- **Firebase-only profiles** without a local fallback: shipping requires a
  Firebase project, `google-services.json`, and a network dependency for a
  feature that should work offline.
- **Region-locked provider bundles** as a product strategy: useful for a
  regional build, but the provider set is a legal/maintenance liability, not
  an app feature.

## Adoption notes

- **Licensing.** This project is GPL-3.0. `khalsatorrent-droid`'s Dolby
  Vision code is explicitly adapted from NuvioTV (GPL-3.0) and
  `ilhamgusti`'s syncroom SDK is vendored from the syncroom Kotlin SDK; both
  are compatible, but keep the attribution comments. `Sartuck`'s Rust code
  has no licence header in the sampled files; check before reuse.
- **Upstream ABI.** None of these features require changing the public
  plugin API. Player, download and sync features can sit behind
  `@InternalAPI`/`internal` as this project already does.
- **Maintenance cost.** Stremio/Nuvio/Sky bridges, desktop extension
  emulation, and watch-together protocols are the most expensive to maintain.
  Skip-intro, cloud sync, Discover, DASH download and subtitle packs are
  self-contained.
- **Verification.** This project cannot compile locally by policy. Each
  adopted feature needs a JVM-testable core (like the HLS work) and CI as the
  compile proof. The best forks already show the pattern: `itsemon245` ships
  a fake WebDAV server for tests, `reinansantos` has Roku unit tests,
  `imper1aldev` has device acceptance tests.

## Reproduce

The survey used only the GitHub API and public raw files:

```bash
gh api --paginate --slurp 'repos/recloudstream/cloudstream/forks?per_page=100'
gh api 'repos/recloudstream/cloudstream/compare/master...OWNER:BRANCH'
gh api 'repos/OWNER/REPO/branches?per_page=100'
gh api 'repos/OWNER/REPO/git/trees/BRANCH?recursive=1'
```

The raw scan data (1,306 fork records, 229 commit sets, 460 branch records)
lived in the session temp directory and is reproducible with those four
calls.
