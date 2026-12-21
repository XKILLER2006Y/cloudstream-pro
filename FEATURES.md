# CloudStream Comprehensive Feature Specification & Architecture Catalog

**Application**: CloudStream 3 / CloudStream 4 (PRE Release)  
**Platform**: Android (Mobile, Tablet, Foldable, Desktop/DeX, Android TV / Google TV, Emulators)  
**Architecture**: Kotlin Multiplatform (KMP), Android Jetpack, Compose UI + Android XML Views Hybrid, Coroutines/Flow, Media3/ExoPlayer  

---

## 1. Executive Overview & System Architecture

CloudStream is a modular, high-performance open-source media streaming and aggregation platform designed for Android devices ranging from handheld smartphones to large-screen Android TV setups. Built without any hardcoded media sources, CloudStream operates on an extensible plugin/repository paradigm where third-party providers dynamically register parsers, scrapers, and extractors at runtime.

```mermaid
flowchart TD
    App[CloudStream Core Architecture]
    App --> UI[UI & Presentation Layer]
    App --> PE[Player & Playback Engine]
    App --> PL[Plugin & Repository Subsystem]
    App --> DL[Download & Offline Engine]
    App --> SY[Sync & Metadata Providers]
    App --> NET[Network & Anti-Blocking Layer]

    UI --> U1[Mobile & Tablet Touch Layout]
    UI --> U2[Android TV & Remote D-Pad Navigation]
    UI --> U3[Compose UI Settings & Dynamic Theming]

    PE --> P1[Media3 / ExoPlayer Core & Custom Subtitle Engine]
    PE --> P2[Live TV / IPTV, Channel Switcher & Zapping]
    PE --> P3[Custom Subtitle Decoder & VideoSkip Engine]

    PL --> L1[Dynamic Dex Classloading]
    PL --> L2[Online/Offline Extension Repositories]
    PL --> L3[Extractor Link Resolvers & Health Auditing]

    DL --> D1[Parallel Multi-Segmented HLS/MP4 Downloader]
    DL --> D2[Foreground Service & Notification Queue]

    SY --> S1[AniList / MAL / Kitsu / SIMKL Scrobbling]
    SY --> S2[OpenSubtitles / Subdl / Addic7ed Fetcher]
    SY --> S3[Local Multi-Profile Watch History & Lists]

    NET --> N1[Cloudflare Turnstile / Clearance Killer]
    NET --> N2[DNS over HTTPS & Custom DoH Resolvers]
```

---

## 2. Media Playback & Player Architecture

### 2.1 Multi-Engine Video Player Core
- **Primary Player Engine (`CS3IPlayer.kt`, `GeneratorPlayer.kt`)**: Built on Google AndroidX Media3 / ExoPlayer with hardware-accelerated video decoding (AVC/H.264, HEVC/H.265, VP9, AV1).
- **Playback Engine**: Media3 / ExoPlayer is the only in-app video engine. External player intents are delegated to installed apps; no secondary native engine bindings are bundled.
- **Audio Dynamic Range Compression (`DynamicRangeCompressor.kt`)**: Night-mode audio processing that boosts quiet actor dialogue while compressing explosive sound effects and loud action sequences.
- **Auto Frame Rate (AFR) & Display Synchronization (`AutoFrameRateHelper.kt`)**: Automatically queries display hardware on Android TV / HDMI and switches refresh rates to match media stream rates (23.976 fps, 24.0 fps, 25.0 fps, 50.0 fps, 59.94 fps, 60.0 fps) eliminating motion judder.
- **Speed Pitch Correction & Variable Playback**: Granular playback speed adjustment from 0.25x to 3.0x with real-time audio pitch preservation.
- **Picture-in-Picture (PiP) (`PlayerPipHelper.kt`)**: Seamless background and floating window playback with interactive controls (play, pause, skip).
- **AspectRatio & Video Resizing**: Fit to screen, Stretch, 16:9, 4:3, Zoom/Crop (eliminates letterboxing on ultrawide mobile screens and 16:9 TVs).

### 2.2 Live TV / IPTV & EPG Streaming Engine
- **HLS/M3U8 Streaming**: Full support for master playlists, variant audio/video renditions, and live transport streams (`.ts`, `.aac`, fragmented `.mp4`).
- **Remote Channel Zapping (`CH+ / CH-`)**: Physical TV remote channel keys immediately switch sequential broadcast channels without returning to the menu.
- **Live Recent Channels Quick Switcher**: Interactive on-screen overlay allowing instant switching between the last watched live streams.
- **2-Tier Auto-Reconnect Fallback**: Automatically recovers and retries live streams when temporary CDN tokens or expired URLs cause socket disconnects.
- **EPG (Electronic Program Guide)**: Live program timeline display showing current show progress, upcoming schedule, and channel metadata.

