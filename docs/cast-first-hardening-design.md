# Cast-First Hardening — Design

**Status:** draft for approval
**Date:** 2026-12-05
**Build target:** versionCode 83 / versionName 4.9.16 (same applicationId + signer)
**Scope:** Google Cast sender (Default Media Receiver). DLNA stays as an automatic fallback, hidden behind Cast in the picker.
**Reference device:** OnePlus 11R (Evolution Android 17) → Sony KD-65X80K (Google TV, Chromecast built-in).

> **Amendment 2026-12-14 - DLNA is gone.** Two later changes remove the fallback this
> document was written around. `feat(cast): make Google Cast the only casting route`
> (#92) made the picker, the scan and the dispatch Cast-only and deleted the DLNA
> fallback functions. `feat(cast): delete the DLNA engine` (#93) deleted
> `DlnaCastEngine`, `DlnaCapabilities`, `CastAutoAdvance`, `TvDevice.Dlna`,
> `isDlnaConnected`, the renderer capability probe and the transport polling. Read
> every "DLNA" cell below as superseded history: the picker offers one device type, a
> link that fails to load is followed by the next mirror up to
> `CastMediaPolicy.MAX_ATTEMPTS` (6) and then a visible error, and the remote, the mini
> controller and the notification drive `RemoteMediaClient` only.

---

## 1. Why

The Cast path works on the happy path, but the code has four verified defects that make real-world casts fail or silently degrade:

| # | Defect | Evidence |
|---|---|---|
| P0-1 | Tracks are attached while media is served direct, against Cast's CORS requirement | `CastHelper.kt:57-69` vs Google "Using Media Tracks" |
| P0-2 | No load timeout and no app-scope media error listener | `CastHelper.kt:125`; `ControllerActivity.kt:258` |
| P1-1 | Subtitle selected in the player is never activated on the receiver | `startCast` has no `activeTrackIds` |
| P1-2 | Next episode + progress saving only run while the expanded controller is open | `ControllerActivity.kt:258-358` |
| P1-3 | Live HLS is declared `STREAM_TYPE_BUFFERED` | `CastHelper.kt:104` |
| P1-4 | Online links skip the codec preflight; MKV is sent to the receiver | `TvCastManager.kt:891-907` |
| P1-5 | Chromecast never becomes `activeDevice`, so manager controls are no-ops on Cast | `TvCastManager.kt:554`, `:1367-1479` |
| P2-1 | Android 17 local-network permission not declared (targetSdk 36 today) | manifest, `libs.versions.toml:70-72` |

---

## 2. Goals

1. Any Cast-capable TV plays every container the Default Media Receiver supports, with subtitles that were selected in the app active from the first frame.
2. No indefinite "connecting": every load either starts or fails within ~15 s with a visible reason.
3. Next episode is already queued on the receiver; progress is saved while the app process is alive and on session end.
4. Android 17 (API 37) local-network permission is handled before the proxy/discovery needs it.
5. DLNA remains an automatic fallback for MKV/AVI/HEVC-TS/AC3 and older TVs, but Cast is the primary UI.

### Non-goals

- Media3 `CastPlayer` / `RemoteCastPlayer` migration.
- Custom Web Receiver (registration + hosting).
- Removing DLNA code.
- New foreground service or a second media notification.

---

## 3. Target architecture

```
UI: player cast button / result page / picker / notification
                         │
                         ▼
        TvCastManager — single source of truth
        (TvDevice, CastStateUi, play/seek/volume/subs/stop)
            │                              │
       DLNA │                              │ Cast
            ▼                              ▼
     DlnaCastEngine              CastSessionMonitor (new)
     (SOAP, polling)             ├─ RemoteMediaClient.Listener
                                 ├─ state mirror → CastStateUi
                                 ├─ progress save (10 s + session end)
                                 ├─ next-episode pre-append at ~85 %
                                 └─ error surfacing
            │                              │
            └──────────────┬───────────────┘
                           ▼
        CastProxyServer + CastProxyService (foreground)
        Range / CORS / PNA / SRT→VTT / HLS rewrite
```

Rules:

- `CastSessionMonitor` is the only component that reads `RemoteMediaClient` for state. `ControllerActivity` becomes UI-only (source switch, subtitle picker).
- Cast load/retry logic stays in `CastHelper`; the monitor never loads the current item.
- One notification: the Cast SDK notification stays. `CastProxyService` only runs when a proxy is actually needed, so direct casts never show a second notification.

---

## 4. Changes by component

### 4.1 `utils/CastHelper.kt`

**`getMediaInfo(epData, holder, index, data, subtitles, forceProxy, isLive)`**

- `proxyMedia = forceProxy || link.referer.isNotBlank() || link.headers.isNotEmpty() || castableSubtitles.isNotEmpty()`
  - Media must be proxied whenever tracks are attached (Google requires CORS on both).
- Filter `SubtitleOrigin.EMBEDDED_IN_VIDEO` — those URLs are backend ids, not fetchable tracks.
- Build a stable `originalSubtitleIndex -> trackId` map; return it (or expose a helper) so the loader can activate the selected track.
- `MediaTrack.Builder(...).setLanguage(sub.getIETF_tag())` when available.
- `streamType = if (isLive) STREAM_TYPE_LIVE else STREAM_TYPE_BUFFERED`.
- `setStreamDuration(knownDuration)` when > 0 and not live.

**`startCast(..., selectedSubtitleIndex: Int = -1, isLive: Boolean = false, attemptToken: Long)`**

- Build `MediaLoadRequestData` with `.setActiveTrackIds(longArrayOf(trackId))` when the selected subtitle is castable.
- Timeout each `PendingResult.await()` with `withTimeout(12_000)`; a timeout counts as a failed attempt.
- Check `attemptToken` before every retry; abort when a newer cast request exists.
- Retry policy: if DLNA fallback is available, keep the 2-link handoff; otherwise try all links (cap 6) before failing.

**`getLocalMediaInfo`**

- Same language + active-track mapping. Local files are already proxied.

### 4.2 `cast/CastSessionMonitor.kt` (new)

App-scope singleton, started by `TvCastManager.onChromecastSessionStarted()` and stopped on `onChromecastSessionEnded()`.

- Registers `RemoteMediaClient.Listener` on the main thread.
- **State mirror** on every status update:
  - `activeDevice = TvDevice.Chromecast(routeId, name, description)`
  - title/subtitle/poster from `MediaMetadata`
  - `isPlaying`, `isBuffering`, `positionMs`, `durationMs`, `volume`
  - `currentSubtitleIndex` from `activeTrackIds`
  - `hasNext`, `episodeId` from `MetadataHolder` (`customData`)
- **Progress save** every 10 s while playing and on pause/end/idle:
  - `DataStoreHelper.setViewPosAndResume(episodeId, position, duration, currentEp, nextEp)`
  - `CastEpisodeResolver.progressPair(...)`
- **Next episode pre-append** (one shot per episode):
  - Trigger at `duration * 0.85` (or immediately if duration unknown).
  - Resolve with `RepoLinkGenerator(listOf(nextEp)).generateLinks(sourceTypes = LOADTYPE_CHROMECAST, isCasting = true)`.
  - `CastHelper.getMediaInfo` → `MediaQueueItem.Builder(mediaInfo).build()` → `queueAppendItem`.
  - Guard with `queuedForEpisodeId`; skip if the queue already has an item after the current one.
- **Error surfacing**: `PLAYER_STATE_IDLE` + `IDLE_REASON_ERROR` → `CastStateUi.errorMessage` + retry action. No silent stops.
- `stop()`: final progress save, remove listener, clear cast state.

### 4.3 `cast/TvCastManager.kt`

- `onChromecastSessionStarted()`: build and set `TvDevice.Chromecast`, start `CastSessionMonitor`.
- `onChromecastSessionEnded()`: stop monitor, save progress, clear `activeDevice`, stop proxy if no DLNA.
- Add Cast branches:
  - `togglePlayPause()` → `client.togglePlayback()`
  - `seekBy()` / `seekTo()` → `client.seek(MediaSeekOptions)`
  - `adjustVolume()` → `client.setStreamVolume(percent / 100.0)`
  - `switchSubtitle()` → `client.setActiveMediaTracks(...)`; update `currentSubtitleIndex`
  - `switchLink()` → reload current item with the chosen mirror at the current position (Cast only)
  - `stopAndDisconnect()` → existing `endCurrentSession(true)`; clear monitor/state
- `castMedia` / `castLocalMedia`: pass `isLive` and `selectedSubtitleIndex` through `PendingCastRequest`.
- Picker ordering: Chromecast devices first, DLNA under an "Other TVs (native player)" section. Remove "Recommended" from DLNA subtitles.
- Fallback: `dlnaHandoffLimitReached` only when at least one DLNA device is known; otherwise try all mirrors.
- Keep the existing load generation token; add one for Cast attempts.

### 4.4 `ui/ControllerActivity.kt`

- Remove next-episode append and progress saving (owned by the monitor now).
- Keep source switch, subtitle picker, skip-next button, text-track style.
- Verify it does not double-append when the monitor already queued the next item.

### 4.5 `cast/CastProxyService.kt`

- No lifecycle change.
- Confirm notification actions call manager methods that now work on Cast.
- Stop action must cancel the notification and clear state for both protocols.

### 4.6 `utils/LocalNetworkPermission.kt` (new)

- `suspend fun ensure(activity: Activity): Boolean`
  - API < 37 → true.
  - API >= 37 → check/grant `android.permission.ACCESS_LOCAL_NETWORK` via `ActivityResultContracts.RequestPermission`.
- Called before starting the proxy (`CastProxyService` / `CastProxyServer.getMediaUrl`) and before DLNA SSDP scan.
- Denied: cast continues only when no proxy is required; otherwise a clear message ("Allow nearby devices to cast this source").
- Manifest: `<uses-permission android:name="android.permission.ACCESS_LOCAL_NETWORK" />`.

### 4.7 UI entry points

- `GeneratorPlayer`: pass `player.isCurrentMediaItemLive` and the current subtitle index into `castMedia`.
- `ResultFragmentPhone` / `TvCastPickerSheet`: Cast-first labels; DLNA section secondary; no behavior change for the route button.
- `TvCastMiniControllerHelper`: keep DLNA-only (the Cast SDK notification is the Cast controller). If we later want one bar for both, the state is already there.

---

## 5. Failure matrix

| Situation | Result |
|---|---|
| No Cast device, DLNA available | Picker shows DLNA under "Other TVs" |
| Connect fails / 8 s timeout | Toast + DLNA fallback if a matching renderer exists |
| Load rejected | Retry same mirror through proxy (if not already), next mirror, DLNA, error |
| Load hangs | 12 s timeout → treated as rejected |
| MKV/AVI/HEVC-TS online | Preflight skips the mirror; DLNA or clear error |
| Subtitle origin = embedded | Skipped; not offered as a Cast track |
| Subtitle selected before cast | Active on the first frame |
| Media origin lacks CORS + subtitles | Media proxied, tracks proxied, CORS + PNA headers |
| Phone proxy unreachable from TV | Direct URLs still cast; subtitle/header streams fail with an explicit message |
| Live HLS | `STREAM_TYPE_LIVE`, no fake duration |
| Mid-play `IDLE_REASON_ERROR` | `errorMessage` + retry action; no silent stop |
| Session ends while controller closed | Monitor stops, progress saved, proxy stopped, state cleared |
| API 37 permission denied | Direct cast still works; proxy-required sources show the reason |

---

## 6. Verification

### Unit

- `CastMediaInfoTest`: proxy decision when subtitles exist; embedded filtering; language; live type.
- `CastActiveTrackTest`: selected index → track id, out-of-range, embedded.
- `CastRetryPolicyTest`: timeout, mirror order, DLNA cap on/off, stale token.
- `CastStateMappingTest`: status → `CastStateUi` (playing/buffering/idle/error, volume, position).
- `CastNextEpisodeGuardTest`: append once, skip when queue already has next, skip movies.
- Existing 315 tests must stay green.

### Device (Sony KD-65X80K)

1. Discovery shows the Sony under Google Cast within 5 s.
2. Cast H.264/AAC MP4; TV plays; notification appears once.
3. Select a subtitle in the player before casting; TV shows it from the first frame; `activeTrackIds` contains the id.
4. Subtitle source from a non-CORS host still plays (proxy path).
5. Seek ±10 s and seekbar; TV position follows.
6. Pause/resume and volume from the phone.
7. Lock the phone for 2 minutes; playback continues; next episode is already queued.
8. Let an episode end; next one starts without touching the phone.
9. Stop cast; TV stops, notification clears, proxy stops.
10. MKV: preflight falls back to DLNA or shows a clear error; no 20 s hang.
11. Dead mirror: error within 15 s.
12. Live HLS: no seekbar, `STREAM_TYPE_LIVE`.
13. App restart while casting: session reattached, icon and state correct.

### Network pre-flight (before code changes)

- Confirm the TV can reach the phone's HTTP proxy on the LAN (`http://<phone-ip>:<port>/...`).
- If the router/phone blocks inbound, subtitles and header-locked sources need a different transport; the direct path is unaffected.

---

## 7. Risks

| Risk | Mitigation |
|---|---|
| TV → phone proxy blocked (AP isolation / firewall) | Test first; explicit error; direct casting unaffected |
| Default Receiver ignores `activeTrackIds` at load | Verify on Sony; fallback to `setActiveMediaTracks` after load |
| Queue URL expiry before the next episode | Pre-append at 85 %, not at load; monitor refresh if still alive |
| Double append (monitor + controller) | Remove append from `ControllerActivity`; guard by episode id |
| Sony codec quirks | Test MP4/H.264/AAC, HEVC-in-MP4, HLS, AC3 |
| Cast SDK 22.1.0 behavior differences | Version is pinned by media3 1.9.3; no upgrade in this build |

---

## 8. Delivery

- Same `applicationId` and signing key; versionCode 83 / versionName 4.9.16.
- APK installed over v15; hash + size recorded in JARVIS memory and the report.
- Report section 18 appended to `cloudstream-analysis-2026-12-04.md`.
- All cast changes remain uncommitted unless requested.
