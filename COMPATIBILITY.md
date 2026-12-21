# CloudStream Multi-Device Compatibility & Upstream Parity Matrix

## 1. Multi-Device Compatibility Matrix

| Device Class | Representative Hardware | OS / ABI / Page Size | Glass UI Tier | Media3 Buffer Budget | Coil Memory Cache | Search Concurrency & Timeout | `libass` Subtitle Mode | AOT / Startup Profile |
|---|---|---|---|---|---|---|---|---|
| **Entry Android TV** | **Xiaomi Mi TV 4A** (1 GB RAM, 8 GB Flash, Mali-450) | Android 8.0–9.0 (`minSdk 24`), `armeabi-v7a` | `TV_AURORA` (zero blur, `FLAG_BLUR_BEHIND` cleared, 2dp focus ring, 60 FPS) | **20 MB / 22s** (`CRITICAL_LOW_RAM` via `totalMem <= 1.5 GB`) | **10%** of heap + cleared on `onTrimMemory` | **4** concurrent providers / **8s** timeout | **`CUES`** (native fonts & styling without GL surface overhead) | `profileinstaller 1.4.1` (`baseline-prof.txt` on Android 9+) |
| **Mid-Tier TV / Stick** | **Nvidia Shield 2 GB / FireStick** | Android 9–12, `armeabi-v7a` / `arm64-v8a` | `TV_AURORA` (zero XML/window blur) | **36 MB / 35s** (`CONSTRAINED_RAM` via `totalMem <= 2.5 GB`) | **15%** of heap + `onTrimMemory` trim | **6** concurrent providers / **8s** timeout | **`OVERLAY_OPEN_GL`** (API 28+) / **`CUES`** (< API 28) | `profileinstaller 1.4.1` |
| **Mid-Range Mobile** | Android 11–12 Phones (4–6 GB RAM) | API 30–32, `arm64-v8a` | `FROSTED_LEGACY` (API <31) / `FROSTED_GPU` (`RenderNode` + `RenderEffect`, API 31–32) | **96 MB / 90s** (**48 MB / 45s** on metered) | **25%** of heap | **12** concurrent providers / **10s** timeout | **`OVERLAY_OPEN_GL`** | `profileinstaller 1.4.1` |
| **Modern Mobile** | **OnePlus 11R / Pixel** (8–12 GB RAM, 120Hz) | Android 13–15 (API 33–35), `arm64-v8a` | `LIQUID_HYBRID` (`RenderNode` + chained `RenderEffect` + 1–3 tap AGSL dock, Haze 2.2.0 Compose blur) | **192 MB / 150s** (**48 MB / 45s** on metered) | **30%** of heap | **16** concurrent providers / **10s** timeout | **`OVERLAY_OPEN_GL`** (full animated typesetting + HDR/DV) | `profileinstaller 1.4.1` |
| **Next-Gen Flagship** | **Samsung Galaxy S26 Ultra** (12–16 GB RAM, LTPO 120Hz) | Android 16 (API 36), `arm64-v8a`, 16 KB pages | `LIQUID_HYBRID` + `enableEdgeToEdgeCompat()` + `enableOnBackInvokedCallback` | **192 MB / 150s** (**48 MB / 45s** on metered) | **30%** of heap | **16** concurrent providers / **10s** timeout | **`OVERLAY_OPEN_GL`** | `profileinstaller 1.4.1` (`pageSizeCompat="enabled"` shim for legacy `.so`) |
| **Desktop KMP** | Windows / macOS / Linux (`desktopApp`) | JVM (`jdkToolchain 17`), Skiko `0.150.1` | **Haze 2.2.0** live Skia GPU backdrop blur (`LocalHazeState`) | N/A (JVM shell) | KMP Coil 3 | KMP `shared/` | N/A | JVM JIT |

---

## 2. Upstream GitHub (`recloudstream/cloudstream`) Diff & Issue Audit

| Upstream Item | Upstream Summary | Local Codebase Status | Action / Notes |
|---|---|---|---|
| **Commit `a28e646` (PR #3261)** | Download failure toasts (`error_file_io_toast`, etc.) | **Already Present** | Verified in `DownloadManager.kt` & `strings.xml`. |
| **Commit `998dda9` (#3342)** | `episodeIndex` prev/next increment bug | **Already Fixed** | `PlayerGeneratorViewModel.kt:339` decrements properly on `hasPrev`. |
| **PR #3344** | Strict HTTPS via `network_security_config.xml` for auth/API endpoints | **Already Present** | `app/src/main/res/xml/network_security_config.xml` enforces HTTPS on auth/API hosts while preserving HTTP for legacy video CDNs. |
| **PR #3345** | Search concurrency throttling (`Semaphore`) + per-provider timeout | **Upgraded & Exceeded** | Replaced static `8/16` concurrency with RAM-tier `DeviceMemoryProfile` (`4`–`16`) + `withTimeoutOrNull(8s/10s)` per provider in `SearchViewModel.kt`. |
| **Issue #3352** | Constant OOM crashes on 2 GB RAM Nvidia Shield / low-RAM TVs | **Fixed** | Replaced `availMemMb < 256` heuristic with `totalMem`-aware `DeviceMemoryProfile` (`20 MB` on 1 GB Mi TV 4A, `36 MB` on 2 GB Shield) + Coil `onTrimMemory` cache clearing. |
| **Issue #3348** | Thin low-contrast D-pad focus border on bright TV posters | **Already Stronger** | `outline.xml` already uses a dual-layer `4.5dp` `#CC000000` outer + `3dp` `#FFFFFF` inner focus ring. |
| **PR #3297** | Configurable long-press playback speed (`2x`) | **Already Present** | `DevicePreferenceStore.kt` & `SettingsPlayerScreen` include `tiktokEnabled` / `tiktokSpeed`. |
| **PR #3350** | Optional toggle for background app updates | **Tracked** | Future UX enhancement (`Updates`). |
| **PR #3337** | Compose Homepage UI (early TV PoC) | **Tracked** | Upstream PoC is incomplete; local codebase has full KMP `shared/` theming + Haze 2.2.0 glass foundations ready. |
| **Issues #3349 / #3341** | Independent PIN app lock / Extensions search scroll lock | **Tracked** | Candidates for next feature wave. |
