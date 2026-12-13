# Changelog

All notable changes to **CloudStream Pro** (`XKILLER2006Y/cloudstream-pro`) are documented in this file.

---

## [4.9.17] - 2026-12-13

### Fixed
- **Subtitle search crash:** TMDB, MAL and AniList sync ids are parsed with `toIntOrNull`, so a provider that returns a non-numeric id no longer crashes the player during a subtitle search.
- **Malformed player links:** `cloudstreamplayer:` URIs are checked for an authority before query parameters are read, and a failing URL decode falls back to the raw authority.
- **Activity leaks:** the home adapter is no longer retained past its view, and the activity-result callback holds its activity weakly.
- **Offline playback intents:** `pos`/`dur` and the standard `position`/`duration` extras are accepted as Long or Int; only internal calls may update watch state.
- **NSFW provider opt-in:** restored the settings switch that writes `enable_nsfw_on_providers_key`. The preference and its reader already existed.

### Changed
- **Upstream audit:** every commit in `upstream/master..main` was checked before porting. The Kodi and Nova players, tunneled playback, software decoding, auto-skip, download failure toasts, `LiveHelper` release and the per-host `CloudflareKiller` lock were already present and were left alone.

---

## [4.9.16] - 2026-12-12

### Added
- **Fork survey features:** auto-skip intro/outro with a cancellable countdown and per-type settings (#46, #48), WebDAV cloud sync for library, history and settings (#41), TMDB Discover with actor filmography (#43, #44), DASH downloads through media3 (#50), a read-only local video library (#54), a today-forward seven-day air schedule (#57), AniList browse filters (#59), LAN/QR remote play in any TV browser (#61) and per-profile extension visibility (#64).
- **Dolby Vision profile 7 to HDR10:** base-layer fallback for TVs without DV7 support (#52).

### Changed
- **Verification baseline:** 1,167 JVM tests (app 586, library 581), Android Lint 0 errors / 308 warnings, both plugin ABI dumps verified, and a 93.9 MB prerelease debug APK.

---

## [4.9.4] - 2026-12-02

### Added
- **Canonical Genre Filter & 3-Tier Discovery (`GenreCatalog`, `GenreDiscoverApi`):**
  - 21 canonical genres with localized labels, multilingual aliases, NFD diacritic normalization, and `"Live Action"` false-positive guard.
  - Up to 2-genre combinations with 5-minute LRU cache, true provider pagination, and parallel speculative **TMDB Discover** fallback (`Discover (TMDB)`).
  - Centralized `"Discover (TMDB)"` card routing in `SearchHelper` so taps from both horizontal Search rows and `"See More"` bottom sheets open `QuickSearchFragment` cleanly.
  - Inline `"Browsing <Genre>…"` loading spinner state, Phone Back-press genre clear before exiting Search, and full TV D-pad focus + `TvLayoutViewBindingParityTest` parity.
- **GitHub Ecosystem & Supply-Chain Hardening:**
  - Added Apple Liquid Glass GitHub Pages showcase & live release hub (`site/index.html` + `pages.yml`).
  - Added CodeQL (`java-kotlin`) SAST scanning, Dependency Review, Dependabot grouped updates, PR auto-labeler, Build Provenance Attestations, `CONTRIBUTING.md`, `SECURITY.md`, `CODE_OF_CONDUCT.md`, and rebranded Issue/PR templates.

### Fixed
- **Stuck Backdrop Blur Fix (`GlassHelper`, `AppContextUtils`):** Tied host `RenderEffect` blur (`DialogBlurController` / `DialogHostBlurHandle`) to window attachment, visibility, and `Dialog.isShowing`, suspending blur on `BottomSheetDialog.ownHide()` and resuming cleanly on `ownShow()` while keeping True GPU Liquid Glass intact across the app.
- **Genre UX Polish (`SearchFragment`):** Prevented the soft keyboard from popping over active genre results on return/rotation, stopped left-clipping of the sticky `× <Genre>` clear pill at index 0, and fixed lifecycle null guard on filter dialog dismissal.

---

## [4.9.3] - 2026-12-01

### Added
- Added live OnePlus 11R screenshot gallery to `README.md`.
- Scoped `release.yml` to build only the targeted flavor (`prereleaseRelease` or `stableRelease`) with `SHA256SUMS.txt`.

### Fixed
- Fixed nullability smart-cast on found releases in `InAppUpdater`.
- Standalone CI & Release pipeline hardening.

---

## [4.9.2] - 2026-12-01

### Changed
- Detached repository workflows cleanly from upstream `secrets` dependencies for standalone signed builds targeting `XKILLER2006Y/cloudstream-pro`.

---

## [4.9.1] - 2026-12-01

### Added
- Baseline standalone **CloudStream Pro** release over upstream `4.9.1`, featuring Apple Liquid Glass UI, Media3 self-healing playback, native `libass`, Ghost Scanner, Multi-Tier DoH DNS, Android TV D-pad focus routing, and Waves 1–4 security & concurrency audit fixes.