### 2.3 Automated Intro & Outro Skip Engine (`videoskip`)
- **AniSkip Integration (`AniSkip.kt`)**: Queries crowd-sourced anime opening and ending timestamps to render automatic skip buttons and auto-skip actions.
- **IntroDB Integration (`IntroDbSkip.kt`, `TheIntroDBSkip.kt`)**: Automated intro detection for Western TV shows and mainstream cinema.
- **Configurable Auto-Skip**: Settings to either display an on-screen "Skip Intro" badge or automatically leap over the opening credits without user interaction.

### 2.4 Subtitles & Advanced Captioning Subsystem
- **Custom Subtitle Decoder (`CustomSubtitleDecoderFactory.kt`, `CustomSubripParser.kt`)**: High-performance parser supporting SubRip (`.srt`), Advanced SubStation Alpha (`.ass` / `.ssa`), WebVTT (`.vtt`), and embedded container captions.
- **Online Subtitle Auto-Search**: Automatic subtitle queries across OpenSubtitles.org / OpenSubtitles REST API, Subdl, Addic7ed, SubSource, and Subscene.
- **Styling Customization**: Custom TrueType (`.ttf`) and OpenType (`.otf`) fonts, stroke width, drop shadows, background bounding boxes, caption elevation, character encoding selection (UTF-8, Windows-1256, Shift-JIS, etc.).
- **Subtitles Time Synchronization**: Real-time D-pad / slider offset adjuster (millisecond granularity) to fix desynchronized captions.

### 2.5 Multi-Audio Track Switching & Selection
- **Audio Group Track Matching**: Deterministic track selection honoring preferred audio languages (e.g. English, Japanese Dub, Hindi, Spanish).
- **Track Selection Override Purification**: Automatically purges incompatible audio track override constraints when switching between streams with different track manifests (resolves silent failures on streams like Castle TV).

---

## 3. TV & Leanback Remote D-Pad Navigation

### 3.1 D-Pad Traversal & Focus Integrity
- **Dynamic D-Pad Focus Orchestration (`SearchFragment.kt`, `HomeParentItemAdapter.kt`)**: Reciprocal boundary mapping linking top search controls, type filter chips, and multi-catalogue result rows without dead ends.
- **LinearListLayout Focus Interceptor (`LinearListLayout.kt`)**: Custom layout manager that intercepts boundary navigation events:
  - Left boundary from any first movie card jumps cleanly to the left TV Navigation Rail.
  - Up boundary from catalogue row 0 transitions cleanly to category chips or search bar.
  - Inter-catalogue vertical navigation moves seamlessly between providers without jumping to distant elements.
- **Unbreakable View Update Policy**: Replaces disruptive list clearing (`submitList(null)`) with non-null incremental list updates, ensuring active remote focus is never destroyed when providers load asynchronously.
- **Asynchronous Focus Shielding**: Focus-guidance triggers strictly once per search query; late-arriving provider responses do not pull remote focus away from a user actively browsing.
- **Visual Focus Indicator**: Custom focus ring with smooth scale transitions that clearly indicates the active UI element across all TV screens.

### 3.2 TV Specific Interface Elements
- **TV Navigation Rail**: Left-aligned navigation bar providing quick shortcuts to Home, Search, Library, Downloads, and Settings.
- **Focus Safe Layouts (`homepage_parent_tv.xml`, `fragment_search_tv.xml`)**: Layouts engineered without unfocusable header traps.
- **Voice Search Integration**: On-screen microphone shortcut wired to Android TV speech recognition engines.

---

## 4. Search, Discovery & Content Curation

### 4.1 Hybrid Search Modes
- **Unified Master Search (`isAdvancedSearch = false`)**: Merges all provider results into a single cohesive grid sorted by quality and relevance.
- **Advanced Separated Provider Search (`isAdvancedSearch = true`)**: Groups results into horizontal carousels separated by provider/catalogue (e.g., Sflix, SuperStream, Castle), enabling users to select preferred scraping sources.
- **Fast Fuzzy Suggestions (`SearchSuggestionAdapter.kt`)**: Instant keyword auto-completion with pre-search fill, direct submission, and suggestion history cache.
- **Search History Management**: Recent search queries stored locally with per-account isolation, one-click re-search, and clear history actions.
- **Media Type Filtering Chips**: Instant toggle chips for Movies, TV Series, Anime, Asian Dramas, Cartoons, Documentaries, Livestreams, Torrents, and NSFW.

### 4.2 Home Screen & Recommendation Hub
- **Dynamic Homepage Catalogues**: Configurable multi-row home screen showcasing Trending, Popular, Top Rated, Latest Releases, and Custom Provider Carousels.
- **Resume Watching Row**: Instant access to partially watched movies and series with exact timestamps and visual progress bars.
- **Hero Banner Preview**: Featured content showcase displaying high-resolution backdrops, synopsis, media tags, and direct play buttons.
- **Randomizer Button**: One-click serendipitous media picker for indecisive viewers.

---

## 5. Extensions & Plugin Ecosystem

