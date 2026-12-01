# CloudStream Pro

[![CloudStream Pro CI](https://github.com/XKILLER2006Y/cloudstream-pro/actions/workflows/ci.yml/badge.svg)](https://github.com/XKILLER2006Y/cloudstream-pro/actions/workflows/ci.yml)
[![Release APK](https://github.com/XKILLER2006Y/cloudstream-pro/actions/workflows/release.yml/badge.svg)](https://github.com/XKILLER2006Y/cloudstream-pro/actions/workflows/release.yml)
[![Latest Release](https://img.shields.io/github/v/release/XKILLER2006Y/cloudstream-pro)](https://github.com/XKILLER2006Y/cloudstream-pro/releases/latest)
[![Platform](https://img.shields.io/badge/Android-6.0%2B%20(API%2023%E2%80%9336)-3DDC84?logo=android&logoColor=white)](https://github.com/XKILLER2006Y/cloudstream-pro)

**⚠️ Disclaimer:** By default, CloudStream Pro includes **zero built-in video sources**. You must install third-party extensions/repositories to stream content. Built cleanly atop upstream [`recloudstream/cloudstream`](https://github.com/recloudstream/cloudstream) (`v4.9.1` baseline) with major UI, Media3 playback, networking, reliability, and security upgrades.

<p align="left">
  <a href="https://github.com/XKILLER2006Y/cloudstream-pro/releases/latest"><strong>Download Latest Stable Release (v4.9.3)</strong></a> ·
  <a href="https://github.com/XKILLER2006Y/cloudstream-pro/releases/download/pre-release/app-prerelease-release.apk"><strong>Download Rolling Pre-Release</strong></a> ·
  <a href="https://github.com/XKILLER2006Y/cloudstream-pro/releases">All Releases &amp; SHA256SUMS</a>
</p>

<p align="left">
  <a href="https://github.com/XKILLER2006Y/cloudstream-pro/releases/download/pre-release/app-prerelease-release.apk">
    <img src=".github/images/download-cloudstream-pre.png" alt="Download CloudStream Pro Pre-Release" width="430"/>
  </a>
</p>

---

## Screenshots

Captured live on a **OnePlus 11R (Android 17)** running signed CloudStream Pro builds:

<table>
  <tr>
    <td align="center"><strong>Home &amp; Liquid Glass Dock</strong></td>
    <td align="center"><strong>Liquid Glass Studio (Dark)</strong></td>
    <td align="center"><strong>Liquid Glass Settings (Light)</strong></td>
  </tr>
  <tr>
    <td align="center"><img src="docs/screenshots/home-dark.jpg" width="230" alt="Home Hero &amp; Liquid Glass Dock"/></td>
    <td align="center"><img src="docs/screenshots/liquid-glass-dark.jpg" width="230" alt="Liquid Glass Studio Dark"/></td>
    <td align="center"><img src="docs/screenshots/liquid-glass-light.jpg" width="230" alt="Liquid Glass Settings Light"/></td>
  </tr>
  <tr>
    <td align="center"><strong>Search &amp; Provider Latency</strong></td>
    <td align="center"><strong>Title Details &amp; Cast</strong></td>
    <td align="center"><strong>Media3 1080p Player HUD</strong></td>
  </tr>
  <tr>
    <td align="center"><img src="docs/screenshots/search-providers.jpg" width="230" alt="Search &amp; Live Provider Latency"/></td>
    <td align="center"><img src="docs/screenshots/result-page.jpg" width="230" alt="Result Screen"/></td>
    <td align="center"><img src="docs/screenshots/player-hud.jpg" width="320" alt="Media3 Active Player HUD"/></td>
  </tr>
</table>

---

## Table of Contents

- [Screenshots](#screenshots)
- [Original CloudStream vs. CloudStream Pro](#original-cloudstream-vs-cloudstream-pro)
- [What's New & Changed Over Original](#whats-new--changed-over-original)
  - [1. Apple Liquid Glass Design System & UI/UX Overhaul](#1-apple-liquid-glass-design-system--uiux-overhaul)
  - [2. Media3 Player & Self-Healing Playback Engine](#2-media3-player--self-healing-playback-engine)
  - [3. Network Stack, Multi-Tier DoH DNS & Provider Intelligence](#3-network-stack-multi-tier-doh-dns--provider-intelligence)
  - [4. Downloads, Extensions & Android TV Navigation](#4-downloads-extensions--android-tv-navigation)
  - [5. Security, Concurrency & Audit Hardening (Waves 1–4)](#5-security-concurrency--audit-hardening-waves-14)
  - [6. Standalone Signing, Auto-Updates & CI/CD](#6-standalone-signing-auto-updates--cicd)
- [Installation & Verification](#installation--verification)
- [Original CloudStream Documentation & Community](#original-cloudstream-documentation--community)

---

## Original CloudStream vs. CloudStream Pro

| Area | Original (`recloudstream/cloudstream`) | CloudStream Pro (`XKILLER2006Y/cloudstream-pro`) |
| --- | --- | --- |
| **UI & Visual System** | Standard Material views | Toggleable **Apple Liquid Glass** UI (`GlassHelper`, `LiquidGlassNavBar`, Android 12+ GPU blur + KMP Haze), Obsidian Shimmer skeletons, adaptive Light/Dark/AMOLED/Lavender palettes |
| **Playback Decoder Recovery** | Manual decoder toggle on codec failure | **Smart Auto** self-healing decoder escalation (HW → HW+ → SW), DRM guard, and `AudioSink`/`AudioTrack` fallback |
| **Stream Diagnostics & Failover** | Static link list with manual mirror retries | **Ghost Scanner** byte-level HLS/fMP4 validator, in-player HUD source pill, **Fast-Switch Healthy Mirror**, **Stats for Nerds** HUD, and **Cross-Provider Auto-Failover** |
| **Subtitles & Styling** | Basic SSA/SRT decoding; restart required on style changes | Native **libass** renderer with RAM scaling, **live subtitle restyling**, universal charset auto-detection, and smart `IETF` language matching |
| **Next-Episode Transitions** | Loads next episode links only after switching | **Next-Episode Stream Warmup** (pre-buffers at 85% mobile / 95% TV) + **Smart AniSkip & Auto-Binge** countdown |
| **DNS & ISP Bypass** | Single DoH option or plain System DNS | **Resilient Multi-Tier DoH** (`Cloudflare → Google → AdGuard → Quad9 → System`) with L1 LRU cache, TV IPv4 prioritization, and IPv4/IPv6 bogon filtering |
| **Provider Performance** | Equal provider weighting with no latency data | **Provider Intelligence** live benchmarking, search latency badges, health-weighted ranking, and on-demand ping |
| **Downloads & Batch Queue** | Cancels prior batch episode `loadLinks` jobs; stalls on network drops | Isolated non-cancelling **Batch Downloads**, **Auto-Pause / Auto-Resume** via `ConnectivityManager.NetworkCallback`, pre-download server chooser, 64KB buffers |
| **Android TV & Refresh Rate** | Basic D-pad support; manual refresh rate | Strict DPAD focus routing (zero focus traps), **Auto Frame Rate (AFR)** on TV, **120Hz LTPO** on phones, `SurfaceView` HDR10/Dolby Vision, IPTV channel zapping |
| **Security & Reliability** | Raw catches & global HTTP cache sharing | Enforced TLS in probes, isolated insecure HTTP caches, scoped HLS AES-128 key headers, persistent OAuth PKCE state, Waves 1–4 full audit remediation |
| **Updates & Builds** | Upstream prerelease / secrets dependency | Standalone self-signed CI & Release workflows (`cloudstream-pro-4.9.3.apk`, `app-prerelease-release.apk`, `SHA256SUMS.txt`) with built-in updater targeting this repo |

---

## What's New & Changed Over Original

### 1. Apple Liquid Glass Design System & UI/UX Overhaul
- **Toggleable Optical Liquid Glass:** Specular rim gradients, real-time ambient backdrop refraction, floating island bottom dock (`LiquidGlassNavBar`) on Android 12+, and KMP Haze blur surfaces across Compose settings and modal sheets.
- **Adaptive Theme Contrast:** Full Light, Dark, AMOLED, Dracula, and Lavender support across pill badges, speed/compressor/track dialogs, and Resume hero buttons.
- **Obsidian Shimmer & Transitions:** Smooth shared-element poster transitions, zero-latency metadata pre-population, and dark shimmer skeletons while pages load.
- **Richer Browsing Controls:**
  - **Hero Carousel Style** selector on Home.
  - **Quick Card Preview Bottom Sheet** actions: **Instant Play**, **Quick Mark Watched**, and **Hide from Home**.
  - **Dim Completed Media** option to visually dim already-finished movies/series on grids.
  - **Horizontal Poster Layout** option for Search results and Recommendations.
  - **Inline Provider Chips** & active filter badge in Search, plus **Jump to Episode** picker on long series.
- **Onboarding & Gestures:** Interactive **Beginner Tutorial** walkthrough dialog and **Android 14+ Predictive Back** (`enableOnBackInvokedCallback`) support.

### 2. Media3 Player & Self-Healing Playback Engine
- **Smart Auto Decoder Escalation:** Automatically recovers from Media3 codec or `AudioTrack`/`AudioSink` errors across Hardware, HW+, and FFmpeg software decoding with Dolby Vision compatibility scoring and DRM guards.
- **Interactive HUD & Diagnostics:**
  - **Source Pill** inside the player overlay for one-tap mirror switching with live provider attribution and deduplicated non-breaking badges.
  - **Fast-Switch Healthy Mirror** to skip stalled or degraded mirrors seamlessly.
  - **Stream Diagnostics ("Stats for Nerds")** HUD showing live video/audio codecs, resolution, bitrate, frame drops, speed, and buffer telemetry.
- **Native `libass` & Subtitle Engine:**
  - Native ASS/SSA rendering with device-RAM-aware cache scaling (`DeviceMemoryProfile`).
  - Live subtitle appearance updates (`SubtitlesScreen` / `CS3IPlayer`) without tearing down playback.
  - Universal charset detection with BOM/UTF-8 preservation and clean HTML/alignment handling in `CustomSubripParser`.
- **Zero-Wait Continuity:**
  - **Next-Episode Stream Warmup** pre-extracts and warms sockets at 85% progress (throttled to 95% on low-RAM Android TV devices).
  - **Cross-Provider Auto-Failover** with parallelized candidate lookup and Levenshtein title, year, and season/episode matching (`PlayerTitleMatcher`), loop-guarded against bouncing providers.
  - **Smart AniSkip & Auto-Binge** countdown with pause/resume/cancel awareness.
- **Audio, Display & External Players:**
  - **Global Preferred Audio Language** setting with ISO/IETF track matching + `LoudnessEnhancer` **Volume Boost** and **Dynamic Range Compressor** (DRC).
  - **Auto Frame Rate (AFR)** matching for Android TV + **120Hz LTPO** high-refresh-rate selection preserving native physical resolution on phones.
  - **4K HDR10 / Dolby Vision** `SurfaceView` pipeline and adaptive memory/network-aware `LoadControl` + persistent `BandwidthMeter`.
  - **Direct IPTV Zapping** via `PAGE_UP`/`PAGE_DOWN` or `CH+`/`CH-` and a **Recent Live Channels** switcher overlay without stopping active playback.
  - External playback integrations for **MX Player / MX Player Pro** and **REX-Player**, plus **Quality Profile Max File Size** caps.

### 3. Network Stack, Multi-Tier DoH DNS & Provider Intelligence
- **Ghost Scanner Engine:** Concurrent stream RTT prober with byte-level HLS/TS/`fMP4` (`ftyp`/`moof`/`#EXT-X-KEY`) validation, dead-hoster auto-purge, and 2-point playback stall detection.
- **Provider Intelligence & Benchmarking:** Live provider search/load/playback telemetry, latency-sorted streamed movie rankings, on-demand **Providers Ping** test button in Extensions, and filtered empty-query hygiene.
- **Resilient Multi-Tier DoH DNS:** Failover chain across `Cloudflare → Google → AdGuard → Quad9 → System` with zero-allocation L1 cache, oldest-expiry partial eviction, IPv4 preference for broken Android TV IPv6 stacks, and bogon/ISP sinkhole rejection (IPv4 private/loopback/link-local/198.18 + IPv6 ULA `fc00::/7` + IPv4-mapped IPv6).
- **Two-Level Provider & Home Caching:** In-memory + disk home/load caching with plugin reload invalidation and supervisor-isolated homepage category loading (one broken category no longer blanks the whole homepage).

### 4. Downloads, Extensions & Android TV Navigation
- **Reliable Batch & Offline Downloads:**
  - Pre-download server and quality selection dialog.
  - Fixed batch episode queueing so sibling download jobs no longer cancel each other.
  - `DownloadQueueService` **Auto-Pause & Auto-Resume** via `ConnectivityManager.NetworkCallback`, wake-lock safety, and 64KB download buffers.
- **Extensions Manager Upgrades:** Pre-seeded community repositories (`cs-repos` / Phisher), **Download All**, multi-select delete with Select-All toggle, jsDelivr `/refs/heads/` URL normalization, and atomic `.cs3` plugin replacement.
- **Android TV DPAD Polish:** Eliminated focus traps across Home, Search, TV Player, Episode/Source/Tracks overlays, Compose Settings, and Update dialogs, while routing Hero `DPAD_DOWN` directly to the first poster row.

### 5. Security, Concurrency & Audit Hardening (Waves 1–4)
All **4 remediation waves** across `:app`, `:library`, and `:shared` (verified cleanly via unit tests and Android Lint on GitHub Actions):
- Removed unverified TLS bypass (`verify = false`) and 8,000-second timeout bug in provider probes; isolated `ignoreSSL` OkHttp clients from the verified HTTP disk cache.
- Scoped HLS AES-128 encryption key `Authorization`/`Cookie` headers to matching origins with HTTP 2xx + 16-byte key verification.
- Persisted transient OAuth PKCE/state payloads in DataStore across background process kills (`AuthRepo`).
- Eliminated startup `APIHolder` / `LibraryViewModel` race conditions, duplicate Cloudflare bypass loops, stale `cf_clearance` refresh loops, `Matroska` SeekHead loops, torrent cleanup on screen rotation, and Activity/ViewBinding leaks.
- Restored structured concurrency `CancellationException` propagation across `:app`, `:library` extractors/WebView resolver, and `:shared` ViewModels.
- Added Baseline Profiles, declared `VIBRATE` permission (0 Lint Errors), guarded Android 13+ `POST_NOTIFICATIONS` checks, fixed un-themed Service/Worker notification colors, and kept Kotlin compilation at zero warnings.

### 6. Standalone Signing, Auto-Updates & CI/CD
- **Self-Contained Repository:** Detached completely from upstream `recloudstream/secrets` workflows.
- **Automated GitHub Actions (`ubuntu-latest`, JDK 17):**
  - [`ci.yml`](.github/workflows/ci.yml): Compiles `:library`, `:shared`, and `:app`, runs unit tests (`testPrereleaseDebugUnitTest`), runs Android Lint (`lintPrereleaseDebug`), and assembles APK artifacts on every push/PR to `main`.
  - [`release.yml`](.github/workflows/release.yml): Decodes repository signing secrets, builds signed `stableRelease` (`cloudstream-pro-<version>.apk`) and `prereleaseRelease` (`app-prerelease-release.apk`) APKs, generates `SHA256SUMS.txt`, and publishes GitHub Releases automatically on `v*` tags or manual `pre-release` dispatch.
- **Standalone In-App Updater:** [`InAppUpdater.kt`](app/src/main/java/com/lagradost/cloudstream3/utils/InAppUpdater.kt) and [`GithubReleases.kt`](app/src/main/java/com/lagradost/cloudstream3/ui/settings/GithubReleases.kt) check `XKILLER2006Y/cloudstream-pro` directly for both stable and pre-release updates.

---

## Installation & Verification

1. Download **`cloudstream-pro-4.9.3.apk`** (Stable, package `com.lagradost.cloudstream3`) or **`app-prerelease-release.apk`** (Pre-release, package `com.lagradost.cloudstream3.prerelease`) from the [Releases page](https://github.com/XKILLER2006Y/cloudstream-pro/releases).
2. *(Optional)* Verify integrity against **`SHA256SUMS.txt`**:
   ```bash
   sha256sum -c SHA256SUMS.txt
   ```
3. Install via Android package installer or ADB:
   ```bash
   adb install -r cloudstream-pro-4.9.3.apk
   ```
   > **Note:** Both Stable (`com.lagradost.cloudstream3`) and Pre-release (`com.lagradost.cloudstream3.prerelease`) variants can be installed side-by-side. If upgrading over an upstream CloudStream build signed with a different key, install the alternate variant alongside to preserve existing data or back up your settings first.

---

## Original CloudStream Documentation & Community

- Upstream Repository: [`recloudstream/cloudstream`](https://github.com/recloudstream/cloudstream)
- User & Extension Developer Docs: [CloudStream Docs](https://recloudstream.github.io/csdocs/)
- Extension Development Guide: [Getting Started](https://recloudstream.github.io/csdocs/devs/gettingstarted/)
- Discord Community: [Join Discord](https://discord.gg/5Hus6fM)

<a href="https://hosted.weblate.org/engage/cloudstream/">
  <img src="https://hosted.weblate.org/widgets/cloudstream/-/app/multi-auto.svg" alt="Translation status" />
</a>
