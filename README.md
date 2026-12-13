# CloudStream Pro

[![CloudStream Pro CI](https://github.com/XKILLER2006Y/cloudstream-pro/actions/workflows/ci.yml/badge.svg)](https://github.com/XKILLER2006Y/cloudstream-pro/actions/workflows/ci.yml)
[![Release APK](https://github.com/XKILLER2006Y/cloudstream-pro/actions/workflows/release.yml/badge.svg)](https://github.com/XKILLER2006Y/cloudstream-pro/actions/workflows/release.yml)
[![CodeQL](https://github.com/XKILLER2006Y/cloudstream-pro/actions/workflows/codeql.yml/badge.svg)](https://github.com/XKILLER2006Y/cloudstream-pro/actions/workflows/codeql.yml)
[![Latest Release](https://img.shields.io/github/v/release/XKILLER2006Y/cloudstream-pro)](https://github.com/XKILLER2006Y/cloudstream-pro/releases/latest)
[![Downloads](https://img.shields.io/github/downloads/XKILLER2006Y/cloudstream-pro/total?color=0284c7)](https://github.com/XKILLER2006Y/cloudstream-pro/releases)
[![Stars](https://img.shields.io/github/stars/XKILLER2006Y/cloudstream-pro?style=flat)](https://github.com/XKILLER2006Y/cloudstream-pro/stargazers)
[![License: GPL v3](https://img.shields.io/badge/License-GPLv3-blue.svg)](LICENSE)
[![Platform](https://img.shields.io/badge/Android-6.0%2B%20(API%2023%E2%80%9337)-3DDC84?logo=android&logoColor=white)](https://github.com/XKILLER2006Y/cloudstream-pro)

**⚠️ Disclaimer:** By default, CloudStream Pro includes **zero built-in video sources**. You must install third-party extensions/repositories to stream content. Built cleanly atop upstream [`recloudstream/cloudstream`](https://github.com/recloudstream/cloudstream) (`v4.9.1` baseline) with major UI, Genre Discovery, Media3 playback, networking, reliability, and security upgrades.

<p align="left">
  <a href="https://xkiller2006y.github.io/cloudstream-pro/"><strong>🌐 Interactive Showcase &amp; Download Hub</strong></a> ·
  <a href="https://github.com/XKILLER2006Y/cloudstream-pro/releases/latest"><strong>Download Latest Stable (v4.9.17)</strong></a> ·
  <a href="https://github.com/XKILLER2006Y/cloudstream-pro/releases/download/pre-release/app-prerelease-release.apk"><strong>Rolling Pre-Release</strong></a> ·
  <a href="https://github.com/XKILLER2006Y/cloudstream-pro/discussions"><strong>Discussions</strong></a>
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
    <td align="center"><strong>Genre Filter &amp; TMDB Discover</strong></td>
    <td align="center"><strong>Liquid Glass Studio (Dark)</strong></td>
  </tr>
  <tr>
    <td align="center"><img src="docs/screenshots/home-dark.jpg" width="230" alt="Home Hero &amp; Liquid Glass Dock"/></td>
    <td align="center"><img src="docs/screenshots/search-genre-discover.jpg" width="230" alt="Canonical Genre Filter &amp; TMDB Discover"/></td>
    <td align="center"><img src="docs/screenshots/liquid-glass-dark.jpg" width="230" alt="Liquid Glass Studio Dark"/></td>
  </tr>
  <tr>
    <td align="center"><strong>Liquid Glass Settings (Light)</strong></td>
    <td align="center"><strong>Search &amp; Provider Latency</strong></td>
    <td align="center"><strong>Title Details &amp; Cast</strong></td>
  </tr>
  <tr>
    <td align="center"><img src="docs/screenshots/liquid-glass-light.jpg" width="230" alt="Liquid Glass Settings Light"/></td>
    <td align="center"><img src="docs/screenshots/search-providers.jpg" width="230" alt="Search &amp; Live Provider Latency"/></td>
    <td align="center"><img src="docs/screenshots/result-page.jpg" width="230" alt="Result Screen"/></td>
  </tr>
  <tr>
    <td align="center" colspan="3"><strong>Media3 1080p Player HUD</strong></td>
  </tr>
  <tr>
    <td align="center" colspan="3"><img src="docs/screenshots/player-hud.jpg" width="420" alt="Media3 Active Player HUD"/></td>
  </tr>
</table>

---

## Table of Contents

- [Screenshots](#screenshots)
- [Original CloudStream vs. CloudStream Pro](#original-cloudstream-vs-cloudstream-pro)
- [What's New & Changed Over Original](#whats-new--changed-over-original)
  - [1. Apple Liquid Glass Design System & UI/UX Overhaul](#1-apple-liquid-glass-design-system--uiux-overhaul)
  - [2. Canonical Genre Filter & 3-Tier Discovery](#2-canonical-genre-filter--3-tier-discovery)
  - [3. Media3 Player & Self-Healing Playback Engine](#3-media3-player--self-healing-playback-engine)
  - [4. Network Stack, Multi-Tier DoH DNS & Provider Intelligence](#4-network-stack-multi-tier-doh-dns--provider-intelligence)
  - [5. Downloads, Extensions & Android TV Navigation](#5-downloads-extensions--android-tv-navigation)
  - [6. Security, Concurrency & Audit Hardening (Waves 1–4)](#6-security-concurrency--audit-hardening-waves-14)
  - [7. Standalone Signing, Provenance Attestation & CI/CD](#7-standalone-signing-provenance-attestation--cicd)
- [Installation & Verification](#installation--verification)
- [Contributing, Security & Community](#contributing-security--community)

---

## Original CloudStream vs. CloudStream Pro

| Area | Original (`recloudstream/cloudstream`) | CloudStream Pro (`XKILLER2006Y/cloudstream-pro`) |
| --- | --- | --- |
| **UI & Visual System** | Standard Material views | Toggleable **Apple Liquid Glass** UI (`GlassHelper`, `LiquidGlassNavBar`, Android 12+ GPU blur with stuck-blur protection, KMP Haze), Obsidian Shimmer skeletons, Light/Dark/AMOLED/Lavender palettes |
| **Genre Browsing** | Text query only; no unified genre discovery | **21 Canonical Genres** (`GenreCatalog`), up to **2-genre combos**, 3-tier provider discovery with 5-min LRU cache, pagination, and parallel **Discover (TMDB)** fallback |
| **Playback Decoder Recovery** | Manual decoder toggle on codec failure | **Smart Auto** self-healing decoder escalation (HW → HW+ → SW), DRM guard, and `AudioSink`/`AudioTrack` fallback |
| **Stream Diagnostics & Failover** | Static link list with manual mirror retries | **Ghost Scanner** byte-level HLS/fMP4 validator, in-player HUD source pill, **Fast-Switch Healthy Mirror**, **Stats for Nerds** HUD, and **Cross-Provider Auto-Failover** |
| **Subtitles & Styling** | Basic SSA/SRT decoding; restart required on style changes | Native **libass** renderer with RAM scaling, **live subtitle restyling**, universal charset auto-detection, and smart `IETF` language matching |
| **Next-Episode Transitions** | Loads next episode links only after switching | **Next-Episode Stream Warmup** (pre-buffers at 85% mobile / 95% TV) + **Smart AniSkip & Auto-Binge** countdown |
| **DNS & ISP Bypass** | Single DoH option or plain System DNS | **Resilient Multi-Tier DoH** (`Cloudflare → Google → AdGuard → Quad9 → System`) with L1 LRU cache, TV IPv4 prioritization, and IPv4/IPv6 bogon filtering |
| **Provider Performance** | Equal provider weighting with no latency data | **Provider Intelligence** live benchmarking, search latency badges, health-weighted ranking, and on-demand ping |
| **Downloads & Batch Queue** | Cancels prior batch episode `loadLinks` jobs; stalls on network drops | Isolated non-cancelling **Batch Downloads**, **Auto-Pause / Auto-Resume** via `ConnectivityManager.NetworkCallback`, pre-download server chooser, 64KB buffers |
| **Android TV & Refresh Rate** | Basic D-pad support; manual refresh rate | Strict DPAD focus routing (zero focus traps), **Auto Frame Rate (AFR)** on TV, **120Hz LTPO** on phones, `SurfaceView` HDR10/Dolby Vision, IPTV channel zapping |
| **Security & Supply Chain** | Raw catches & global HTTP cache sharing | Enforced TLS in probes, isolated insecure HTTP caches, scoped HLS AES-128 key headers, CodeQL + Dependency Review, signed APKs + **Build Provenance Attestations** |
| **Updates & Builds** | Upstream prerelease / secrets dependency | Standalone self-signed CI & Release workflows (`cloudstream-pro-4.9.17.apk`, `app-prerelease-release.apk`, `SHA256SUMS.txt`) with built-in updater targeting this repo |

---

## What's New & Changed Over Original

### 1. Apple Liquid Glass Design System & UI/UX Overhaul
- **Toggleable Optical Liquid Glass:** Specular rim gradients, real-time ambient backdrop refraction, floating island bottom dock (`LiquidGlassNavBar`) on Android 12+, and KMP Haze blur surfaces across Compose settings and modal sheets.
- **Lifecycle-Safe Sheet Blur (`DialogBlurController`):** Automatically suspends host `RenderEffect` blur whenever a `BottomSheetDialog` hides or navigates into Result, QuickSearch, or Player screens so backdrop blur never sticks.
- **Adaptive Theme Contrast:** Full Light, Dark, AMOLED, Dracula, and Lavender support across pill badges, speed/compressor/track dialogs, and Resume hero buttons.
- **Obsidian Shimmer & Transitions:** Smooth shared-element poster transitions, zero-latency metadata pre-population, and dark shimmer skeletons while pages load.
- **Richer Browsing Controls:** Hero Carousel Style selector, Quick Card Preview bottom sheet actions (Instant Play, Quick Mark Watched, Hide from Home), Dim Completed Media, Horizontal Poster Layout, Jump to Episode picker, Beginner Tutorial, and Android 14+ Predictive Back.

### 2. Canonical Genre Filter & 3-Tier Discovery
- **21 Localized Genres (`GenreCatalog`):** Multilingual alias & NFD diacritic matching (including false-positive guards like ignoring `"Live Action"` for `Action`) ordered dynamically by your active providers.
- **3-Tier Discovery Engine (`SearchViewModel` + `GenreDiscoverApi`):**
  1. Targeted homepage genre rows (with intersection support for **2-genre combinations** like `Action + Comedy` + provider pagination).
  2. Warm homepage cache scan + capped cold probes (with negative caching so providers without genre rows aren't re-probed).
  3. Parallel speculative **Discover (TMDB)** fallback when active extensions return `< 2` matching rows, routing card taps from both horizontal rows and `"See More"` sheets straight into `QuickSearchFragment` (`SearchHelper`).
- **Polished Mobile & TV UX:** Inline `"Browsing <Genre>…"` loading state, sticky `× <Genre>` clear pill at index 0, Phone Back-press clearing active genres before leaving Search, keyboard suppression when returning to active results, and TV D-pad focus + ViewBinding parity.

### 3. Media3 Player & Self-Healing Playback Engine
- **Smart Auto Decoder Escalation:** Automatically recovers from Media3 codec or `AudioTrack`/`AudioSink` errors across Hardware, HW+, and FFmpeg software decoding with Dolby Vision compatibility scoring and DRM guards.
- **Interactive HUD & Diagnostics:** Source Pill for one-tap mirror switching, Fast-Switch Healthy Mirror, and **Stats for Nerds** telemetry HUD.
- **Native `libass` & Subtitle Engine:** RAM-aware cache scaling (`DeviceMemoryProfile`), live subtitle restyling without tearing down playback, and universal charset detection.
- **Zero-Wait Continuity:** Next-Episode Stream Warmup, Cross-Provider Auto-Failover (`PlayerTitleMatcher`), Smart AniSkip & Auto-Binge, Preferred Audio Language + DRC/Volume Boost, AFR + 120Hz LTPO, 4K HDR10/DV `SurfaceView`, IPTV channel zapping, and MX Player / REX-Player integrations.

### 4. Network Stack, Multi-Tier DoH DNS & Provider Intelligence
- **Ghost Scanner Engine:** Concurrent stream RTT prober with byte-level HLS/TS/`fMP4` validation and dead-hoster auto-purge.
- **Provider Intelligence & Benchmarking:** Live provider latency badges, health-weighted ranking, and on-demand Providers Ping test.
- **Resilient Multi-Tier DoH DNS:** Failover chain across `Cloudflare → Google → AdGuard → Quad9 → System` with zero-allocation L1 cache, TV IPv4 prioritization, and IPv4/IPv6 bogon/sinkhole rejection.
- **Two-Level Provider & Home Caching:** In-memory + disk home/load caching with supervisor-isolated homepage category loading.

### 5. Downloads, Extensions & Android TV Navigation
- **Reliable Batch & Offline Downloads:** Pre-download server chooser, non-cancelling batch episode queueing, `DownloadQueueService` Auto-Pause/Resume on network changes, and 64KB buffers.
- **Extensions Manager Upgrades:** Pre-seeded community repositories, Download All, multi-select delete, jsDelivr `/refs/heads/` normalization, and atomic `.cs3` plugin replacement.
- **Android TV DPAD Polish:** Zero focus traps across Home, Search, TV Player, overlays, Compose Settings, and Update dialogs.

### 6. Security, Concurrency & Audit Hardening (Waves 1–4)
- Enforced TLS verification in probes, isolated `ignoreSSL` HTTP caches, origin-scoped HLS AES-128 key headers, persistent DataStore OAuth PKCE state (`AuthRepo`), structured concurrency `CancellationException` safety, and zero Android Lint errors.

### 7. Standalone Signing, Provenance Attestation & CI/CD
- **GitHub Actions Workflows:**
  - [`ci.yml`](.github/workflows/ci.yml): Compiles `:library`, `:shared`, `:app` (debug + `compileStableReleaseKotlin`), runs unit tests + Android Lint, posts a summary table, and uploads APK + report artifacts.
  - [`release.yml`](.github/workflows/release.yml): Builds signed `stableRelease` (`cloudstream-pro-<version>.apk`) and `prereleaseRelease` (`app-prerelease-release.apk`), signs GitHub **Build Provenance Attestations** (`actions/attest-build-provenance`), generates `SHA256SUMS.txt` + auto-categorized notes (`.github/release.yml`), and publishes GitHub Releases.
  - [`codeql.yml`](.github/workflows/codeql.yml), [`dependency-review.yml`](.github/workflows/dependency-review.yml), [`labeler.yml`](.github/workflows/labeler.yml), & [`dependabot.yml`](.github/dependabot.yml): Automated SAST, dependency review, PR auto-labeling, and grouped weekly dependency updates.
  - [`pages.yml`](.github/workflows/pages.yml): Deploys the Liquid Glass showcase site (`site/index.html`) to GitHub Pages.
- **Standalone In-App Updater:** [`InAppUpdater.kt`](app/src/main/java/com/lagradost/cloudstream3/utils/InAppUpdater.kt) and [`GithubReleases.kt`](app/src/main/java/com/lagradost/cloudstream3/ui/settings/GithubReleases.kt) target `XKILLER2006Y/cloudstream-pro` directly.

---

## Installation & Verification

1. Download **`cloudstream-pro-4.9.17.apk`** (Stable, package `com.lagradost.cloudstream3`) or **`app-prerelease-release.apk`** (Pre-release, package `com.lagradost.cloudstream3.prerelease`) from the [Releases page](https://github.com/XKILLER2006Y/cloudstream-pro/releases) or [Showcase Site](https://xkiller2006y.github.io/cloudstream-pro/).
2. *(Optional)* Verify SHA-256 checksum & cryptographic GitHub Build Provenance:
   ```bash
   sha256sum -c SHA256SUMS.txt
   gh attestation verify cloudstream-pro-4.9.17.apk --owner XKILLER2006Y
   ```
3. Install via Android package installer or ADB:
   ```bash
   adb install -r cloudstream-pro-4.9.17.apk
   ```
   > **Note:** Both Stable (`com.lagradost.cloudstream3`) and Pre-release (`com.lagradost.cloudstream3.prerelease`) variants install side-by-side cleanly.

---

## Contributing, Security & Community

- 📖 **Changelog:** [`CHANGELOG.md`](CHANGELOG.md)
- 🤝 **Contributing Guidelines:** [`CONTRIBUTING.md`](CONTRIBUTING.md)
- 🛡️ **Security Policy & Reporting:** [`SECURITY.md`](SECURITY.md)
- 📜 **Code of Conduct:** [`CODE_OF_CONDUCT.md`](CODE_OF_CONDUCT.md)
- 💬 **Community Discussions:** [GitHub Discussions](https://github.com/XKILLER2006Y/cloudstream-pro/discussions)
- 📚 **Upstream Reference:** [`recloudstream/cloudstream`](https://github.com/recloudstream/cloudstream) · [Extension Dev Docs](https://recloudstream.github.io/csdocs/devs/gettingstarted/)

<a href="https://hosted.weblate.org/engage/cloudstream/">
  <img src="https://hosted.weblate.org/widgets/cloudstream/-/app/multi-auto.svg" alt="Translation status" />
</a>