### 5.1 Dynamic Plugin Architecture (`plugins`)
- **Runtime Dex Loading (`PluginManager.kt`)**: Extensions compile into standalone `.cs3` / `.dex` plugins and load dynamically into the Android runtime without requiring full application updates.
- **Repository Management (`RepositoryManager.kt`)**: Support for adding custom repository JSON endpoints, multi-repository aggregation, and official community manifests.
- **In-App Extension Store**: Browse, search, install, disable, update, and remove plugins directly through the UI.
- **Provider Health Badges (`ProviderHealthHelper.kt`)**: Real-time status indicators revealing whether an extension's scrapers are operational, degraded, or blocked by upstream host changes.

### 5.2 Content & Media Extractors (`ExtractorApi.kt`)
- **Universal Video Host Extractors**: Integrated resolvers for mainstream video hosting platforms (Streamtape, Mixdrop, Doodstream, Vidcloud, Filemoon, Upstream, etc.).
- **Direct Link Extraction**: Resolves multi-quality streams (360p, 480p, 720p, 1080p, 4K HDR), m3u8 playlists, MP4 direct links, and P2P torrent magnets.
- **Custom HTTP Headers & Referrers**: Injects required HTTP headers, custom User-Agents, and cookies into video stream requests to bypass hotlink protections.

---

## 6. Offline Downloads & Queue Management

### 6.1 Multi-Segmented Download Engine (`utils/downloader`)
- **Multi-Threaded Chunking (`DownloadManager.kt`)**: Downloads video files using segmented chunk requests for maximum bandwidth utilization.
- **HLS Segment Downloader**: Fetches and concatenates remote `.ts` transport stream segments into seamless local media files.
- **Background Foreground Service (`VideoDownloadService.kt`)**: Persistent download service with Android notification progress, ETA, pause, resume, and cancel capabilities.
- **Download Queue Orchestration (`DownloadQueueManager.kt`)**: Manages concurrent download limits, automatic retry on network drops, and sequential queuing.
- **External Storage & SAF Routing**: Supports downloading to internal storage, SD cards, USB drives, or custom folders via Android Storage Access Framework (SAF).

---

## 7. Library, Tracking & Account Sync

### 7.1 Multi-Profile Account System (`ui/account`)
- **Local User Profiles**: Independent watch histories, bookmarks, and settings isolated per user profile.
- **Biometric App Lock (`BiometricAuthenticator.kt`)**: Secure profile access using Android biometric fingerprint or device PIN authentication.

### 7.2 Third-Party Scrobbling & Tracking Integrations
- **Anime Tracking**: Bidirectional sync with **AniList**, **MyAnimeList (MAL)**, and **Kitsu** (automatic episode incrementation, status transitions, scores).
- **Western Media Tracking**: Integration with **SIMKL** and **Trakt.tv** for real-time scrobbling of movies and television episodes.
- **Status Categories**: Plan to Watch, Watching, Completed, On Hold, Dropped.

### 7.3 Data Backup & Migration (`BackupUtils.kt`)
- **JSON Data Export**: Full backup containing watch history, bookmarks, plugin settings, and custom repository configurations.
- **Restoration & Merge**: Effortless restoration on new devices with overwrite or merge strategies.
- **Periodic Auto-Backup (`BackupWorkManager.kt`)**: Scheduled background backups to prevent data loss.

---

## 8. Network Resiliency & Anti-Blocking Infrastructure

- **Cloudflare Turnstile & Clearance Bypasser (`CloudflareKiller.kt`)**: Automated cookie capture and challenge resolution using headless webviews to bypass Cloudflare protection layers.
- **DDoS-Guard Killer (`DdosGuardKiller.kt`)**: Automated clearance solver for DDoS-Guard protected endpoints.
- **DNS over HTTPS (DoH) Engine (`DohProviders.kt`)**: Built-in encrypted DNS resolution supporting Google DNS, Cloudflare DNS, AdGuard, Quad9, and custom DoH servers to bypass ISP-level website blockades.
- **Ghost Scanner (`GhostScanner.kt`)**: Probing utility for discovering active mirrors and resolving dead domain redirects.

---

## 9. UI/UX Customization & Theming

- **Modern Hybrid Framework**: Built using Jetpack Compose for modern fluid reactive interfaces and optimized Android Views for high-speed scrollable lists.
- **iOS Liquid Glass Theme**: Translucent frosted-glass cards, specular highlights, and floating island navigation docks.
- **AMOLED True Black**: Deep-black background optimization for OLED/AMOLED mobile and television displays.
- **Material You Dynamic Colors**: Monet palette engine adapting app accents to system wallpaper tones.
- **Poster Aspect Ratio Tweaks**: Customizable card sizes and aspect ratios (Poster, Wide Thumbnail, Landscape, Square).

---

## 10. Diagnostics, Logging & Self-Updating

- **In-App Logcat Viewer (`LogcatAdapter.kt`)**: Real-time internal application and plugin log inspector for debugging scraping failures on device.
- **In-App Updater (`InAppUpdater.kt`, `ApkUpdater.kt`)**: Self-updating mechanism querying GitHub releases with support for both **Stable** and **Prerelease** development channels.
- **Subscription Notification Worker (`SubscriptionWorkManager.kt`)**: Background scheduler alerting users when new episodes of bookmarked series are released.
