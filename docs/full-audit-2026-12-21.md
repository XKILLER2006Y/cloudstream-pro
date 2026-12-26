# CloudStream Pro — Full Codebase Audit

- **Date:** 2026-12-21
- **Baseline:** `standalone/main` @ `0f055b9a2d921f7a703f9b4f7c145bb953ff9243` (PR #107 merged)
- **Audit branch:** `audit/full-swarm-2026-12-21`
- **Scope:** `app`, `library`, `shared`, `desktopApp`, Gradle/CI/release, docs, manifest, tests
- **Method:** area-by-area read-only review (player, cast, result/shell, UI, network, data/plugins, library, cross-cutting, CI), followed by source verification of every item that is marked verified below
- **Constraint:** no local Gradle/Android build; all compile/test/lint feedback comes from GitHub Actions
- **Out of scope / not re-reported:** accepted risks in [`docs/verification-baseline.md`](verification-baseline.md), and anything that requires downloading, decompiling or reverse-engineering proprietary OTT APKs

## Severity legend

| Level | Meaning |
|---|---|
| **P1** | Data loss, credential exposure, crash/ANR, feature completely broken, or a security boundary bypass |
| **P2** | Common-path correctness, lifecycle/leak, reliability or meaningful performance regression |
| **P3** | Edge case, polish, documentation, or enhancement |
| **ENH** | Explicit performance/UX enhancement rather than a defect |

## Status legend

| Mark | Meaning |
|---|---|
| ✅ | Code-verified during this audit (exact lines read) |
| ◐ | Reported by the area audit and spot-checked; fix should still start with a focused test |
| ○ | Reported with evidence, not individually reproduced yet |

---

## 1. Executive summary

**152 findings** were logged: **25 P1**, **82 P2**, **45 P3/ENH**.

The recurring themes are:

1. **Cancellation is swallowed in several hot paths.** `catch (Exception)` around `cancel()`/`Job` work converts normal cancellation into a failure, a retry backoff, or a state write. This affects cast auto-next, cloud sync, download start and the testing screen.
2. **Long sessions retain state that is never bounded.** The tracker cache, subtitle ZIP extraction, backup reads, notification artwork jobs, settings search index and home previews all grow or re-run without a hard bound.
3. **Lifecycle ownership is split between static singletons and Activities.** `LocalNetworkPermission`, `BackupUtils.restoreFileSelector` and the Cast session listener are the main offenders; they leak Activities or stop working after a pause/destroy.
4. **Cast reliability still has session-lifecycle gaps after #107.** Queue-append cancellation (CS-11), cancelled job state reset, main-thread `ContentResolver` I/O in local casting (XC-14), fail-open probing (XC-15), a lock held across an 8-second probe (XC-16) and off-main SDK dispatch (XC-18) are all logged; CS-03/CS-11/XC-14/XC-15/XC-18 are in the fix batches.
5. **Release integrity is good but not complete.** Signing and provenance are verified; tag/version/ancestry validation, action SHA pinning and least-privilege release jobs are still missing.
6. **The result/detail flow has high-impact correctness and security bugs** (OAuth deep-link token injection, `CustomMedia` play no-op, action-ID collision, `csshare:` argument order, skip-loading empty result, and missing load generation), most of which are fixed in this audit's PR series.
7. **Release publication trusts the tag too much.** A pushed `v*` tag (including a `-beta` tag) can publish unreviewed commits from a side branch as `--latest`, and a `v4.9.18` tag on a 4.9.17 tree produces a mismatched artifact name.

### Top 41 to fix first

| # | ID | Why it matters |
|---|---|---|
| 1 | PL-01 | Playback errors log auth headers/cookies/signed URLs to logcat |
| 2 | RS-01 | OAuth deep link lets any app/web page inject an attacker token (login CSRF) |
| 3 | AUD-03 | “Skip loading” can hand the player zero links after links were already found |
| 4 | AUD-04 | Overlapping result loads can overwrite state or auto-play stale data |
| 5 | AUD-01 | Continue-watching long-press Play opens metadata instead of playback |
| 6 | AUD-02 | `csshare:` deep links pass title as URL and URL as provider |
| 7 | RS-02 | “Play in app” does nothing for `TvType.CustomMedia` |
| 8 | CS-11 | Cancelled cast auto-next is recorded as a failure and delays the next retry |
| 9 | CS-01 | Cast session end is missed while the Activity is paused, leaking the proxy service |
| 10 | CS-03 | TV-initiated disconnect discards the last known playback position |
| 11 | XC-01 | Update dialog runs `getprop` + `waitFor()` on the main thread (ANR) |
| 12 | XC-02 | Cloud-sync snapshot/apply race can revert local edits |
| 13 | XC-04 | Static `LocalNetworkPermission` launcher retains every `MainActivity` |
| 14 | XC-06 | Backup launcher race + unbounded `readText()` (OOM) |
| 15 | XC-05 | Cancel during queue start is ignored and the download continues |
| 16 | PL-02 | Opening the player on TV permanently flips the shared `duration_mode` preference |
| 17 | PL-03 | Error recovery mutates the shared `ExtractorLink.type` |
| 18 | PL-04 | Decoder/DRM errors blacklist healthy mirrors and poison provider ranking |
| 19 | UI-03 | Library search permanently overwrites the saved sort mode |
| 20 | UI-01 | Nested homepage “load more” refreshes every section and can get stuck |
| 21 | F-02 | Extractor matching accepts lookalike hosts (`example.com.evil.test`) |
| 22 | REL-01 | A `v*` tag can publish a differently-versioned build from a non-main commit |
| 23 | REL-04 | A pushed `-beta`/side-branch tag publishes as `--latest` stable without CI |
| 24 | SEC-02 | `SIMKL_CLIENT_SECRET` is compiled into every APK |
| 25 | DS-01 | Remote sync data can inject sensitive/local-only keys or wrong types |
| 26 | XC-14 | Local cast queries `ContentResolver` on the UI thread, twice |
| 27 | XC-15 | A throwing stream probe is reported as playable, so dead mirrors load on TV |
| 28 | XC-17 | Malformed HLS manifest attributes throw and break extraction/downloads |
| 29 | XC-18 | Auto-advance touches Cast SDK/state from `Dispatchers.IO` |
| 30 | F-01 | WebViewResolver sends POST XHRs with an empty body |
| 31 | NET-08 | HLS 5xx/429 responses are accepted as media bytes (silent corruption) |
| 32 | NET-11 | OpenSubtitles password is persisted in plaintext in `AuthToken.payload` |
| 33 | NET-10 | Torrent stream URLs encode spaces as `+`, breaking most multi-file torrents |
| 34 | NET-12 | Resilient DNS rejects LAN `172.16/12` targets its local exemption omits |
| 35 | NET-17 | User-paused downloads resume after service/process recreation |
| 36 | UI-11 | Account switch keeps querying the previous account's library provider |
| 37 | LIB-01 | Extractor false-success suppresses the raw-link fallback and leaves no playable source |
| 38 | LIB-02 | `AtomicMutableList` silently drops standard mutable-list operations |
| 39 | LIB-07 | WebView charset regex corrupts MIME/charset for multi-parameter `Content-Type` |
| 40 | LIB-04 | Update install proceeds when the GitHub digest is absent or malformed |
| 41 | UI-12 | Cleared search repopulates from in-flight results |

---

## 2. Player and playback

| ID | Sev | Status | Location | Impact | Recommended fix |
|---|---|---|---|---|---|
| PL-01 | P1 | ✅ | `app/src/main/java/com/lagradost/cloudstream3/ui/player/GeneratorPlayer.kt:1914-1926` | `playerError` logs the full URL, `headers.toString()` and referer. Extractor headers commonly carry `Authorization`, `Cookie` or signed tokens. | Log host/path without query, header **names** only, provider and error class. Add `redactUrl`/`redactHeaders` helpers and test them. |
| PL-02 | P2 | ✅ | `ui/player/PlayerView.kt:232, 476-477, 486, 997-998` | `setRemainingTimeCounter(durationMode || isLayout(TV))` writes `duration_mode=true` through the preference delegate. Opening the player once on TV changes phone/tablet behaviour permanently. | Split view state from persisted preference. Only click listeners persist; TV default applies to view state only. |
| PL-03 | P2 | ✅ | `ui/player/CS3IPlayer.kt:1816-1830` | Recovery does `activeLink.type = M3U8` on the shared `ExtractorLink`, so ranking/source dialog and later retries see a corrupted model. | Retry with `activeLink.copy(type = M3U8)` or an explicit format override; add DASH second attempt. |
| PL-04 | P2 | ✅ | `ui/player/GeneratorPlayer.kt:1883-1912`; error emission `CS3IPlayer.kt:1844-1875, 1933-1949` | Every playback error runs `addError`, `GhostScanner.putProbeResult(isDead = true, score = -100_000)` and `ProviderHealthHelper.recordResult(success = false)`, including decoder/DRM/audio-sink failures. Healthy mirrors get blacklisted for device-side problems. | Classify `PlaybackException.errorCode`/cause before penalizing. Skip dead-marking/provider penalty for decoder, DRM and audio-sink errors. Extract a pure classifier and test the matrix. |
| PL-05 | P2 | ✅ | `ui/player/RepoLinkGenerator.kt:129-141, 147-150, 179-193, 250-258, 272-277` | `clearCache` clears the cache while an older in-flight extraction can still write links and set `saturated`, so stale/partial results repopulate the cache and later calls return early. | Add a per-`cacheKey` generation counter; only the current generation may write cache/saturation; always remove or replace in-flight entries deterministically. |
| PL-06 | P2 | ✅ | `ui/player/source_priority/ProfilesAdapter.kt:25, 169-173`; `QualityProfileDialog.kt:64-66, 140-145` | `currentItem` starts `null`, `usedProfile` is ignored, and “Use” only acts inside `getCurrentProfile()?.let`. Pressing Use with the active profile selected does nothing. | Resolve `currentItem` from `usedProfile` after `submitList`; fall back to `usedProfile` in `getCurrentProfile`; sync the outline state. |
| PL-07 | P3 | ✅ | `ui/player/PlayerDataSourceFactory.kt:218-234` | The existing `SimpleCache` is returned regardless of the requested size, and is never closed. Changing the cache-size setting (including disabling it) has no effect until process restart. | Store the configured size with the cache; close/recreate on mismatch; release on `cacheSize <= 0`. |
| PL-08 | P3 | ✅ | `ui/player/CS3IPlayer.kt:395-421` | When an explicit track `id` is missing, the code falls through to `setMaxVideoSize`, silently selecting a different track. | Apply the size cap only when `id == null`; otherwise keep the current selection or report failure. |
| PL-09 | P3 | ✅ | `ui/player/PlayerGeneratorViewModel.kt:176-192, 200, 219`; `CS3IPlayer.kt:423-429` | `sortLinks` cache key omits the preferred audio language even though scoring uses it. Changing audio language does not re-rank mirrors. | Include normalized preferred/provider language in `cacheKey`, or clear the sorted cache when the preference changes. |
| PL-10 | P3 | ◐ | `ui/player/PlayerNotificationFactory.kt:144-177` | Every notification refresh starts an uncancellable 10-second preview-polling job. Old jobs keep calling `onBitmap` on stale notifications/players. | Keep one in-flight job; cancel on player change and on newer request; check a generation token before callback. |
| PL-11 | P3 | ✅ | `ui/local/LocalLibraryScanner.kt:12-14, 33-59` | `MAX_FILES` only counts video files. A folder with thousands of non-video files/nested directories still scans unbounded on slow SAF providers. | Count every visited entry against `MAX_FILES`; set `truncated` when exceeded. |
| PL-12 | P3 | ◐ | `ui/player/PlayerGeneratorViewModel.kt:449-475, 478-510` | Blocking `call.execute()` prewarm is not cancelled when `preloadJob` is cancelled/replaced, and the first callback link is warmed regardless of ranking. | Use `enqueue`/`suspendCancellableCoroutine` with `invokeOnCancellation { call.cancel() }`; warm the top-ranked link. |

---

## 3. Google Cast and QR/LAN fallback

| ID | Sev | Status | Location | Impact | Recommended fix |
|---|---|---|---|---|---|
| CS-01 | P1 | ✅ | `MainActivity.kt:661-696, 700-730, 1273-1283`; `cast/TvCastManager.kt:271-277`; `cast/CastSessionMonitor.kt:227-230` | The Cast session listener is added in `onResume` and removed in `onPause`. If the TV disconnects while the app is backgrounded, session-end cleanup never runs: stale device/playing state, proxy service, wake/Wi-Fi locks and notification persist. | Register one app-scoped session listener owned by `TvCastManager`; reconcile actual session state on resume. |
| CS-02 | P1 | ✅ | `ui/player/GeneratorPlayer.kt:3667-3676`; `cast/RemotePlayQrDialog.kt:37-91`; `cast/CastProxyService.kt:52-63, 156-176`; `cast/CastProxyServer.kt:374, 407-442, 523, 610-613` | “Play in TV browser” starts a foreground service, 6-hour wake lock, Wi-Fi lock and LAN server. Dismissing the QR or never scanning it leaves all of that running. A null Wi-Fi IP also leaves the server registered. | Idle-expire browser sessions; stop service/server on expiry or dismiss when no request was seen; roll back registration when URL generation fails. |
| CS-03 | P2 | ✅ | `cast/TvCastManager.kt:303-344, 1212-1225`; `cast/CastSessionMonitor.kt:127-155, 332-368` | `onChromecastSessionEnded` clears state without saving progress; `stop()` force-save returns early when `mediaInfo`/`mediaStatus` is already null. TV-initiated disconnect loses the last position. | Save from the last `StateFlow` snapshot before clearing; cache last-known position/duration so a null status still saves. |
| CS-04 | P2 | ◐ | `cast/CastProxyServer.kt:152-158, 767-779, 793, 1719-1724` | `/debug` is served to any loopback client, keeps request paths/tokens in a 120-line trace, and responses allow `Access-Control-Allow-Origin: *` plus private-network access. A local app or web page can read live stream tokens. | Compile `/debug` out of release builds, redact tokens, require a per-process secret header, and remove wildcard CORS/PNA on debug routes. |
| CS-05 | P2 | ◐ | `cast/CastProxyServer.kt:397-405, 1186-1194, 1377-1393, 1704-1716` | HLS allowlisting is host-only and every playlist/final URL host is added. The original link's cookies/Authorization/Referer are forwarded to those hosts, so a malicious playlist can exfiltrate credentials. | Strip `Cookie`, `Authorization` and `Proxy-Authorization` when the target host differs from the original; pin scheme/host/port or require explicit redirect allowlisting. |
| CS-06 | P2 | ◐ | `cast/CastProxyServer.kt:175-184, 189, 701-743, 1816-1829` | Fixed 32-thread pool with `SynchronousQueue`; header reads have a 60-second per-read timeout but no overall deadline. 32 trickling sockets can exhaust the pool and block TV playback. | Enforce an overall header deadline (e.g. 10 s), lower per-read timeout, close partial requests at the deadline. |
| CS-07 | P3 | ✅ | `cast/TvCastManager.kt:505-512, 791-798, 842-849`; `utils/LocalNetworkPermission.kt:51-68` | The `Boolean` result of `LocalNetworkPermission.ensure` is ignored. On API 37, denial still dispatches cast/scan, producing a generic socket failure. | Branch on `granted`; on false set a permission-specific error and stop scanning/state changes. |
| CS-08 | P2 | ◐ | `cast/TvCastManager.kt:789, 840, 873, 886-908, 978-1000, 1037-1038` | A single `pendingCastAction` slot silently overwrites requests; `lastCastRequest` is set before dispatch validation and can stay stale when dispatch returns false. Rapid taps can drop a request or double-load. | Serialize with a request ID/token; set `lastCastRequest` only after acceptance; reject or explicitly supersede the old request. |
| CS-09 | P2 | ◐ | `cast/TvCastControllerActivity.kt:145-150`; `cast/CastStateMapper.kt:67-88`; `cast/TvCastManager.kt:1103-1108` | The controller finishes whenever `!isMediaLoaded`, so an early cast failure closes it and hides the error/source/subtitle controls. | Keep it open while `activeDevice != null`, `errorMessage != null` or `isBuffering`; close only on real session loss. |
| CS-10 | P3 | ◐ | `cast/CastProxyService.kt:124-128, 142-154`; `cast/CastProxyServer.kt:219-232` | `onDestroy` releases locks but never stops `CastProxyServer`. An independent `stopService` leaves the LAN listener and session tokens alive. | Give the proxy one owner; stop/ref-count the server on service destruction when no session needs it. |
| CS-11 | P3 | ✅ | `cast/CastSessionMonitor.kt:180-196, 370-450` | `enqueueNext` catches `Exception` around a cancellable job. `onNewCastLoad` cancels the job and resets failure state, then the cancellation handler calls `noteQueueFailure`, incrementing `queueFailures` and delaying the new load's auto-next. | Catch `CancellationException` first and rethrow; guard state writes with a load generation/job identity. |
| CS-12 | P3 | ◐ | `cast/TvCastManager.kt:127, 210-213, 260-263, 910-935` | Watchdog runs on `Dispatchers.IO`, checks session nullness, then toasts/calls back on main without setting `errorMessage` or clearing `lastCastRequest`. A session that starts just after the check can produce a false failure toast. | Serialize watchdog and session-start handling with a request token; set error state and clear the request before one toast. |

---

## 4. Result/detail flow and app shell

| ID | Sev | Status | Location | Impact | Recommended fix |
|---|---|---|---|---|---|
| AUD-01 | P1 | ✅ | `ui/result/ResultFragment.kt:42-43`; `ui/search/SearchAdaptor.kt:19-24`; `ui/home/HomeParentItemAdapterPreview.kt:273-280`; `ui/home/HomeViewModel.kt:488-491`; `ui/search/SearchHelper.kt:69-75` | `START_ACTION_RESUME_LATEST = 1` collides with `SEARCH_ACTION_SHOW_METADATA = 1`. Continue-watching long-press Play opens the metadata popup. `START_ACTION_LOAD_EP = 2` also collides with `SEARCH_ACTION_PLAY_FILE`. | Send `SEARCH_ACTION_PLAY_FILE` from the preview adapter, or replace raw IDs with distinct sealed types. Add a routing test. |
| AUD-02 | P1 | ✅ | `MainActivity.kt:408-421`; `utils/AppContextUtils.kt:780-788` | `csshare:` calls `loadResult(sharedTitle, sharedUrl, "")` while the signature is `(url, apiName, name)`. Provider resolution fails or opens the wrong page. | Resolve provider from `sharedUrl`, call `loadResult(sharedUrl, apiName, sharedTitle)`; reject non-http(s) schemes. Extract share parsing to a pure helper and test it. |
| AUD-03 | P1 | ✅ | `ui/result/ResultViewModel2.kt:913-943, 984-987`; `ResultFragment.kt:455-461` | `latestLinks` is only assigned when the inner job completes normally. `skipLoading()` cancels the inner job, so `work(latestLinks)` runs with the initial empty result even though links were already emitted. | Own the accumulators in the outer loader; on skip, cancel the inner job and invoke `work` with the partial snapshot. Test one emitted link + skip. |
| AUD-04 | P1 | ✅ | `ui/result/ResultViewModel2.kt:144-161, 2485-2601`; `ResultFragmentPhone.kt:651-654`; `MainActivity.kt:975-980` | `load()` launches an untracked `ioSafe` job with no generation check. `clear()` only aborts prewarm and clears `currentResponse`; it does not cancel loads/link jobs/trailers/auto-start. An older completion can overwrite page/episodes or auto-play stale data. | Add `loadJob` + generation counter; cancel previous in `load()` and all in `clear()`; verify generation/isActive before every post and auto-start. |
| AUD-05 | P2 | ◐ | `MainActivity.kt:492-501, 937-943, 975-980, 1660-1682` | Dismissing a loading preview only nulls the popup and calls `viewModel.clear()`. Cancellation relies on the `page == null` observer, so a late success can reopen the dismissed dialog. | Cancel `lastPopupJob` and clear `lastPopup`/binding synchronously in the dismiss listener; pair with the AUD-04 generation guard. |
| AUD-06 | P2 | ◐ | `ui/result/ResultViewModel2.kt:328-398, 1667-1683, 1973-2028, 2035-2037` | TV episodes are sorted but anime episodes keep provider/map order. `getRanges` and `subList` assume ascending episode numbers, producing wrong bucket boundaries and range labels. | Sort each `EpisodeIndexer` list by episode number before storing/ranging; preserve provider index separately. |
| AUD-07 | P2 | ◐ | `ui/result/ResultViewModel2.kt:1331-1338, 2384-2397`; `ResultFragment.kt:148-151` | `START_ACTION_RESUME_LATEST` scans from the start and uses only position/duration, ignoring `VideoWatchState.Watched`, the autostart season/episode and the saved resume target. Manual watched state or jumping ahead resumes episode 1. | Resolve from saved resume/last-watched semantics; skip watched episodes; respect sorted/ranged order. |
| AUD-08 | P2 | ◐ | `ui/result/ResultFragmentPhone.kt:1617-1635` | Jump-to-episode falls back to the first range when the target is missing, changes range, and still shows “jumped”. | Remove the fallback; require an exact containing range and existing episode; otherwise show `episode_not_found`. |
| AUD-09 | P2 | ◐ | `ui/result/ResultViewModel2.kt:1275-1288` | Reload-episode launches an untracked `ioSafe`, discards the result, and immediately toasts success. Repeated taps run parallel reloads and failures still claim success. | Track/cancel the reload job, await the result, update link state, and toast only on success with failure feedback. |
| AUD-10 | P2 | ◐ | `ui/result/ResultFragmentTv.kt:80-89, 749-762, 845-863`; `ResultViewModel2.kt:1181-1183` | Each synopsis emission creates a new `AlertDialog` without dismissing the previous one; description dialogs are untracked. `onDestroyView` dismisses only popup/loading dialogs. | Retain and dismiss synopsis/description dialogs; dismiss all in `onDestroyView` or use `DialogFragment`. |
| AUD-11 | P2 | ◐ | `ui/result/ResultViewModel2.kt:1343-1371, 1867-1869`; `ResultFragmentTv.kt:549-553` | Mark-watched-up-to filters by the currently displayed `dubStatus` instead of the list containing the clicked episode. Clicking an episode from another dub/season marks the wrong subset or nothing. | Find the `EpisodeIndexer` containing `click.data.id`, then mark within that same dub/season; report a missing target. |
| AUD-12 | P3 | ◐ | `ui/result/ResultViewModel2.kt:1331-1341, 1734-1752`; `ResultFragmentPhone.kt:469-472` | `reloadEpisodes()` returns early when `currentIndex`/`currentRange` is null, before posting `_episodes`/`_movie` and `postResume()`. Watch-state changes can leave stale/loading UI. | Resolve selection with an explicit empty fallback; always publish terminal resources and resume state; guard only slicing. |
| RS-01 | P1 | ✅ | `MainActivity.kt:313-341`; `syncproviders/AuthAPI.kt:192-193`; `providers/AniListApi.kt:53-65`; `providers/SimklApi.kt:1135-1148`; `ui/account/AccountSelectActivity2.kt:196-214`; `ui/WebviewFragment.kt:49-67` | `handleAppIntentUrl` accepts any string containing `cloudstreamapp`; `isValidRedirectUrl` is only `url.contains("/$identifier")`; AniList reads `access_token` without state and Simkl accepts any `code` when no login was initiated. Any app or a WebView navigation can silently log the user into an attacker's account. | Require `scheme == APP_STRING` and an exact authority/path match; stop routing `http(s)` WebView URLs through auth handling; require a pending OAuth payload/state for AniList and Simkl; parse and compare scheme/authority in `isValidRedirectUrl`. Add JVM tests for accepted/rejected redirects and missing-state login. |
| RS-02 | P1 | ✅ | `ui/result/ResultViewModel2.kt:1305-1329` | `ACTION_PLAY_EPISODE_IN_PLAYER` has a `TvType.CustomMedia` branch that calls `generateLinks(..., callback = {}, subtitleCallback = {})` and returns. No player is navigated to and the links are discarded, so tapping Play (the default action) does nothing for CustomMedia providers. | Navigate to `GeneratorPlayer` as in the normal branch, or pass links/callbacks to the CustomMedia player flow. Add an action-dispatcher test asserting every play action reaches a player. |
| RS-03 | P2 | ◐ | `ui/result/ResultFragmentPhone.kt:135-204`; `ui/settings/utils/DirectoryPicker.kt:43-70` | `pendingPathActions` is a plain deque field on the fragment. If the activity is recreated while the folder picker is open, the result arrives at a new fragment with an empty deque; queued downloads are silently dropped. | Move the pending queue into a ViewModel/`SavedStateHandle`; drain it from the picker callback. Test queue → recreation → picker result. |
| RS-04 | P2 | ◐ | `ui/result/ResultViewModel2.kt:2379-2419` | Also reported as AUD-07: `START_ACTION_RESUME_LATEST` only scans the current range and ignores `VideoWatchState.Watched`. If the range is fully watched, nothing plays; a marked-watched episode with zero position can replay. | Same as AUD-07: resolve from saved resume/last-watched and scan across ranges skipping watched episodes. |
| RS-05 | P2 | ◐ | `ui/result/ResultFragmentTv.kt:297, 684-712, 766-818, 820-887` | `comingSoon` is a local `var`; the `movie`/`episodes` observers are registered before the `page` observer that sets it. On view recreation with cached LiveData, Play/Episodes become visible and focused for a coming-soon title, and the later page observer does not hide them. | Derive `comingSoon` from `page.value` inside those observers or register `page` first; re-apply visibility/focus whenever it changes. Test recreation with cached coming-soon data. |
| RS-06 | P2 | ◐ | `ui/result/ResultFragmentPhone.kt:1597-1641` | Also reported as AUD-08: jump-to-episode falls back to the first range and reports false success. | Same as AUD-08. |
| RS-07 | P2 | ◐ | `ui/result/ResultViewModel2.kt:947-982`; `utils/SingleSelectionHelper.kt:298-329`; `ui/result/ResultFragment.kt:384-418` | `acquireSingleLink`/`acquireSingleSubtitle` always open the selection sheet even when extraction returned zero links/subtitles, showing an empty bottom sheet with no error. | Check `options.isEmpty()` and show a “no links/subtitles found” message/log; test the empty-result branch. |
| RS-08 | P3 | ◐ | `ui/result/SyncViewModel.kt:129-161, 196-205`; `ResultFragmentPhone.kt:1458-1464` | `setEpisodesDelta` and `modifyMaxEpisode` return/no-op when `watchedEpisodes` is null, so the sync `+`/`-` buttons do nothing for entries with no watched count. | Treat null as 0 with the existing lower/upper clamps; add `SyncViewModel` tests. |
| RS-09 | P2 | ◐ | `ui/result/ResultFragment.kt:325-364`; `ResultFragmentPhone.kt:503, 617-625`; `ResultFragmentTv.kt:283-295`; `MainActivity.kt:2151-2153` | `getStoredData()` mutates `arguments` in place and consumes `START_ACTION_BUNDLE`. If the process dies after the view is created but before auto-start, the restored fragment has no start action and does not auto-play. | Make `getStoredData()` read-only; keep one-shot state in the ViewModel/`SavedStateHandle` and re-apply pending auto-start after load. Test restored pending action. |
| RS-10 | P2 | ◐ | `MainActivity.kt:937-989, 1660-1671` | Also reported as AUD-05: preview dismissal relies on asynchronous `page = null` propagation; a late success can reopen the sheet. | Same as AUD-05. |
| RS-11 | P3 | ◐ | `ui/result/SyncViewModel.kt:226-291, 311-325`; `MainActivity.kt:477-501, 1655-1658` | `updateMetadata`/`updateUserData` launch untracked jobs; `clear()` does not cancel them. A slow response for a previous preview can overwrite sync data for a newly selected item. | Track/cancel jobs and add a generation check before posting results. Test interleaved `setSync`/`clear`. |
| RS-12 | P2 | ◐ | `ui/result/ResultViewModel2.kt:2485-2601`; `ui/result/ResultFragment.kt:377-382` | Also reported as AUD-04: result loads overlap without cancellation/generation guards. | Same as AUD-04. |

---

## 5. Home, search, library, settings UI

| ID | Sev | Status | Location | Impact | Recommended fix |
|---|---|---|---|---|---|
| UI-01 | P2 | ✅ | `ui/home/HomeViewModel.kt:254-287`; `ui/APIRepository.kt:245-252` | Nested row expansion uses `mainPage.indexOfFirst { it.name == name }`; a row introduced by an earlier expansion returns `-1`, and `getMainPage(-1, …)` fetches **every** main-page section. The requested row may never get its next page. | Store the originating `MainPageRequest`/section index in `ExpandableHomepageList` and pass it; never call `getMainPage` with `-1`. |
| UI-02 | P2 | ✅ | `ui/home/HomeParentItemAdapter.kt:46-50, 91-103`; `HomeViewModel.kt:283-286` | Diff compares only `list.list`; `hasNext` is only updated in `onUpdateContent`. A failed expand sets `hasNext=false` without changing the list, so the child adapter keeps `hasNext=true` and retries forever. | Include `hasNext`, `currentPage` and `isHorizontalImages` in `contentSame`, or always update child metadata via payload. |
| UI-03 | P2 | ✅ | `ui/library/LibraryFragment.kt:242-250`; `ui/library/LibraryViewModel.kt:91-103, 147-157` | Search/debounce calls `sort(ListSorting.Query, text)`, which persists `librarySortingMode = Query.ordinal`. The user's chosen sort is lost after search and after restart; clearing search does not restore it. | Treat search ranking as transient; do not persist `Query` from the search callback; restore the previous sort when the query is blank. |
| UI-04 | P2 | ◐ | `ui/home/HomeFragment.kt:819-838`; `HomeViewModel.kt:289` | TV home channels use `page.entries.firstOrNull()` on a `ConcurrentHashMap.toMap()`, whose order is not display order. The channel can come from a random row and `lastSavedHomepage` compares only the section name. | Derive the TV row from the ordered adapter list (first non-empty); track a content revision/list identity, not just the name. |
| UI-05 | P2 | ✅ | `ui/schedule/WeeklyScheduleRepository.kt:75-79, 128-136`; `WeeklyScheduleSheet.kt:82-86` | `catch (Throwable)` swallows `CancellationException`. Closing the sheet leaves up to `MAX_PAGES * 20` TMDB detail calls running and can write failure state after disposal. | Rethrow `CancellationException` in every catch; use `ensureActive()` in loops. |
| UI-06 | P3 | ✅ | `ui/search/SearchSuggestionApi.kt:17, 40-60`; `SearchFragment.kt:1111-1112` | Suggestions only check query length, not `TMDB_API_KEY`. On builds without a key, every typing pause sends an unauthenticated request and logs an error. | Return `emptyList()` when the key is blank, or reuse `GenreDiscoverApi.isConfigured()`. Test zero HTTP calls with a blank key. |
| UI-07 | P3 | ✅ | `ui/home/HomeViewModel.kt:304-347` | `addJob?.cancel()` does not join before launching the next preview job; both can post `_preview`, and the older snapshot can land last. | Serialize with a generation counter or `cancelAndJoin()`; post only if the generation is current. |
| UI-08 | ENH | ◐ | `ui/settings/SettingsFragmentScreen.kt:319-322, 427-437`; `SettingsUpdatesScreen.kt:64-120` | Settings search calls `getPreferences()` for every settings screen on every query, rebuilding preference objects and collecting flows on the main thread. | Build a cached searchable index once (keyed by settings revision) and filter it. |
| UI-09 | P3 | ◐ | `ui/search/SearchHistoryAdaptor.kt:136-166` | Light-glass colors are applied one-way; a recycled holder or live theme change can keep light background/dark ink in a dark/non-glass UI. | Apply both theme variants on every bind, or key cached styling by theme/glass state. |
| UI-10 | P3 | ◐ | `ui/library/LibraryViewModel.kt:91-99, 124` | Choosing a sort while pages are `Resource.Loading` returns without persisting or applying it. The next reload uses the previous sort. | Queue the requested sort and apply it after a successful reload, or disable the sort dialog while loading. |
| UI-11 | P1 | ✅ | `ui/library/LibraryViewModel.kt:50-60, 113-165`; `utils/DataStoreHelper.kt:256-272` | `currentSyncApi` is resolved once in the property initializer. `setAccount` fires `reloadLibraryEvent`, but `reloadPages` reuses the cached API, so after switching accounts the library queries the previous account's provider and the label/list disagree. | Resolve the sync API inside `reloadPages`/account-change handling; cancel/join in-flight reloads; post the resolved name. Test with fake sync APIs switching accounts. |
| UI-12 | P2 | ✅ | `ui/search/SearchViewModel.kt:243-263, 894, 946, 977-994` | `clearSearch()` does not increment `currentSearchIndex`, cancel `onGoingSearch` or clear `lastQuery`; in-flight results still pass the generation guard and repopulate the cleared screen. | Increment the generation, cancel/clear the job and `lastQuery`; guard every post. Coroutine test with a suspending provider. |
| UI-13 | P2 | ✅ | `ui/home/HomeViewModel.kt:304-346` | `alreadyAdded.add(url)` happens before the async load and failed/cancelled previews are never removed; `hasMore` is computed from `previewResponsesAdded`, so failures permanently consume candidates and can end pagination early. | Track pending/success separately; reserve on success only or roll back on failure/cancellation; compute `hasMore` from remaining candidates. Test failure and cancellation. |
| UI-14 | P2 | ✅ | `ui/discover/DiscoverFragment.kt:191-194, 226-238` | A load-more exception sets `hasNext=false` with no error footer or retry, so a transient network error silently ends infinite scroll. | Add `loadMoreFailed`, keep `hasNext`/page, render a retry footer calling `load(reset = false)`. Test failure then retry. |
| UI-15 | P2 | ✅ | `ui/account/AccountViewModel2.kt:95-120`; `AccountScreen.kt:132-137, 352-357`; `AccountSelectActivity2.kt:104-119` | The default account is always injected into state, so Delete is shown; deleting removes its keys but `updateAccount` immediately recreates/reselects the default. | Hide/disable Delete for the default account or implement a real fallback/deletion flow. Compose test for visibility/action. |
| UI-16 | P3 | ✅ | `ui/home/HomeViewModel.kt:180-223`; `HomeParentItemAdapterPreview.kt:551-563, 847-853` | Unchecking the last watch-status chip keeps the empty set and posts `_bookmarks = Pair(true, emptyList())`, leaving an empty bookmarks section visible. | Treat an empty `preferredWatchStatus` as hidden (`Pair(false, emptyList())`). Test toggling to zero chips. |
| UI-17 | P3 | ✅ | `ui/search/SearchViewModel.kt:900-912, 669-675` | History entries are keyed by `query.hashCode()`, so colliding queries (`"Aa"`/`"BB"`) overwrite each other. | Use a collision-free key (Base64/UTF-8 or generated id with query in the value) and update by `searchText`. Test colliding strings. |
| UI-18 | P3 | ✅ | `ui/schedule/WeeklyScheduleRepository.kt:61-102` | Cache is written only when `fetched.isNotEmpty()`, although a parsed empty week is valid; a valid empty week re-fetches every time and can later fall back to stale data. | Cache valid empty results with a timestamp/sentinel; distinguish fresh-empty from missing/stale. Test empty fetch then `fromCache=true` with no transport call. |
| UI-19 | P3 | ✅ | `ui/home/HomeViewModel.kt:508-510, 585-602`; `plugins/PluginManager.kt:503-512, 584` | `afterPluginsLoaded(forceReload)` ignores the flag and always calls `loadAndCancel(..., false)`, so a plugin hot reload does not refresh a cached successful home page. | Forward `forceReload`; test that a `true` event reloads despite a cached success. |
| UI-20 | P3 | ✅ | `ui/search/SearchFragment.kt:1095-1114`; `SearchViewModel.kt:683-696` | For a non-blank query of length >= 2 the previous suggestions stay visible during the 300 ms debounce/network window. | Clear suggestions (or emit loading) at the start of every new query before debouncing. Coroutine test. |

---

## 6. Network, downloads, subtitles, storage

| ID | Sev | Status | Location | Impact | Recommended fix |
|---|---|---|---|---|---|
| NET-01 | P2 | ✅ | `subtitles/AbstractSubProvider.kt:20-55, 83-98` | Subtitle ZIP download (`writeAll`) and per-entry decompression are unbounded. A malicious/large ZIP can exhaust storage or memory; there is no entry count/size cap. Path traversal is not present because entries are written to temp files. | Cap download bytes, entry count, per-entry and total uncompressed bytes; abort and delete partial files on overflow. Test a zip bomb fixture. |
| NET-02 | P3 | ✅ | `utils/downloader/DownloadManager.kt:1575-1577` | `getDisplayName` returns `"$name.$extension"` with no sanitization at this layer. Most callers sanitize first, but a new caller can pass `/`, `..` or control characters into SAF file creation. | Sanitize centrally in `getDisplayName` (or make it require a pre-sanitized value); add a test with `../`, `a/b`, `:` and empty names. |
| NET-03 | ENH | ✅ | `ui/result/ResultViewModel2.kt:989-1023` | Whole-season queueing extracts links sequentially per episode inside one `ioSafe`; a 24-episode season pays the full extraction latency serially. | Bounded parallel extraction (e.g. 3-4 at a time) with ordered queue insertion, cancellation and per-episode failure isolation. |
| NET-04 | P3 | ✅ | `utils/downloader/DownloadManager.kt:2299-2305, 2345-2349` | `downloadFromResume` rethrows `CancellationException`, but `startDownload` catches `Exception` and marks `isFailed = true`. Cancellation is reported as failure. | Add `catch (e: CancellationException) { throw e }` before the generic catch. |
| NET-05 | P3 | ✅ | `cloudsync/WebDavCloudSyncStore.kt:55-56, 139, 168` | Suspend sync methods call blocking OkHttp `Call.execute()` inside `withContext(Dispatchers.IO)`; coroutine cancellation cannot cancel the call. | Bridge `enqueue` with `suspendCancellableCoroutine` and cancel the `Call` in `invokeOnCancellation`. |
| NET-06 | P2 | ✅ | `services/DownloadQueueService.kt:462-471`; `utils/downloader/DownloadQueueManager.kt:159-170, 203-213` | `popQueue()` removes the item, then `startDownload()` runs before the instance is added to `_downloadInstances`. A cancel in that window is ignored because `cancelDownload` only searches the instance list and the queue entry is gone. | Register the instance (or a pending-start token) before `startDownload()`; make cancellation atomic and check it before starting network work. |
| NET-07 | P2 | ◐ | `utils/downloader/DownloadManager.kt:2299-2349`; `DownloadQueueService.kt:445-483` | Combined with NET-06, a cancelled start can still create a partial file and emit failure telemetry. | Same as NET-04/NET-06; add a latch test around `startDownload()`. |
| NET-08 | P2 | ◐ | `library/src/commonMain/.../M3u8Helper.kt:442-478, 556-572` | HLS segment/init requests only treat `401/403/404/410` as terminal; every other status, including 429/500/502/503, is read as media bytes. The `<128 && all >= 0` ASCII guard misses typical HTML/JSON error pages over 128 bytes, and the retry wrapper never runs. | Reject every response outside `200..299`; keep 401/403/404/410 terminal, make 429/5xx retryable; for ranged requests require 206/`Content-Range`. Add MockWebServer tests for 503 HTML >128 B on media and init. |
| NET-09 | P2 | ◐ | `utils/downloader/DashExport.kt:135-141, 184-201`; `DownloadManager.kt:1834-1853, 1862-1876, 1894-1904` | Stop during DASH export cancels a null `transformerRef` and completes `result` immediately. `built.start()` can still run after Stop, and the caller deletes `target`/`tempFile` while Transformer may still read/write them. | Keep a cancelled flag, skip `start()` if already cancelled, and do not complete `result` until Transformer reports terminal cancellation; await cancellation before cleanup. Test delayed manifest + Stop. |
| NET-10 | P2 | ◐ | `ui/player/Torrent.kt:345-365` | `/stream/${URLEncoder.encode(fileName)}` produces `+` for spaces and `%2F` for slashes in a URL path; Go path decoding does not convert `+` to space. Multi-file torrents with spaces in filenames fail. | Encode per path segment with `%20` while preserving `/` (`HttpUrl.Builder.addPathSegments` or replace `+` with `%20`). Add a `streamUrl` test with spaces/nested dirs. |
| NET-11 | P1 | ◐ | `syncproviders/providers/OpenSubtitlesApi.kt:80-101`; `syncproviders/AuthRepo.kt:149-164`; `syncproviders/AccountManager.kt:50` | `AuthToken(payload = form.toJson())` stores the plaintext username/password from `AuthLoginResponse`; `AuthRepo`/`AccountManager` persist it in `ACCOUNT_TOKEN`. Backups, root access or serialized dumps expose the password. | Store only the username (or a real refresh token); if re-login is required, use Keystore-encrypted storage. Add a test asserting the serialized token payload contains no password. |
| NET-12 | P2 | ◐ | `network/DohProviders.kt:115-120, 141-159` | DNS poisoning rejects `172.16.0.0/12`/site-local, but `isLocalHostname` only exempts `192.168.`, `10.` and `127.`. A `172.17-31.x` literal or LAN hostname is treated as public and filtered, so local IPTV/NAS/Docker hosts fail to resolve. | Share one private-range helper covering `172.16-31`, `169.254/16`, `::1` and ULA; use it for both poisoning and local exemption. Test local `172.20.10.1` passes while `example.com -> 172.20.10.1` is rejected. |
| NET-13 | P2 | ◐ | `utils/downloader/DownloadUtils.kt:26-56`; caller `services/SubscriptionWorkManager.kt:231-237` | Caller headers are written into Coil `Extras` instead of HTTP headers, and `cachedBitmaps` is keyed by raw URL. Header/referer-protected subscription posters are fetched without headers; the same URL with different headers shares one bitmap. | Attach headers via Coil 3's HTTP header API and include a header fingerprint in the cache key (or delegate caching to Coil). Test with a fake engine/interceptor. |
| NET-14 | P2 | ◐ | `library/src/commonMain/.../M3u8Helper.kt:85-95, 660-718` | `KEY_URI_REGEX`/`INIT_URI_REGEX` capture `[^",]+`, so a comma inside a quoted URI truncates the key/init URL. | Replace regex capture with a quote-aware attribute-list parser; add tests with commas inside quoted `URI` values. |
| NET-15 | P2 | ◐ | `utils/downloader/DownloadManager.kt:1448-1544, 1550-1572` | After `jobs.join()`, the HLS EVENT refresher and `fileChecker` are cancelled without joining. A slow refresh can still write segment keys/total/status after finalization, flipping a completed download to failed. | Use `cancelAndJoin()` before final status checks/close; serialize metadata mutations with finalization. Test delayed refresh + ENDLIST. |
| NET-16 | P2 | ◐ | `network/GhostScanner.kt:747-778, 1042-1067, 1196-1229` | The probe cache is keyed by URL only, ignoring headers/referer/quality. A URL first probed without auth caches dead for 5 minutes; a 480p link can reuse a 1080p score. | Key by URL plus normalized relevant headers/referer, and include quality or exclude quality-dependent score. Add `StreamProberTest` cases. |
| NET-17 | P2 | ◐ | `services/DownloadQueueService.kt:59-61, 510-540`; `DownloadQueueManager.kt:66-104`; `DownloadManager.kt:2362-2365` | `userPausedIds`/`autoPausedIds` are in-memory only. `onDestroy` clears both and drops `_downloadInstances`; a recreated service treats non-user-paused `IsPaused` as auto-paused and resumes, ignoring the user's pause. | Persist pause cause per download, restore pause sets in `onCreate`, and cancel/reattach active jobs on destroy. Test recreation with a user-paused id. |
| NET-18 | P3 | ◐ | `library/src/commonMain/.../SubtitleHelper.kt:144-159, 542+, 716` | The documented BCP-47 input only exact-matches the full lowercased tag in five maps. `en-US`/`pt-BR`/`fr-CA` return null names/flags and provider lookup falls back to the raw tag. | On exact miss, strip the last `-` subtag and retry (preserve explicit script variants), normalize `_` to `-`. Test `en-US`, `pt-BR`, `fr-CA`, `zh-Hant-TW`, unknown. |

---

## 7. Data, sync, plugins, services

| ID | Sev | Status | Location | Impact | Recommended fix |
|---|---|---|---|---|---|
| DS-01 | P1 | ◐ | `cloudsync/DataStoreCloudSyncLocalStore.kt:68-99, 101-114`; `cloudsync/CloudSyncMerge.kt:53-72` | Remote records are merged/applied without re-validating the syncable/sensitive/local-only allowlist and value type. A malicious remote document can inject plaintext auth tokens, local-only profile keys, excluded plugin/repo keys, or wrong types. | Validate every remote record with the same allowlist and type checks used locally before merge/apply; test malicious remote documents. |
| DS-02 | P1 | ✅ | `MainActivity.kt:1543-1545`; `plugins/PluginManager.kt:831-877, 890-946`; `plugins/RepositoryManager.kt:104-112` | `ensureEssentialPlugins` runs on every normal launch and installs a hardcoded set of third-party extensions without consent, bypassing settings and reinstalling deleted plugins. | Product decision: remove startup auto-provisioning or require explicit opt-in; enforce signed hashes/allowlists and respect user settings. |
| DS-03 | P2 | ◐ | `services/PackageInstallerService.kt:75-146, 196-229`; `utils/InAppUpdater.kt:393-434`; `ui/settings/ApkUpdater.kt:38-74, 160-196`; `ui/settings/GithubReleases.kt:89-123`; `shared/.../GithubViewModel.kt:250-255` | New updater/installer paths accept APK streams without verifying expected package, certificate or mandatory digest. | Require HTTPS, a mandatory digest, and package/certificate verification before session commit; fail closed. Test null digest and mismatches. |
| DS-04 | P2 | ✅ | `plugins/RepositoryManager.kt:244-299, 335-368`; `plugins/PluginManager.kt:293-341`; `MainActivity.kt:1508-1519` | Plugin hash verification is skipped when `fileHash` is absent; cleartext HTTP plugin/repo URLs are accepted; auto-update is on by default. A tampered executable plugin can be loaded. | Require HTTPS and a non-null SHA-256 for plugin downloads; verify before atomic replace; test HTTP/missing-hash/mismatch rejection. |
| DS-05 | P2 | ✅ | `utils/IntentHelpers.kt:15-23`; `utils/PackageInstaller.kt:70-90, 186-200` | On API < 33 the dynamic installer receiver is exported. A spoofed `ApkInstaller.INSTALL_ACTION` broadcast can launch an attacker-controlled `EXTRA_INTENT`. | Use a signature-level custom permission for the dynamic receiver on older APIs, or replace it with an explicit manifest receiver. Validate the sender/identity where possible. |
| DS-06 | P2 | ✅ | `cloudsync/DataStoreCloudSyncLocalStore.kt:81-98`; `cloudsync/CloudSyncEngine.kt:55-56`; `utils/DataStore.kt:96-99` | Sync applies preferences with async `apply()` and then commits the journal synchronously. A crash between the two can leave the journal ahead of disk, resurrecting stale values on the next sync. | Use checked synchronous `commit()` (or an awaitable apply) for sync writes before journal commit; add a crash/ordering test. |
| DS-07 | P2 | ✅ | `cloudsync/WebDavCloudSyncStore.kt:71-117, 120-137, 159-176` | `response.body.bytes()`, backup upload and JSON decode are unbounded. Oversized/crafted sync files can OOM or exhaust storage. | Stream with a hard byte cap; enforce record/key/value limits before decode/backup; test oversized Content-Length and excessive records. |
| DS-08 | P2 | ✅ | `ui/settings/SettingsUpdatesScreen.kt:382-385`; `cloudsync/WebDavCloudSyncStore.kt:196-205`; `AndroidManifest.xml:110`; `res/xml/network_security_config.xml:25` | WebDAV accepts `http://` URLs and sends HTTP Basic credentials plus sync data in cleartext. | Require HTTPS (or an explicit localhost-only opt-in with warning) and validate at save and use time. Test `http://` rejection. |
| DS-09 | P2 | ◐ | `plugins/PluginManager.kt:524-571, 948-958`; `ui/settings/extensions/PluginsViewModel.kt:183-190` | Local plugin deletion removes only the copied file, so the source file resurrects it on restart. Same-length source updates are ignored and stale copies remain. | Sync by content hash/mtime; delete source and destination consistently; prune orphan copies. Test delete/update/source removal. |
| DS-10 | P2 | ✅ | `utils/SecureStore.kt:50-65, 67-87`; `utils/DataStore.kt:223-251` | Keystore/cipher failure silently stores secrets as plaintext; decryption failure returns raw ciphertext, which then breaks auth/library parsing. | Fail closed with typed errors, never persist plaintext secrets, distinguish legacy plaintext migration. Test keystore failure and corrupt ciphertext. |
| DS-11 | P3 | ◐ | `utils/BackupUtils.kt:58-126, 147-170`; `ui/APIRepository.kt:84-120, 227-237, 302`; `cloudsync/DataStoreCloudSyncLocalStore.kt:101-114` | `home_cache` is transferable, so backups/cloud sync include unbounded cached homepage payloads (bloat, stale cross-device cache, OOM risk). | Exclude `home_cache` from backup/cloud sync, prune expired entries, and keep the cache bounded. |
| DS-12 | P3 | ◐ | `cloudsync/CloudSyncManager.kt:18-35, 49-55`; `cloudsync/CloudSyncEngine.kt:19-30, 93`; `ui/settings/SettingsUpdatesScreen.kt:212-219` | `primeLocalJournal()` bypasses the engine mutex and can overwrite an in-flight sync journal, causing local rollback/re-timestamping. | Route priming through the same sync mutex or a journal-level lock; test concurrent prime and sync. |
| DS-13 | P3 | ◐ | `cloudsync/CloudSyncEngine.kt:33-52, 73-80`; `cloudsync/CloudSyncMerge.kt:92-105` | On first-sync write-conflict retry, remote tie preference is lost because it requires `attempt == 0`, so the deviceId tie-break can overwrite the remote baseline. | Compute `isFirstSync` once outside the retry loop; test equal timestamps with a conflict retry. |
| DS-14 | P3 | ◐ | `services/SubscriptionWorkManager.kt:124-164`; `MainActivity.kt:1496-1500`; `plugins/PluginManager.kt:479-492, 524-585` | The subscription worker loads/executes plugins even when startup safe mode is active, allowing background crash loops from a bad plugin. | Gate worker plugin loading on safe-mode/last-error state; test the worker skips plugin execution in safe mode. |

---

## 8. Library, shared, desktop, tests

| ID | Sev | Status | Location | Impact | Recommended fix |
|---|---|---|---|---|---|
| F-01 | P1 | ✅ | `library/src/androidMain/.../WebViewResolver.android.kt:280-291` | `useOkhttp && POST` calls `app.post(webViewUrl, headers = …)` with no body. `WebResourceRequest` does not expose the body, so login/token/captcha POST XHRs are sent empty and fail. | Do not proxy POSTs through `app.post`; fall through to `super.shouldInterceptRequest` so the WebView sends the original request, or add an explicit body-carrying path. Test with MockWebServer. |
| F-02 | P1 | ✅ | `library/src/commonMain/.../ExtractorApi.kt:990-1001` | Extractor dispatch uses `compareUrl.startsWith(mainUrlWithoutScheme)` with no host boundary. `https://example.com.evil.test/...` selects the `example.com` extractor. `unshortenLinkSafe(url)` also uses the untrimmed URL. | Trim before unshortening; compare parsed hosts with an exact or `.` boundary, or an explicit mirror allowlist. Test lookalikes, case, `www.`, scheme and whitespace. |
| F-03 | P1 | ◐ | `library/src/jvmMain/.../WebViewResolver.jvm.kt:33, 67-72` | JVM `intercept` proceeds unchanged and `resolveUsingWebView` returns `(null, emptyList())` without invoking the callback. The public KMP API silently fails on desktop/JVM. | Implement JVM resolution or fail explicitly and document the platform limit. Pin the contract with a JVM test. |
| F-04 | P2 | ✅ | `library/src/commonMain/.../MainAPI.kt:186-190`; callers `ui/result/ResultViewModel2.kt:2451-2453, 2503` | `getApiFromUrlNull` uses `url.startsWith(it.mainUrl)` over `allProviders` with no normalization. Lookalike hosts, scheme/case/`www.` differences or short prefixes select the wrong provider. | Normalize/trim, compare parsed hosts with boundary rules, handle ambiguity safely. Test the same matrix as F-02. |
| F-05 | P2 | ✅ | `library/src/commonMain/.../MainAPI.kt:1088-1090` | `Score.from(String?, maxScore)` calls `.absoluteValue`, so `"-5"` becomes `+5`, contradicting the documented `[0.0, maxScore]` range and the numeric overloads. | Remove `.absoluteValue`; delegate to the Double overload so negative/NaN/out-of-range inputs return `null`. Test `"-5"`, `" 5 "`, `""`, `"NaN"`. |
| F-06 | P2 | ✅ | `library/src/commonMain/.../ExtractorApi.kt:1404-1412` | Unknown extractor name returns `extractorApis[0]`, so `requireReferer(name)` reads an unrelated extractor; an empty list throws `IndexOutOfBoundsException`. | Return `ExtractorApi?`/null-object; make `requireReferer` default to `false`; remove unconditional `[0]`. |
| F-07 | P2 | ◐ | `library/src/androidMain/.../WebViewResolver.android.kt:180-187` | The custom WebView script runs inside `shouldInterceptRequest` for every subresource, re-running one-shot scripts and invoking the callback repeatedly before DOM readiness. | Run the script once at `onPageFinished`/first main-frame commit; deliver the callback once. Test callback count on a multi-resource page. |
| F-08 | P2 | ✅ | `library/src/commonMain/.../MainAPI.kt:249-250, 279-283` | `trackerCache: HashMap<String, AniSearch>` has no size limit, expiry or clear path. Long sessions browsing many titles retain every AniList response. | Bounded LRU (e.g. `LinkedHashMap` + `removeEldestEntry` or a fixed-size ring) with optional TTL and a clear hook. Test eviction after `maxSize + 1`. |
| F-09 | P2 | ◐ | `shared/src/commonMain/.../InMemoryPreferenceStore.kt:62-100`; `AndroidPreferenceStore.kt:86-87`; `DevicePreferenceStore.jvm.kt:14-15` | Object getters ignore `serializer`/`deserializer` and unchecked-cast stored entries; the same key as a different type throws `ClassCastException`. `getAll()` returns wrappers while Android returns raw values. | Apply serializer/deserializer or type-safe keys; return key→raw value from `getAll()`. Run shared contract tests against both stores. |
| F-10 | P2 | ◐ | `app/src/test/.../EdgeCaseVerificationTest.kt:28-31, 77-80, 118+, 342-345`; `CatalogLagRegressionTest.kt:10-13, 20-33, 52-65`; `WholeProjectAuditRegressionTest.kt:21-35` | Several tests reimplement production logic locally or assert source substrings. Real regressions can pass while harmless renames fail. | Test actual production helpers with boundary inputs; replace source-string assertions with runtime behaviour. Mutation check: changing boundary logic must fail a test. |
| F-11 | P2 | ◐ | `.github/workflows/android-nightly.yml:22-25`; `docs/verification-baseline.md:79-81, 99-113` | The PR path filter covers only the workflow, `app/src/androidTest/**` and `testplugin/**`. PRs touching `library/**`, `shared/**`, `gradle/**` or `app/src/main/**` skip the only lane running serialization and extension-load checks. | Add those paths to `pull_request.paths`, or run the lane on main pushes. Verify a serializable-model PR triggers it. |
| F-12 | P3 | ◐ | `docs/verification-baseline.md:4, 45-47` | Claims 564 app / 581 library tests and pins an old commit; current HEAD has 648 app `@Test` and 582 library tests. | Update the header/counts or state that counts are frozen to the pinned commit; add a CI count check if desired. |
| F-13 | P3 | ◐ | `library/src/androidMain/.../SubtitleHelperPlatform.android.kt:5-6, 19-21` vs `jvmMain/.../SubtitleHelperPlatform.jvm.kt:17` | JVM treats a blank `displayName` as failure; Android omits that guard. Android also uses `Locale.getDefault()` instead of the per-app adjusted locale. | Share blank/fallback validation across actuals; use Android's adjusted default locale. Test blank/unknown tags. |
| LIB-01 | P1 | ✅ | `library/src/commonMain/.../ExtractorApi.kt:1001-1033`; `ui/player/LinkGenerator.kt:56-77`; `ui/result/ResultViewModel2.kt:2326-2354` | `loadExtractor` returns `true` after a throwing `getUrl` or a fuzzy match that emitted nothing. Callers use `!loadExtractor(...)` to decide the raw fallback, so a false success suppresses the playable raw link/trailer. | Track emitted links/subtitles in forwarding lambdas; return `true` only when something was emitted, otherwise `false`/continue. commonTest fake-extractor matrix. |
| LIB-02 | P1 | ✅ | `library/src/commonMain/.../utils/AtomicList.kt:55-58`; `plugins/PluginManager.kt:772-779` | `iterator()`/`listIterator()`/`subList()` return copies, so standard `MutableList` mutations (`removeAll {}`, iterator `remove`, subList `clear`) silently do nothing; `PluginManager` already carries a local workaround. | Return live synchronized views/iterators or stop implementing `MutableList`; implement `equals`/`hashCode`; tests for all mutation paths. |
| LIB-03 | P2 | ✅ | `library/src/commonMain/.../ExtractorApi.kt:900-908` | `getQualityFromName` strips every `p`, so `720p60` becomes `72060`, displayed as `72060p` and ranked as 4K by `closestQuality`. | Parse the leading resolution token (`^\\s*(?:4k|(\\d{3,4})p?)`) and map to known `Qualities`; tests for fps suffixes. |
| LIB-04 | P2 | ✅ | `shared/src/commonMain/.../GithubViewModel.kt:104-119, 250-254`; `ui/settings/ApkUpdater.kt:160-196` | Update digest verification is fail-open: a null/malformed `GithubReleases.digest` makes `DigestPair.parse` return null and the mismatch check is skipped, so an asset installs without integrity verification. | Distinguish absent/malformed from unsupported algorithm; validate the algorithm/hex length and fail closed for GitHub updates. Tests for null/malformed/valid. |
| LIB-05 | P3 | ✅ | `app/src/androidTest/.../ExtensionLoadTest.kt:53-66`; `.github/workflows/android-nightly.yml:67-69` | The test opens `fixture-plugin.apk`, which is not committed; only the nightly workflow builds/copies it, so a clean checkout or filtered run fails. | Add a Gradle task wiring `:testplugin:assembleDebug` into merged androidTest assets; verify in CI. |
| LIB-07 | P2 | ✅ | `library/src/androidMain/.../WebViewResolver.android.kt:392-410` | The charset regex is greedy across semicolons: `text/html; charset=utf-8; boundary=x` yields mimeType `text/html; charset=utf-8` and charset null; quoted charsets pass through. | Use OkHttp `MediaType.parse` or a tokenized parameter parser; trim/unquote/validate charset. Unit-test the pure parser. |
| LIB-08 | P2 | ✅ | `library/src/commonTest`, `jvmTest`; `app/src/test/.../StressAuditFixesTest.kt:134-153` | Critical cross-platform fixes (`AtomicList`, `SubtitleHelperPlatform`, `WebViewResolver` charset/POST/script) have no behavioral tests; only source-string assertions exist. | Add commonTest/jvmTest/instrumented coverage and wire it into the required lanes. |

---

## 9. Cross-cutting concurrency, lifecycle and memory

| ID | Sev | Status | Location | Impact | Recommended fix |
|---|---|---|---|---|---|
| XC-01 | P1 | ✅ | `utils/InAppUpdater.kt:386, 455-477` | Update-dialog click calls `isMiUi()` → `getSystemProperty()` on the main thread, spawning `getprop` and blocking in `readLine()` + `waitFor()` with no timeout. A hung `getprop` freezes the UI/ANR. | Cache the MIUI result; run the subprocess off-main with `waitFor(timeout)` + `destroyForcibly()`, or avoid the subprocess. Test with an injectable runner that never exits. |
| XC-02 | P2 | ✅ | `cloudsync/DataStoreCloudSyncLocalStore.kt:61-66, 68-99` | `apply()` snapshots prefs, computes keys, then writes with async `apply()` without a lock. Concurrent local edits after the snapshot are overwritten; a crash between journal `commit()` and prefs flush leaves the journal ahead. | Serialize local sync and normal writes with a shared `Mutex`; re-read under lock; commit prefs before the journal or detect in-flight async writes. Test concurrent edit and simulated crash. |
| XC-03 | P2 | ✅ | `cloudsync/CloudSyncManager.kt:18-36` | `runCatching` around suspend journal work catches `CancellationException` and silently treats failures as success. Cancelling settings/worker scope does not stop priming. | Replace with `try/catch`: rethrow `CancellationException`, log other `Throwable`. Test cancellation and store failure. |
| XC-04 | P2 | ✅ | `utils/LocalNetworkPermission.kt:20-24, 37-45, 51-68`; `MainActivity.kt:1259` | Singleton `launcher` and `pending` are assigned from `MainActivity.registerForActivityResult()` and never cleared. Every finished/recreated Activity is retained; `ensure()` after destruction launches on a dead Activity. | Register via a lifecycle owner or store the launcher on the Activity; clear `launcher`/`pending` on destroy with an identity guard; check `isDestroyed` before launch. |
| XC-05 | P2 | ✅ | `services/DownloadQueueService.kt:462-471`; `utils/downloader/DownloadQueueManager.kt:159-170, 203-213` | Cancel between `popQueue()` and `_downloadInstances.update` is ignored; the download continues. | Register before `startDownload()` or keep a pending-start/cancel token checked atomically. Test with a latch. |
| XC-06 | P2 | ✅ | `utils/BackupUtils.kt:128, 288-331` | `restoreFileSelector` is process-wide; each Activity overwrites it and any destroyed Activity unconditionally nulls it. `readText()` is unbounded, so a huge backup can OOM. | Store the launcher per Activity/lifecycle or clear only if it matches the destroying owner; read with a hard byte limit. Test two-owner teardown and oversized input. |
| XC-07 | P2 | ◐ | `MainActivity.kt:237-247, 774-788` | `filesToDelete` uses non-atomic read-modify-write; `onDestroy` snapshots and clears it, then deletes asynchronously. Concurrent registrations can lose paths; process death before async deletion leaves temp files. | Guard updates with a lock/actor; remove only after successful delete; use WorkManager or synchronous best-effort cleanup. Test concurrent add/remove and process kill. |
| XC-08 | P2 | ◐ | `utils/FillerEpisodeCheck.kt:93, 113-140`; caller `ui/result/ResultViewModel2.kt:1628-1632` | `getDatabaseStream()!!` throws when the database asset is unavailable; `loadCache` is an unbounded `HashMap` keyed by result id. Filler skipping silently disables, and the cache grows for the process lifetime. | Handle a null stream as a logged empty result; bound the cache with an LRU or clear on memory pressure. Test missing asset and cache size. |
| XC-09 | P2 | ✅ | `cloudsync/WebDavCloudSyncStore.kt:55-56, 139, 168` | Blocking OkHttp `execute()` inside `Dispatchers.IO` ignores coroutine cancellation; a hanging WebDAV server holds an IO thread until OkHttp timeouts. | Use `enqueue` + `suspendCancellableCoroutine` with `invokeOnCancellation { call.cancel() }`. Test prompt cancellation. |
| XC-10 | P3 | ✅ | `ui/settings/testing/TestViewModel2.kt:246-252` | `onCleared` launches an untracked `CoroutineScope(Dispatchers.IO)` for `dispatcher.cancelAll()`; the scope is never cancelled and exceptions go to the default handler. | Use an application-owned scope with `try/catch` + `logError`, or make cleanup direct; rethrow `CancellationException`. Test throwing cleanup. |
| XC-11 | P3 | ✅ | `utils/AppContextUtils.kt:467-479` | `Thread.currentThread().contextClassLoader` is swapped around `TvType.values()` and restored only on normal completion. If classloading throws, the thread keeps the wrong loader. | Restore in `finally`; optionally precompute enum entries once. Test an injected failure restores the loader. |
| XC-12 | P3 | ✅ | `utils/downloader/DownloadManager.kt:2299-2305, 2345-2349` | `startDownload` catches `Exception` and sets `isFailed = true`, so cancellation is misreported as failure and cleanup takes the failure path. | Rethrow `CancellationException` before the generic catch. Test cancelled status. |
| XC-13 | P3 | ◐ | `utils/PackageInstaller.kt:25-29, 51-58, 152-170`; `services/PackageInstallerService.kt:215-221` | Static `delayedInstaller` holds an open `PackageInstaller.Session`; service `onDestroy` unregisters the receiver but does not close a pending delayed installer. | Close/expire on service destroy or lifecycle timeout with an identity check; guard reuse. Test service destroy releases a pending session. |
| XC-14 | P1 | ✅ | `cast/CastProxyServer.kt:451-512, 514-519`; callers `cast/TvCastManager.kt:952, 966`; `ui/player/GeneratorPlayer.kt:3681, 3688` | `describeLocalMedia` runs `ContentResolver.query`, `openAssetFileDescriptor` and `getType` synchronously on the caller (UI) thread, and `registerLocalStream` calls it a second time. Casting a slow/SAF-backed `content://` file can jank or ANR. | Make `describeLocalMedia` suspend and run on `Dispatchers.IO`; pass the computed `LocalMedia` into `registerLocalStream` so it is queried once; launch registration from an IO scope and return to main for dialogs. Test one query/open/getType per cast and no main-thread provider calls. |
| XC-15 | P2 | ✅ | `cast/CastProxyServer.kt:306-309`; consumers `utils/CastHelper.kt:91-97, 425-470, 531-539` | The `probeStream` catch returns `StreamProbeResult(true, false, …)` while every explicit failure returns `false`. A DNS/timeout/TLS error is cached as playable, so a dead mirror is loaded on the TV instead of failing over. | Return `isPlayable = false` (or a distinct probe-failed flag treated as skip) from the catch; keep the cached result consistent; test timeout/disconnect advances to the next mirror. |
| XC-16 | P2 | ✅ | `cast/CastProxyServer.kt:932-934, 1146-1173` | `warmTailCache` holds `synchronized(entry)` across a blocking OkHttp call with an 8-second `callTimeout`. Concurrent tail requests serialize and can exhaust the fixed 32-thread pool; a non-206 upstream repeats the 8-second probe on every tail request. | Claim warm-up with an `AtomicBoolean`; perform the network fetch outside the lock; publish tail fields under a short lock/volatile. Test concurrent tail requests are not blocked by the first. |
| XC-17 | P2 | ✅ | `library/src/commonMain/.../HlsPlaylistParser.kt:181-186, 1820-1836` | `parseIntAttr`/`parseOptionalIntAttr` call `.toInt()` directly and `RESOLUTION` indexes `split("x")[0]/[1]` without size checks. Malformed/overflowing `BANDWIDTH`, `AVERAGE-BANDWIDTH` or `RESOLUTION` throws `NumberFormatException`/`ArrayIndexOutOfBoundsException`, crashing extraction or permanently failing a download. | Use `toIntOrNull()` with fallbacks, require `widthAndHeight.size == 2`, validate positive values, and contain malformed variants per entry. Add parser tests for overflow, missing `x`, and non-numeric values. |
| XC-18 | P2 | ✅ | `cast/TvCastManager.kt:127, 853-937, 1279-1324` | `autoAdvanceNextEpisode` runs on the IO scope and mutates `lastCastRequest`/`_state` and calls `dispatchOrQueue` (Cast SDK access) off-main, racing manual casts. | Resolve links on IO, then switch to `Dispatchers.Main.immediate` for state updates and `dispatchOrQueue`; protect pending fields with `pendingActionLock`; test dispatch runs on Main. |
| XC-19 | P3 | ✅ | `network/DdosGuardKiller.kt:26-33, 84-138, 159-187`; `network/DdosGuardPolicy.kt:8-43` | Plugin-facing OkHttp interceptor with no in-repo callers; the original global `bypassPathLock` and unbounded `hostLocks` description is stale. Current code uses bounded TTL single-flight (`CompletableDeferred`) via `DdosGuardPolicy.kt` (`MAX_HOST_FLIGHTS = 64`, `FLIGHT_TTL_MS = 5 * 60_000L`) and holds no lock across network calls. | No further DdosGuard work in this pass; `CloudflareKiller` now mirrors the same bounded single-flight pattern in `CloudflareHostTracker`/`CloudflareCachePolicy`. |

---

## 10. CI, build, release, manifest, docs

| ID | Sev | Status | Location | Impact | Recommended fix |
|---|---|---|---|---|---|
| REL-01 | P1 | ✅ | `.github/workflows/release.yml:3-6, 79-133, 238-350` | Tag validation checks regex and `HEAD == tag`, but not `VERSION_NAME == tag`, a versionCode increase, or that a pushed `v*` tag is reachable from `main`. `v4.9.18` on a 4.9.17 tree publishes a 4.9.18-titled release with a 4.9.17 APK. | Require `v${VERSION_NAME}` for stable tags; compare versionCode with the latest release; on tag push require `git merge-base --is-ancestor HEAD origin/main`; reject non-`v*` dispatch tags. Test mismatched tag and side-branch tag. |
| REL-02 | P1 | ✅ | `.github/workflows/release.yml:135-141`; `app/build.gradle.kts:159-194`; `AccountManager.kt:22-32, 64-88` | The release build exports only `TMDB_API_KEY` and `OPENSUBTITLES_KEY`. `MAL_KEY`, `ANILIST_KEY`, `SIMKL_CLIENT_ID/SECRET` and others compile as `""` while providers stay registered. Official APKs ship with broken tracking login. | Pass all required key secrets, or fail/warn at build time and hide unconfigured providers. Test each `BuildConfig` key/OAuth URL in CI. |
| SEC-01 | P1 | ✅ | `cloudsync/WebDavCloudSyncStore.kt:46-53, 196-205`; `ui/settings/SettingsUpdatesScreen.kt:349-385`; `res/xml/network_security_config.xml:25` | WebDAV URL has no scheme validation; `Request.Builder().url` accepts `http://`, then Basic auth sends the password in cleartext. Base config permits cleartext app-wide. | Reject non-HTTPS WebDAV URLs (or require an explicit insecure opt-in with warning); add a domain constraint; test `http://` rejection. |
| SEC-02 | P1 | ✅ | `app/build.gradle.kts:165-170, 199-212`; `syncproviders/providers/SimklApi.kt:180-181, 250-257` | `SIMKL_CLIENT_SECRET` is emitted as a plain `BuildConfig` constant and sent as `client_secret` in the token request. `isMinifyEnabled = false`, so the literal value is trivially extractable from any APK that ships with the secret configured. | Move Simkl token exchange to a backend or use a public-client/PKCE/device flow if supported; rotate the exposed secret; add a build guard rejecting a non-empty `SIMKL_CLIENT_SECRET` in client builds. |
| SEC-04 | P2 | ✅ | `AndroidManifest.xml:10-17, 24, 27-29, 31-75`; `utils/UIHelper.kt:97-106, 155-165`; `plugins/PluginManager.kt:206-209`; `utils/PackageInstaller.kt:107-109`; `ui/settings/ApkUpdater.kt:101-103` | `READ/WRITE_EXTERNAL_STORAGE` have no `maxSdkVersion`; `MANAGE_EXTERNAL_STORAGE` is declared but never requested/checked while local plugins use the public `Cloudstream3/` dir; `UPDATE_PACKAGES_WITHOUT_USER_ACTION` is unusable by sideloaded builds; `QUERY_ALL_PACKAGES` remains despite `<queries>`. | Add `maxSdkVersion` to legacy storage permissions; move local plugins to app-specific external storage or SAF, or add an explicit all-files-access flow; remove the privileged update permission and handle user-action fallback; narrow package visibility. |
| SEC-06 | P3 | ✅ | `res/xml/provider_paths.xml:3-17`; `AndroidManifest.xml:334-343`; `ui/actions/OpenInAppAction.kt:79-90`; `utils/InAppUpdater.kt:297-307`; `ui/settings/ApkUpdater.kt:262-282` | FileProvider exposes whole `cache-path "."`, `external-files-path "."` and `external-cache-path "."` roots in addition to `Download`/`Movies`, while update APKs and temp playlists live in the cache root. Any `getUriForFile` call under those roots grants access to unrelated app data. | Create dedicated subdirectories (`cache/updates`, `cache/playlists`, `files/shared`) and declare only those paths; remove broad roots; update callers/docs. |
| CI-01 | P2 | ✅ | All `uses:` lines in `.github/workflows/*.yml` (e.g. `release.yml:37, 42, 51, 214, 220`; `ci.yml:33, 36, 45, 199, 206`; `codeql.yml:34, 37, 46, 49, 58`) | Every action is pinned to a mutable major tag (`@v7`, `@v6`, `@v4`, `@v2`), not a commit SHA. The release job holds signing secrets and write/id-token permissions. | Pin full commit SHAs and let Dependabot update them; add an actionlint/pin-check CI step. |
| CI-02 | P2 | ✅ | `.github/workflows/release.yml:28-31, 37-39, 53-164` | `contents: write`, `id-token: write`, `attestations: write` apply to every step, including `actions/checkout` with persisted credentials and the Gradle build consuming third-party plugins/dependencies. No protected `environment:` gate. | Split build/attest/publish jobs; build gets `contents: read` and `persist-credentials: false`; scope write/id-token to publish/attest; add a protected `release` environment. |
| BUILD-01 | P2 | ✅ | `app/build.gradle.kts:19-65`; `gradle.properties:24-25`; `utils/InAppUpdater.kt:216-220` | `GenerateGitHashTask` reads `.git/HEAD` and a loose ref file, declares `headsDir` but not `.git/packed-refs`. On a packed-refs clone, the task writes an empty/stale hash; with build caching, update detection and bug reports can show the wrong commit. | Use `providers.exec("git rev-parse HEAD")` as an input, or declare refs/packed-refs and handle detached HEAD. Test a packed-refs clone and a commit between builds. |
| BUILD-02 | P2 | ✅ | `settings.gradle.kts:10-27`; `gradle/libs.versions.toml:12, 44, 55, 87, 94, 145, 148, 155, 157` | No `verification-metadata.xml` and no dependency locks; `jitpack.io` and `plugins.gradle.org/m2` are global repositories without content filters. Mutable/rebuilt artifacts can change release binaries without a checksum gate. | Enable dependency verification (`--write-verification-metadata sha256`) and locking; add repository content filters; prefer Central coordinates. |
| REL-03 | P2 | ✅ | `.github/workflows/release.yml:238-282` | The workflow force-pushes `refs/tags/pre-release` before creating/uploading assets. If upload/edit fails, the tag points at a commit with stale/missing assets; `--clobber` mutates a published release. | Upload and verify assets first, then move the tag (or use a release ID); avoid force-pushing a shared tag. |
| REL-04 | P1 | ✅ | `.github/workflows/release.yml:3-6, 79-133, 226-230, 334-350` | `IS_PRERELEASE` is only true for a `workflow_dispatch` with `prerelease=true`, so a pushed `v*` tag is always published with `--latest` and without `--prerelease`. A `v4.9.18-beta` tag or a tag on a side branch becomes the stable “latest” release, and the release job runs no tests/lint/ABI checks. | Derive prerelease status from the tag suffix (`alpha`/`beta`/`rc`/`pre`); use `--prerelease` and omit `--latest` for those tags; enforce strict stable/prerelease tag formats; require main ancestry and green CI (or run tests/lint/ABI in the release workflow). |
| BUILD-03 | P3 | ✅ | `app/build.gradle.kts:159-194` | Every `buildConfigField("String", …)` interpolates `"\"$value\""` without escaping. A secret containing `"`, `\` or a newline breaks generated Java or alters generated code. | Escape `\`, `"` and newlines, or use a safe generator; validate key format in release preflight. |
| CI-03 | P2 | ✅ | `.github/workflows/ci.yml:73-101`; `.github/workflows/android-nightly.yml:65-76`; `app/build.gradle.kts:258-287` | `:testplugin:assembleDebug` runs only in the non-required nightly lane. `lint { checkReleaseBuilds = false }` disables release lint, and CI never runs stable-release unit tests. Release-only regressions reach tags. | Add `:testplugin:assembleDebug` and `:app:lintStableRelease` to required `build`; run stable unit tests or document the gap. |
| DOC-01 | P2 | ✅ | `docs/verification-baseline.md:4-6, 47, 602, 635, 672, 695, 789` | Claims a `HAS_SIGNING` gate that does not exist (release always verifies/refuses missing secrets), names `app-stable-release.apk` while the workflow publishes `cloudstream-pro-${VERSION_NAME}.apk`, says 13 pinned domains while the config has 18, and has stale test counts/commit. | Regenerate the doc from workflows/config; fix stale claims; add assertions for artifact names/domain count. |
| MAN-01 | P3 | ✅ | `AndroidManifest.xml:119-183`; `ui/player/DownloadedPlayerActivity.kt:47-57, 88-115` | `DownloadedPlayerActivity` is exported with VIEW filters for `content`, `file`, `http`, `https` and `video/*`; `isPlayableUrl` accepts `file://` and `playUri` opens it with app privileges. Any app can force playback of private/local files or attacker URLs. | Drop `file` from the exported filter and `isPlayableUrl`; require `content://` with a URI grant or use a share-only `SEND` target; validate schemes/hosts. |
| DOC-02 | P3 | ✅ | `DOCUMENTATION.md:474-494, 518, 560, 596, 601, 733, 752, 822`; `FEATURES.md:27, 52`; `COMPATIBILITY.md:10, 12` | Hardcoded operator paths (`C:\Users\himanshu yadav\...`), 604-test claims, SDK 35 signing, action tags “v4/v7” while workflows use v6/v7, claimed LibVLC/MPV bindings that do not exist, Haze 2.1 vs 2.2.0. | Mark historical sections, rewrite current-state docs, remove local paths, generate versions/counts from the build. |
| DOC-03 | P3 | ✅ | `COMPATIBILITY.md:10, 12, 22, 28`; `FEATURES.md:52`; `gradle/libs.versions.toml:64`; `actions/temp/VlcPackage.kt:27-40`; `actions/temp/MpvPackage.kt:34-39`; `docs/verification-baseline.md:635`; `discoverium.yml:1-8`; `library/build.gradle.kts:162-165`; `DOCUMENTATION.md:354-423` | Stale Haze version, VLC/MPV claims, 13-vs-18 domain count, upstream `recloudstream/cloudstream` metadata in `discoverium.yml`/Dokka, and an outdated “Current Master Branch” commit list. | Update claims to match the catalog/code; point metadata at `XKILLER2006Y/cloudstream-pro` or label upstream references; regenerate/remove the stale commit log; add a docs consistency check. |
| FAST-01 | P3 | ✅ | `fastlane/metadata/android/en-US/title.txt`; `fastlane/metadata/android/*/changelogs/2.txt`; `nl-NL/`; `or/` | Only a versionCode-2 changelog exists while `versionCode = 84`; en-US title is “CloudStream”, not “CloudStream Pro”; `nl-NL` lacks a full description; `or` has only a changelog; no Fastfile/workflow reference. | Update/generate changelogs for the current versionCode, complete locales, and add a Fastfile or delete the dead metadata. |

---

## 11. Accepted risks / intentionally not re-reported

These are already documented in [`docs/verification-baseline.md`](verification-baseline.md) and are **not** counted as new findings:

- **BiometricAuthenticator CodeQL warning** — accepted; no new concrete bug found.
- **CloudflareKiller `runBlocking`/deadlock and `removeAllCookies` sharp edge** — `removeAllCookies` is removed in the Option A change (host-scoped clear + bounded TTL single-flight, `CloudflareHostTracker`/`CloudflareCachePolicy`); the `runBlocking`/bridge deadlock remains conditional on shared dispatcher saturation and plugin installation, with the Option C bridge redesign still deferred. The WebView POST-body bug (F-01) is a separate issue and is reported.
- **Gradle 10 upgrade blocked** — known toolchain constraint.
- **`UpdatedMatroskaExtractor` drift** — guarded by `gradle/matroska-upstream-baseline.json`, the JVM drift guard, and the CI upstream SHA-256/byte provenance check; manual re-port and device playback verification remain required when media3 is upgraded.
- **Node 20 migration** — completed in the baseline.
- **Lint 0 errors / 0 warnings; 38 hint-only `GradleDependency`/`NewerVersionAvailable` items** — informational, not defects.
- **`ACCESS_LOCAL_NETWORK` declared but targetSdk 36** — Android 17 enforcement is not active yet; CS-07 covers the latent denial path when targetSdk reaches 37.
- **Startup essential-plugin provisioning (DS-02)** — reported as a product/security decision, not silently changed in this audit's fixes.
- **WebDAV `http://` support (DS-08/SEC-01)** — fixing it changes user configuration; the fix batch adds validation with an explicit localhost exception and a clear error instead of silently accepting cleartext.
- **Plugin hash optionality (DS-04)** — requiring hashes can break third-party repositories; reported with a recommended migration path rather than a forced break.

---

## 12. Fix plan and PR mapping

The audit is delivered with focused fix batches. Each batch is a separate branch/PR off `standalone/main`, must be up to date with `main`, and must pass the required `build` context (unit tests, lint, `assemblePrereleaseDebug`, `:library:checkKotlinAbi`) before a squash merge.

### Batch 1 — Player and cast reliability (`fix/player-cast-audit`)

- PL-01 redact playback error logs
- PL-02 stop persisting the TV duration default
- PL-03 retry with a copied `ExtractorLink`
- PL-04 classify decoder/DRM errors before penalizing a source
- PL-05 generation ownership in `RepoLinkGenerator`
- PL-06 profile dialog initial selection
- PL-07 apply cache-size changes
- PL-09 include audio language in the ranking cache key
- PL-11 bound non-video local-library traversal
- CS-03 save progress on session end
- CS-11 rethrow cancellation in `enqueueNext`
- CS-07 respect the local-network permission result
- XC-14 move local-cast `ContentResolver` I/O off the main thread and query once
- XC-15 make `probeStream` fail closed on exceptions
- XC-16 fetch tail cache outside the entry monitor
- XC-17 safe HLS attribute parsing
- XC-18 dispatch auto-advance on the main dispatcher

### Batch 2 — Result/UI correctness and long-session lag (`fix/result-ui-audit`)

- AUD-01 action-ID collision
- AUD-02 `csshare:` argument order
- AUD-03 skip-loading partial results
- AUD-04 load generation/cancellation
- AUD-05 dismiss preview synchronously
- RS-02 `CustomMedia` play navigation
- RS-07 empty link/subtitle selection sheet
- RS-08 sync `+`/`-` null watched count
- UI-01 nested homepage expansion
- UI-02 include `hasNext` in the diff
- UI-03 stop persisting library search sort
- UI-05 rethrow schedule cancellation
- UI-06 guard TMDB suggestions
- UI-07 serialize preview updates
- UI-10 queue sort while loading
- F-08 bound the tracker cache
- NET-03 bounded parallel batch queueing
- HOME-01 avoid N+1 DataStore reads for resume watching
- UI-11 re-resolve the sync API on account switch
- UI-12 cancel/invalidate in-flight searches in `clearSearch()`
- UI-13 roll back failed/cancelled preview URL reservations
- UI-14 Discover load-more error state and retry
- UI-15 hide/disable default-account deletion
- UI-16 hide empty watch-status bookmarks
- UI-17 collision-free search history keys
- UI-18 cache valid empty weekly schedule results
- UI-19 forward `forceReload` to the home reload
- UI-20 clear stale search suggestions before debounce

### Batch 3 — Lifecycle, concurrency and security (`fix/lifecycle-security-audit`)

- RS-01 OAuth deep-link scheme/authority/state validation
- XC-01 cache MIUI detection and add a subprocess timeout
- XC-03 rethrow cancellation in `primeLocalJournal`
- XC-04 clear the local-network launcher on destroy
- XC-05 register downloads before start
- XC-06 per-Activity backup launcher + bounded read
- XC-09 cancellable WebDAV calls
- XC-10 remove the orphan testing scope
- XC-11 restore the classloader in `finally`
- XC-12 rethrow download cancellation
- NET-01 cap subtitle ZIP download/extraction
- NET-02 central filename sanitization
- NET-08 reject non-2xx HLS segment/init responses
- NET-10 encode torrent path segments correctly
- NET-11 stop persisting the OpenSubtitles password in plaintext
- NET-12 include `172.16/12` in the local-host exemption
- SEC-01/DS-08 validate WebDAV scheme
- BUILD-01 robust git-hash input
- F-02/F-04 host-boundary matching
- F-05 remove `absoluteValue`
- F-06 return null for unknown extractors
- DS-05 signature permission for the installer receiver
- NET-17 persist user-pause intent across service recreation
- LIB-04 fail-closed GitHub update digest verification

### Batch 4 - Library/KMP and download hardening (`fix/library-network-audit`)

- LIB-01 `loadExtractor` emitted-output truth
- LIB-02 live `AtomicMutableList` views/iterators + equality
- LIB-03 `getQualityFromName` fps suffix parsing
- LIB-05 build the plugin fixture APK for instrumentation tests
- LIB-07 WebView response charset parsing
- LIB-08 behavioral tests for the KMP fixes
- F-01 stop proxying WebView POSTs without a body
- F-03 explicit JVM `WebViewResolver` failure contract
- F-07 run the WebView script once per main-frame page
- NET-09 make DASH export cancellation await Transformer stop
- NET-13 Coil headers + header-aware bitmap cache key
- NET-14 quote-aware HLS KEY/MAP attribute parsing
- NET-15 join the HLS refresher/fileChecker before finalization
- NET-16 key stream probe cache by headers/referer/quality
- NET-18 BCP-47 regional fallback for subtitle languages

### Deferred / needs a product decision

- DS-02 startup essential-plugin provisioning
- DS-04 mandatory plugin hashes
- DS-10 fail-closed `SecureStore` migration
- REL-01/REL-02 release tag/secret policy (needs repository secrets and release-process sign-off)
- CI-01/CI-02 action SHA pinning and job split (large workflow change; do separately to keep the release path stable)
- DS-01 remote sync allowlist validation (needs a data migration/test matrix)
- CS-01/CS-02 app-scoped Cast listener and browser-session expiry (larger lifecycle refactor; CS-03/CS-11 are the safe first step)
- CS-05 HLS credential stripping (needs proxy integration tests)

---

## 13. Verification protocol

For every fix batch:

1. Branch from the current `standalone/main` and keep the branch up to date.
2. Add or update a JVM-safe test. Prefer pure helpers and runtime behaviour over source-string assertions (see F-10).
3. Push and wait for the required `build` context: `:app:testPrereleaseDebugUnitTest`, `:app:lintPrereleaseDebug`, `:app:assemblePrereleaseDebug`, `:library:checkKotlinAbi`.
4. Only squash-merge after the required checks are green on the up-to-date branch.
5. After all batches merge, dispatch `release.yml` from `main` with `tag=pre-release`, `prerelease=true`, `dry_run=false`.
6. Verify the new prerelease: asset name, byte size, SHA-256, `SHA256SUMS.txt`, release body commit, and signature/provenance.
7. Optionally install the released APK on the rooted `CPH2487` device and check logcat for the fixed paths (cast connect/disconnect, playback error, update dialog).

### Baseline reference

- Required CI context: `build`
- Release workflow: `.github/workflows/release.yml`
- Previous verified prerelease: run `50774740032`, APK `app-prerelease-release.apk`, 82,959,708 bytes, SHA-256 `1f0e6eea21026c33aed918054d99b74301bbca2f2248bb0a0285488eef89b8b7`, commit `0f055b9a2`
- Device: OnePlus 11R `CPH2487`, Android 17 / SDK 37, build `CP2A.260605.016 release-keys`, KernelSU root, ADB serial `a9090b55`
