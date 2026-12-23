# CloudStream Pro - Full Codebase Audit Follow-up

- **Date:** 2026-12-23
- **Baseline:** `standalone/main` @ `15da85ac1a469bf0fd4c0f21f45c40a887fd994d` (PR #116 merged; includes PRs #108-#116)
- **Previous audit:** [`docs/full-audit-2026-12-21.md`](full-audit-2026-12-21.md) (152 findings at `0f055b9a2d921f7a703f9b4f7c145bb953ff9243`)
- **Scope:** `app`, `library`, `shared`, `desktopApp`, Gradle/CI/release, manifest, tests, docs
- **Method:** read-only current-tree review focused on residual or incomplete fixes from the previous audit and on candidate regressions introduced by PRs #108-#116. Every logged item was source-verified with exact current-tree lines. Prior report IDs are referenced only for deduplication and mapping.
- **Constraint:** static review plus user-authorized local warm-cache Gradle tests and transient JVM probes (removed after evidence capture; see section 12). The audit phase was read-only; the subsequent user-authorized fix phase implemented all 20 findings with regression tests (see section 14). [`docs/verification-baseline.md`](verification-baseline.md) remains the CI/fix baseline.
- **Out of scope / not re-reported:** accepted risks in `docs/verification-baseline.md`, prior report findings that are fixed or unchanged, and candidates without static proof

## Severity legend

| Level | Meaning |
|---|---|
| **P1** | Data loss, credential exposure, crash/ANR, feature completely broken, or a security boundary bypass |
| **P2** | Common-path correctness, lifecycle/leak, reliability, or meaningful performance regression |
| **P3** | Edge case, polish, documentation, or enhancement |
| **ENH** | Explicit performance/UX enhancement rather than a defect |

## Label legend

| Label | Meaning |
|---|---|
| `new` | Newly introduced defect after the previous baseline with no prior finding to which it maps |
| `regression` | A previous fix is incomplete, or a post-baseline change broke or reintroduced behavior covered by a prior finding |
| `pre-existing` | Defect already present at the previous baseline `0f055b9a2d921f7a703f9b4f7c145bb953ff9243`; newly verified here |

## Status legend

| Mark | Meaning |
|---|---|
| `Verified` | Exact lines were read in the current tree and the defect follows directly from them |
| `Spot-checked` | Reported by area review and spot-checked; a focused test should precede the fix |
| `Reported` | Reported with evidence, not individually reproduced yet |

---

## 1. Executive summary

**20 findings** were logged: **0 P1**, **14 P2**, **6 P3/ENH** (6 P3, 0 ENH).

**Label totals:** 0 `new`, 4 `regression`, 16 `pre-existing`.

**Status totals:** 20 `Verified`, 0 `Spot-checked`, 0 `Reported`.

The main themes are:

1. **Four fixes from #115/#116 are incomplete and introduced new failure modes.** Existing-release asset replacement still deletes all live assets before upload/verify (`N-REL-01`); `SecureStore`'s legacy `.orEmpty()` wrappers turn encryption/decryption failures into blank passwords (`N-DS-02`); `DataStore` updates its delegate cache before a fail-closed refusal (`N-DS-01`); and local plugin dual-delete has no rollback (`N-DS-03`).
2. **Credential stripping is implemented for one route and missed on adjacent routes.** HLS key requests use `keyHeadersFor`, and HLS playlist handling uses `buildUpstreamHeaders`/`executeUpstreamRequest`, but CastProxy `/sub/` sends raw `sub.headers` and M3U8 segment/init requests send full `headers` across hosts (`N-CAST-01`, `N-NET-01`).
3. **Download state changes are check-then-write races.** Direct, HLS and DASH paths overwrite `IsStopped`/`IsPaused` after checks, and `DownloadQueueService` iterates and compound-checks `Collections.synchronizedSet` instances without a single lock (`N-NET-03`, `N-NET-04`).
4. **Untrusted input can still trigger unbounded allocation or staging.** The fMP4 parser trusts a 32-bit `sampleCount` before allocation, the JS interpreter accepts arbitrarily large `new Array(n)`, and plugin downloads copy the full response to cache before hashing and without a byte cap (`N-LIB-01`, `N-LIB-02`, `N-NET-05`).
5. **User-visible edge regressions remain in media and UI paths.** Embedded phone trailer visibility is suppressed by a missing `super` call, cache-size changes are ignored by a static CS3 cache, prerelease updates select the oldest matching release, Fcast keeps stale devices after `stop()`, TV resume state stays stale when null, the legacy account screen can delete the protected default account, the actor web-search intent lacks manifest visibility, and the test filter has no Fatal chip (`N-PL-01`, `N-PL-02`, `N-XC-01`, `N-CAST-02`, `N-RS-02`, `N-RS-01`, `N-RS-03`, `N-UI-01`).

### Priority order

| # | ID | Why it matters |
|---|---|---|
| 1 | N-REL-01 | Failure during an existing-release rerun deletes all published assets |
| 2 | N-DS-02 | `SecureStore` failure can silently blank/overwrite a stored WebDAV password |
| 3 | N-DS-03 | Partial local-plugin deletion leaves one copy behind and can resurrect it |
| 4 | N-CAST-01 | CastProxy subtitle fetch forwards raw credentials outside the shared credential policy |
| 5 | N-NET-01 | HLS segment/init requests forward playlist credentials to cross-host URLs |
| 6 | N-NET-03 | Stop/Pause can be overwritten and the download continues or completes |
| 7 | N-NET-04 | Pause/resume set races can crash or auto-resume a user-paused download |
| 8 | N-PL-01 | Phone result-screen embedded trailer never becomes visible |
| 9 | N-XC-01 | Prerelease updater can download the oldest prerelease while comparing against the latest tag |
| 10 | N-RS-01 | Legacy account edit flow bypasses the default-account deletion guard |

### Counts by area

| Area | Findings | P1 | P2 | P3 | ENH | Regressions |
|---|---:|---:|---:|---:|---:|---:|
| Player and playback | 2 | 0 | 1 | 1 | 0 | 0 |
| Cast and LAN fallback | 2 | 0 | 2 | 0 | 0 | 0 |
| Result/detail flow | 3 | 0 | 2 | 1 | 0 | 0 |
| Network, downloads, subtitles, storage | 5 | 0 | 3 | 2 | 0 | 0 |
| Data, sync, plugins, services | 3 | 0 | 2 | 1 | 0 | 3 |
| Library, shared, tests | 2 | 0 | 2 | 0 | 0 | 0 |
| Settings/UI | 1 | 0 | 0 | 1 | 0 | 0 |
| Cross-cutting update/concurrency | 1 | 0 | 1 | 0 | 0 | 0 |
| CI, build, release | 1 | 0 | 1 | 0 | 0 | 1 |
| **Total** | **20** | **0** | **14** | **6** | **0** | **4** |

---

## 2. Player and playback

| ID | Sev | Label | Status | Location | Code proof / impact | Recommended fix |
|---|---|---|---|---|---|---|
| N-PL-01 | P2 | pre-existing | Verified | `app/src/main/java/com/lagradost/cloudstream3/ui/result/ResultTrailerPlayer.kt:159-167`; `app/src/main/java/com/lagradost/cloudstream3/ui/result/ResultFragmentPhone.kt:256, 277-283, 285-322, 326, 351, 448` | `ResultTrailerPlayer.playerDimensionsLoaded` sets `playerWidthHeight`, calls `fixPlayerSize()` and applies rotation, but never calls `super.playerDimensionsLoaded(width, height)`. Only the base method sets `hasTrailerVideoReady = true` and calls `updateTrailerVisibility(showTrailer = true)` (`277-283`). `loadTrailer` resets the flag and hides the holder (`326, 351`), and inherited `onResume` hides it again while the flag is false (`448`). The embedded trailer remains hidden behind the poster. | Call `super.playerDimensionsLoaded(width, height)` first (or have the base method handle dimension state and have this override only perform sizing/rotation), then test that a valid trailer becomes visible on the phone result screen. |
| N-PL-02 | P3 | pre-existing | Verified | `app/src/main/java/com/lagradost/cloudstream3/ui/player/CS3IPlayer.kt:159-160, 862, 1405-1412`; `app/src/main/java/com/lagradost/cloudstream3/ui/player/PlayerDataSourceFactory.kt:219-254` | `simpleCache` is a companion-level static (`862`) and is only created when it is null and `simpleCacheSize > 0L` (`1405-1406`). It is never cleared, closed or recreated. `PlayerDataSourceFactory.getCache` now releases/recreates on a cache-size change or disable (`219-254`), but `CS3IPlayer` keeps the old `SimpleCache` reference for the process lifetime. Changing or disabling the cache-size setting remains ineffective on already-used instances, and a released cache can remain referenced. | Remove the static `simpleCache` field and ask `PlayerDataSourceFactory.getCache` on each creation, or store the configured size and release/recreate when it changes; add a test that changes the setting twice and disables it. |

---

## 3. Cast and LAN fallback

| ID | Sev | Label | Status | Location | Code proof / impact | Recommended fix |
|---|---|---|---|---|---|---|
| N-CAST-01 | P2 | pre-existing | Verified | `app/src/main/java/com/lagradost/cloudstream3/cast/CastProxyServer.kt:966-980, 1650-1695, 1841-1857, 1864-1911` | `/sub/` resolves a session subtitle and calls `proxySubtitle` (`966-980`). `proxySubtitle` builds `Request.Builder().url(httpUrl)`, copies every entry of `sub.headers` verbatim (`1685-1686`), then executes with `app.baseClient.newCall(...).execute()` (`1691-1692`). It bypasses `buildUpstreamHeaders` (`1841-1857`), which strips credentials through `CastProxyUpstreamPolicy.shouldStripCredentials`/`isCredentialHeader`, and bypasses `executeUpstreamRequest` (`1864-1911`), which validates redirect origins. A subtitle on another host receives the original link's credential headers and redirects are unconstrained. | Route subtitle fetches through the same origin-aware header builder and redirect policy; strip `Cookie`, `Authorization`, `Proxy-Authorization` and similar credential headers when target origin differs; add a cross-host subtitle redirect/header test. |
| N-CAST-02 | P2 | pre-existing | Verified | `app/src/main/java/com/lagradost/cloudstream3/actions/temp/fcast/FcastManager.kt:64-97, 248-251`; `app/src/main/java/com/lagradost/cloudstream3/actions/temp/fcast/FcastAction.kt:30, 39`; `app/src/main/java/com/lagradost/cloudstream3/MainActivity.kt:2106-2107` | `_currentDevices` is a static companion list (`250-251`). `FcastManager.stop()` unregisters discovery, clears the resolve queue and nulls `nsdManager` (`67-97`), but never clears `_currentDevices`. `MainActivity` calls `stop()` on the old manager then creates a new one (`2106-2107`). `FcastAction.shouldShow` and the device picker read the static list (`30, 39`), so stale devices remain visible and selectable after discovery stops and can cause failed casts. | Clear `_currentDevices` in `stop()` or scope the list to the manager instance; add a test that stop removes all devices and hides the action. |

---

## 4. Result/detail flow

| ID | Sev | Label | Status | Location | Code proof / impact | Recommended fix |
|---|---|---|---|---|---|---|
| N-RS-01 | P2 | pre-existing | Verified | `app/src/main/java/com/lagradost/cloudstream3/ui/home/HomeFragment.kt:726, 905-907`; `app/src/main/java/com/lagradost/cloudstream3/ui/home/HomeParentItemAdapterPreview.kt:579-603`; `app/src/main/java/com/lagradost/cloudstream3/ui/account/AccountViewModel.kt:69-90`; `app/src/main/java/com/lagradost/cloudstream3/ui/account/AccountHelper.kt:73-74`; `app/src/main/java/com/lagradost/cloudstream3/ui/account/AccountAuditHelpers.kt:5-19`; compare `app/src/main/java/com/lagradost/cloudstream3/ui/account/AccountViewModel2.kt:95-123` | The legacy home path creates `AccountViewModel`, wires long-press account edit to `showAccountEditDialog`, and passes `handleAccountDelete` (`HomeFragment.kt:726, 905-907`; `HomeParentItemAdapterPreview.kt:579-603`). `showAccountEditDialog` only hides Delete for new accounts (`AccountHelper.kt:73`), not for the default account. `AccountViewModel.handleAccountDelete` removes the account key and rewrites accounts without calling `AccountDeletionPolicy.canDelete` (`69-90`), unlike the Compose path (`AccountViewModel2.kt:95-98`). The protected default account can be deleted and its keys removed. | Apply `AccountDeletionPolicy.shouldShowDeleteButton`/`canDelete` in the legacy dialog and `handleAccountDelete`; hide Delete for the default key and add a test for both Compose and legacy delete callbacks. |
| N-RS-02 | P3 | pre-existing | Verified | `app/src/main/java/com/lagradost/cloudstream3/ui/result/ResultFragmentTv.kt:529-537`; compare `app/src/main/java/com/lagradost/cloudstream3/ui/result/ResultFragmentPhone.kt:854-860` | When `viewModel.resumeWatching` emits null, the TV observer returns immediately at `531-533` without restoring the play buttons or hiding `resultResumeSeries`. The phone observer explicitly hides the resume parent, shows the play parent and hides progress (`854-860`). After a non-null resume state becomes null on TV, the stale resume button/click listener from the previous emission remains visible and the normal play buttons stay hidden. | Mirror the phone null branch on TV: hide `resultResumeSeries`/progress, show `resultPlayMovie`/`resultPlaySeries`, restore focus, and clear stale listener state. |
| N-RS-03 | P2 | pre-existing | Verified | `app/src/main/java/com/lagradost/cloudstream3/ui/result/ActorFilmographySheet.kt:385-396`; `app/src/main/AndroidManifest.xml:33-82` | `searchActorOnWeb()` creates an implicit `Intent(Intent.ACTION_WEB_SEARCH)` and only starts it when `intent.resolveActivity(context.packageManager) != null` (`388-395`). The manifest `<queries>` block contains only VIEW video/HLS/magnet intents and package entries (`33-82`); there is no `ACTION_WEB_SEARCH` intent query. On Android 11+ package visibility hides matching search/browser handlers from `resolveActivity`, so `canResolve` is false and the web-search button does nothing. | Add a `<queries><intent><action android:name="android.intent.action.WEB_SEARCH" /></intent></queries>` entry, or launch the implicit intent directly inside `ActivityNotFoundException` handling; verify on API 30+. |

---

## 5. Network, downloads, subtitles, storage

| ID | Sev | Label | Status | Location | Code proof / impact | Recommended fix |
|---|---|---|---|---|---|---|
| N-NET-01 | P2 | pre-existing | Verified | `library/src/commonMain/kotlin/com/lagradost/cloudstream3/utils/M3u8Helper.kt:541-552, 658-669, 751-765` | `resolveLink` builds `requestHeaders` from the full playlist `headers` (plus `Range`) and sends them to `ts.url` (`545-552`). `fetchInitializationRaw` does the same for `header.url` (`662-669`). Only key requests use `keyHeadersFor` (`751-765`), which compares hosts and strips `authorization`/`cookie` when the key is cross-host. A playlist can point a segment or init segment at an attacker host and receive the original credentials. | Apply the same origin-aware header filtering to segment and init requests (prefer a shared helper for keys, segments and init), stripping credential headers across hosts; add a cross-host playlist test with `Authorization`/`Cookie`. |
| N-NET-02 | P3 | pre-existing | Verified | `library/src/commonMain/kotlin/com/lagradost/cloudstream3/utils/M3u8Helper.kt:741-749, 1056-1060, 545-549, 662-666` | `parseByteRange` parses the optional offset with `parts.getOrNull(1)?.toLongOrNull()`. Only a non-null negative offset is rejected (`746-747`); a non-numeric or overflowing offset becomes null, indistinguishable from a legitimately omitted offset. Chaining then uses `raw.offset ?: (rangeEndByUrl[url] ?: 0L)` (`1057`), and resolvers use `range.offset ?: 0L` (`548, 665`). A malformed `length@offset` silently fetches from 0 or the previous range end, producing wrong bytes or reading an unintended range. | Distinguish omitted offset from malformed offset (`parts.size == 2` with null parse must reject the tag), validate overflow/length, and add parser tests for `100@abc`, overflow, and chained offsets. |
| N-NET-03 | P2 | pre-existing | Verified | `app/src/main/java/com/lagradost/cloudstream3/utils/downloader/DownloadManager.kt:340-351, 895, 936-950, 1107-1127, 1145, 1277, 1287-1313, 1547-1569, 1847-1852, 1865-1867, 1872-1915` | The stop handler writes `type = IsStopped` (`347-350`), but state transitions are non-atomic check-then-write pairs. Direct sets `IsPending` at `895` before the stop check at `936-941`, then writes `IsDownloading` at `944-945`; HLS sets `IsPending` at `1277`, checks at `1287-1292`, then unconditionally writes `IsDownloading` at `1313`; DASH checks `IsStopped` at `1847-1851` and immediately writes `IsDownloading` at `1852`. The DASH poll job also rewrites `IsPaused` to `IsDownloading` at `1865-1867`, defeating pause. Final writes to `IsDone` at `1145`, `1569` and `1915` are unguarded after earlier stop checks. A Stop/Pause arriving in any window is lost and the download continues or marks itself complete. | Serialize metadata transitions under one lock/mutex or use an atomic state machine; never write `IsDownloading`/`IsDone` unless the state is still pending/running; make the DASH poll loop preserve `IsPaused`/`IsStopped`; add latch tests for Stop/Pause in each path. |
| N-NET-04 | P2 | pre-existing | Verified | `app/src/main/java/com/lagradost/cloudstream3/services/DownloadQueueService.kt:64-66, 150-153, 197-203, 259-303, 351-360, 564` | `autoPausedIds` and `userPausedIds` are `Collections.synchronizedSet` (`64-66`), which requires external synchronization for iteration and compound operations. `hasPendingNetworkResume` calls `autoPausedIds.any` (`151`), `restorePauseCauses` iterates `userPausedIds` (`197`), and `triggerAutoResume` iterates/filter the sets (`259-303`) without a shared lock. It also checks `!userPausedIds.contains(id)` and then removes/clears/resumes across separate synchronized calls (`263-269`, `295-301`), racing the pause event handler (`357-359`) and automatic pause code (`228-236`). Only the snapshot at `564` is synchronized. Concurrent mutation can throw `ConcurrentModificationException` or auto-resume a download the user paused in the check-to-write window. | Guard every read, snapshot, compound check and mutation under one lock or a single-threaded actor/Mutex; re-check `userPausedIds` under the same lock before clearing pause cause or dispatching Resume; add concurrent pause/resume tests. |
| N-NET-05 | P3 | pre-existing | Verified | `app/src/main/java/com/lagradost/cloudstream3/plugins/RepositoryManager.kt:354-355, 360-382` | `downloadPluginToFile` validates HTTPS and expects a SHA-256 (`354-355`), creates a temp file in `context.cacheDir` (`360`), then copies the entire response with `bodyStream.copyTo(fileSteam)` (`373-377`) before hashing at `379-382` and before any size limit is applied. A malicious or oversized response can fill app cache/storage and consume I/O before the hash mismatch is detected; unverified bytes are written to disk even when subsequently rejected. | Enforce a hard byte cap while streaming and abort as soon as it is exceeded, hash incrementally or after the capped temp file, and keep staging in an app-private temp directory; add an oversized-body test asserting no unbounded write and cleanup. |

---

## 6. Data, sync, plugins, services

| ID | Sev | Label | Status | Location | Code proof / impact | Recommended fix |
|---|---|---|---|---|---|---|
| N-DS-01 | P3 | regression | Verified | `app/src/main/java/com/lagradost/cloudstream3/utils/DataStore.kt:50-62, 250-269`; `app/src/main/java/com/lagradost/cloudstream3/CloudStreamApp.kt:160-162` | The property delegate assigns `cache = t` and `cachedGen` (`55-56`) before calling `setKeyClass` (`60`). In `setKey`, the new fail-closed sensitive-path branch returns from the lock at `256-259` when `SecureStore.encryptOrNull(raw)` returns null, without writing to SharedPreferences. The catch at `265-267` also leaves the cache advanced. The delegate therefore returns the unsaved value until process death while disk still has the old/missing value; after restart the value reverts. | Only update the cache after persistence succeeds, or invalidate/restore the cache when `setKey` refuses or fails; make `setKey` return success so the delegate can decide. Test encryption failure and exception paths. |
| N-DS-02 | P2 | regression | Verified | `app/src/main/java/com/lagradost/cloudstream3/utils/SecureStore.kt:91-98`; `app/src/main/java/com/lagradost/cloudstream3/ui/settings/SettingsUpdatesScreen.kt:341-343, 398`; `app/src/main/java/com/lagradost/cloudstream3/cloudsync/CloudSyncSettings.kt:25-35` | The legacy wrappers added in #115 return `encryptOrNull(plainText).orEmpty()` and `decryptOrNull(cipherText).orEmpty()` (`96, 98`). The WebDAV settings dialog initializes the password field from `SecureStore.decrypt(...)` (`341-343`) and on confirm always writes `SecureStore.encrypt(password)` (`398`). A decrypt failure becomes a blank field; confirming then persists an encryption of an empty string (or an empty value if encryption also fails), overwriting the stored password. `CloudSyncSettings.webDavConfig` also receives `""` on decrypt failure and proceeds without error (`25-35`). | Return nullable/typed results from `SecureStore` and require callers to distinguish decrypt failure from an actually empty password. On decrypt failure preserve existing ciphertext and show an error; on encrypt failure refuse the save. Add tests for corrupt ciphertext and keystore failure. |
| N-DS-03 | P2 | regression | Verified | `app/src/main/java/com/lagradost/cloudstream3/plugins/LocalPluginSync.kt:154-168`; `app/src/main/java/com/lagradost/cloudstream3/plugins/PluginManager.kt:999-1031`; callers `app/src/main/java/com/lagradost/cloudstream3/ui/settings/extensions/PluginsViewModel.kt:183-190`; `app/src/main/java/com/lagradost/cloudstream3/ui/settings/extensions/AndroidRepositoryManager.kt:301-305` | #115 added `deleteBoth(destination, source)`, which deletes destination first (`160-162`), then source (`163-165`), combines results and returns whether neither remains. It performs no rollback. `PluginManager.deletePlugin` returns false immediately when `deleteBoth` fails (`1010-1012`), before unloading, deleting plugin data or deleting the `secure_plugins` copy (`1014-1024`). If the source delete fails after destination is gone, the source remains and is copied back by the next sync (resurrection); if the destination delete fails after source deletion, one copy is gone while the function reports failure. | Make dual-delete rollback-safe: quarantine or copy both files before deleting, delete source first only after confirming writability, restore the removed copy on the second failure, and only clear plugin state after both are gone; inject failures into each delete step in tests. |

---

## 7. Library, shared, tests

| ID | Sev | Label | Status | Location | Code proof / impact | Recommended fix |
|---|---|---|---|---|---|---|
| N-LIB-01 | P2 | pre-existing | Verified | `library/src/commonMain/kotlin/com/lagradost/cloudstream3/utils/Fmp4Cbcs.kt:190-220, 230-245` | `sampleCount` comes from `u32(data, q).toInt()` (`190`) and the only guard is `sampleCount < 0` (`199`); any value from 0 through `Int.MAX_VALUE` is accepted. The parser immediately allocates `IntArray(sampleCount)` (`201`), then `arrayOfNulls<ByteArray>(sampleCount)` and `arrayOfNulls<List<IntArray>>(sampleCount)` (`219-220`) before confirming the box/data contains that many samples. A malicious `trun` can request huge arrays and trigger `OutOfMemoryError`. | Validate `sampleCount` against `trun`/box remaining bytes and a hard maximum sample count before allocating; bound `countSubs` and subsample arrays similarly; add malformed/oversized `trun` tests. |
| N-LIB-02 | P2 | pre-existing | Verified | `library/src/commonMain/kotlin/com/lagradost/cloudstream3/utils/JsInterpreter.kt:1049-1060, 1138-1151` | The `Array` constructor accepts a single Double length, converts it to `Int`, checks only finite/non-negative/integral (`1050-1055`), then allocates `MutableList(len) { Unit }` (`1056`). A call such as `new Array(2147483647)` consumes one instruction and can OOM before `checkBudget` (`1138-1151`) accounts for memory; there is no maximum array length or allocation budget. | Enforce a bounded maximum array length and charge array allocations against the interpreter budget/limit; throw a script-visible `RangeError`/execution-limit error instead of attempting huge allocation. Add tests for large and boundary lengths. |

---

## 8. Settings and UI

| ID | Sev | Label | Status | Location | Code proof / impact | Recommended fix |
|---|---|---|---|---|---|---|
| N-UI-01 | P3 | pre-existing | Verified | `app/src/main/java/com/lagradost/cloudstream3/ui/settings/testing/TestScreen.kt:195-214, 276-303, 413-417`; `app/src/main/java/com/lagradost/cloudstream3/ui/settings/testing/TestViewModel2.kt:74-80`; `shared/src/commonMain/kotlin/com/lagradost/cloudstream4/state/LogState.kt:9-18, 31-32` | `LogLevel.Fatal` exists (`LogState.kt:10`) and test results map both `Fatal` and `Error` to failed (`TestScreen.kt:414`), but the filter row has chips for Verbose, Info, Warning and Error only (`276-303`). `SelectSingleButton` toggles a single `LogLevel` (`195-214`) and `FilterTestResults` requires `levelFilter.contains(result.highestLogLevel)` (`TestViewModel2.kt:79-80`). Selecting the Failed/Error chip therefore filters out Fatal results; there is no Fatal chip or combined failed set. No production `.f(` call sites were found, so current impact is limited to future or library Fatal logs. | Make the Failed chip represent both `Error` and `Fatal` (e.g. group level predicates) or add a Fatal chip and count; test that selecting Failed includes Fatal results. |

---

## 9. Cross-cutting update/concurrency

| ID | Sev | Label | Status | Location | Code proof / impact | Recommended fix |
|---|---|---|---|---|---|---|
| N-XC-01 | P2 | pre-existing | Verified | `app/src/main/java/com/lagradost/cloudstream3/utils/InAppUpdater.kt:188-230` | GitHub's releases endpoint returns releases newest first, but `getPreReleaseUpdate` selects `response.lastOrNull { rel -> rel.prerelease || rel.tagName == "pre-release" }` (`201-203`), i.e. the oldest matching prerelease. The asset is taken from that old release (`205-211`), while `tagReq` reads the current `pre-release` tag (`213-220`) and `Update.shouldUpdate` compares `currentCommitHash()` against that tag's commit (`223-230`). With multiple prereleases the updater can offer/download an old APK while reporting the newest tag's commit, causing repeated update prompts or downgrade behavior. | Select the newest matching release by `publishedAt`/`createdAt` descending (or `firstOrNull` if API ordering is assumed), preferably match `tagName == "pre-release"` explicitly, and verify the chosen asset belongs to the tag commit; test with several prerelease records. |

---

## 10. CI, build, release

| ID | Sev | Label | Status | Location | Code proof / impact | Recommended fix |
|---|---|---|---|---|---|---|
| N-REL-01 | P2 | regression | Verified | `.github/workflows/release.yml:497-515, 465-490` | For a new release, #116 creates a draft, uploads, verifies and only then publishes (`497-506`). For an existing release (`RELEASE_EXISTED=true`), it first deletes every current asset in a loop (`509-511`), then uploads (`512`), verifies (`513`) and edits release metadata (`514`). If upload or verification fails, the already-published release is left with missing assets; there is no staging or rollback. The prior force-push ordering issue is superseded, but this replacement path introduced a new failure mode. | Stage new assets in a separate draft/temporary release or upload under temporary names, verify all files, then atomically switch/replace and remove old assets; on failure preserve the original assets. Add a workflow failure-injection test or dry-run check. |

---

## 11. Prior-fix and regression mapping

| Finding | Prior report / fix relation | Assessment |
|---|---|---|
| N-REL-01 | Prior `REL-03`; #116 release hardening (`15da85ac1`) | `regression`: tag ordering was fixed, but existing-release asset replacement now deletes live assets before upload/verify. |
| N-DS-02 | Prior `DS-10`; #115 `SecureStore` hardening (`a1ed3e403`) | `regression`: new legacy `.orEmpty()` wrappers convert failures into blank secrets and overwrite stored passwords. |
| N-DS-01 | Prior `DS-10`; #116 sensitive-path fail-closed write (`15da85ac1`) | `regression`: delegate cache is updated before `setKey` can refuse the write, leaving cache/disk divergence. |
| N-DS-03 | Prior `DS-09`; #115 local plugin deletion (`a1ed3e403`) | `regression`: dual-delete now removes source but has no rollback and returns before other cleanup on partial failure. |
| N-PL-02 | Prior `PL-07`; #108 cache fix (`76e38cea7`) | `pre-existing` residual: `PlayerDataSourceFactory` recreates/releases caches on size changes, but `CS3IPlayer` still caches the first `SimpleCache` in a static field. |
| N-CAST-01 | Prior `CS-05` (adjacent, distinct route) | `pre-existing`: shared origin-aware credential policy exists for HLS/proxy paths but `/sub/` bypasses it; not restated as `CS-05`. |
| N-NET-01 | Prior `NET-08`/`NET-14` (adjacent; #111 hardening) | `pre-existing`: key requests strip cross-host credentials, but segment/init requests still send full playlist headers; distinct from prior status/parser findings. |
| N-NET-03 | Prior `NET-09`/`NET-15` (adjacent; #110/#111) | `pre-existing`: state-transition races across direct/HLS/DASH are distinct from the prior Transformer/HLS finalization findings. |
| N-NET-04 | Prior `NET-17`; #110 persisted pause causes (`e7a267868`) | `pre-existing`: persistence was added, but in-memory synchronized-set iteration/compound checks remain racy; distinct from restart persistence. |
| N-RS-01 | Prior `UI-15` (adjacent; compose path) | `pre-existing`: `AccountDeletionPolicy` exists and Compose uses it, but legacy `AccountViewModel.handleAccountDelete` and dialog still allow deleting the default account. |
| N-PL-01, N-RS-02, N-RS-03, N-CAST-02, N-NET-02, N-NET-05, N-LIB-01, N-LIB-02, N-UI-01, N-XC-01 | No prior report equivalent | `pre-existing`: newly verified residual defects in current tree; not duplicates of prior rows. |

### Confirmed fixed or superseded prior items (not counted)

- `NET-06`/`XC-05`: queue-start cancellation is fixed in `DownloadQueueService.kt:565-570`; the instance is registered before `startDownload()`. The remaining pause-set race is `N-NET-04`.
- Prior `REL-03`: force-pushing the rolling tag before assets is superseded by upload/verify before tag movement (`release.yml:517-529`). The remaining existing-release asset deletion is `N-REL-01`.
- Repository HTTPS/hash validation from prior `DS-04`: `RepositoryManager.kt:354-355` requires HTTPS and SHA-256; only the unbounded pre-hash temp staging remains (`N-NET-05`).
- `AccountDeletionPolicy` is implemented in `AccountAuditHelpers.kt:5-19` and used by Compose (`AccountViewModel2.kt:95-98`); only the legacy path remains (`N-RS-01`).

### Pruned candidates (not logged)

- Absent `UnshortenUrl.kt` candidate: file does not exist in current tree.
- `DownloadQueueManager.popQueue` registration: fixed; see `DownloadQueueService.kt:565-570`.
- `GeneratorPlayer` mirror ping-pong: not proven from current code, dropped.
- Unverified cast lifecycle candidates: dropped without source proof.
- `TvCastManager.autoAdvanceNextEpisode` stale-advance: guards are present at `TvCastManager.kt:1544-1545`, dropped.
- `AccountSelectActivity2` token-gating candidate: gating is present at `AccountSelectActivity2.kt:41-60, 68-75`; launch path is `AccountHelper.kt:371-377`; comparison test is `WholeProjectAuditRegressionTest.kt:41`, dropped.
- `PackageInstaller` dynamic-receiver signature-permission candidate: `PackageInstaller.kt:174-187` targets the manifest `PackageInstallerStatusReceiver` (`AndroidManifest.xml:295-297`) through an explicit `PendingIntent`, so install status does not depend on the protected dynamic receiver (`PackageInstaller.kt:236-251`); the permission only restricts any implicit `INSTALL_ACTION` sender, dropped.
- `OpenSubtitlesApi.storedLoginPayload` token-refresh candidate: `OpenSubtitlesApi.kt:48-59, 93-95` intentionally strips the password, and `OpenSubtitlesPayloadTest.kt:14-31` verifies that payload shape; `refreshToken` returning null after expiry is the documented re-authentication tradeoff (`OpenSubtitlesApi.kt:48-52`), dropped.

---

## 12. Deep testing performed

The audit review was static-only. After explicit user authorization to deepen verification, local warm-cache Gradle unit tests and transient JVM probes were run against the current tree. No tracked files were modified during the audit or probe phase; all transient probe files were deleted before the final audit-phase suite rerun. Post-fix suite totals are recorded in section 14.

### Commands and results

- `.\gradlew.bat :app:testPrereleaseDebugUnitTest --offline --console=plain` - PASS (pre-fix baseline): 106 suites, 872 tests, 0 failures, 0 errors, 0 skipped.
- `.\gradlew.bat :library:jvmTest --offline --console=plain --rerun-tasks` - PASS (pre-fix baseline): 21 suites, 636 tests, 0 failures, 0 errors, 0 skipped.
- Remote GitHub Actions runs observed at HEAD `15da85ac1`: CI `build` run `50868919342` success (2026-12-21); Nightly run `51299875808` success (2026-12-23); Instrumentation run `50868919186` success.

### Transient JVM probes (9 tests, all passed; files removed)

| Target | Probe result |
|---|---|
| `N-NET-01` | Cross-host HLS segment and initialization requests both received the playlist `Authorization` and `Cookie` headers from local loopback servers. A key request to the same hostname on a different port also received playlist credentials, showing `keyHeadersFor` is host-only rather than origin-aware. |
| `N-NET-02` | Malformed byte ranges `100@abc` and `100@999999999999999999999999` were treated as omitted offsets and chained, producing `bytes=0-99` followed by `bytes=100-199`. |
| `N-LIB-02` | `evalJsInternal("new Array(1000000).length", maxInstructions = 10)` returned `1000000.0`, proving allocation succeeds without being charged against the instruction budget. `Int.MAX_VALUE` was not executed to avoid OOM; the bounded probe already exceeds the budget by orders of magnitude. |
| `N-CAST-01` | Cross-origin CastProxy `/sub/` fetch received raw `Cookie`, `Authorization`, `Proxy-Authorization` and `X-Keep` headers. A cross-origin subtitle redirect was followed to the second loopback host. |
| `N-CAST-02` | Populating static `_currentDevices`, then calling `FcastManager.stop()`, left the device list non-empty. |
| `N-UI-01` | `FilterTestResults().setLevel(persistentSetOf(LogLevel.Error))` included `Error` results and excluded `Fatal` results. |
| `N-DS-03` | Existing `Batch5DownloadsPluginsSecurityTest` (`app/src/test/java/com/lagradost/cloudstream3/Batch5DownloadsPluginsSecurityTest.kt:408-436`) dynamically exercises source or destination delete failure and confirms the remaining copy/partial state. |

### Dynamically confirmed vs static-only

- Dynamically confirmed: `N-CAST-01`, `N-CAST-02`, `N-DS-03`, `N-LIB-02`, `N-NET-01`, `N-NET-02`, `N-UI-01`.
- Static-only due to Android runtime, keystore, media pipeline, or workflow failure-injection requirements: `N-PL-01`, `N-PL-02`, `N-RS-01`, `N-RS-02`, `N-RS-03`, `N-NET-03`, `N-NET-04`, `N-NET-05`, `N-DS-01`, `N-DS-02`, `N-LIB-01`, `N-XC-01`, `N-REL-01`.
- No emulator or device was available locally. Android/UI/keystore/cast-framework behavior and release-workflow failure injection remain verified from exact source lines, existing tests, and CI runs rather than local device execution. `N-LIB-01` was not exercised with a huge sample count because that probe could OOM the test JVM; its allocation path is directly proven from the current lines.

---

## 13. Verification protocol and baseline reference

The audit review was static-only; after user authorization, local warm-cache Gradle tests and transient probes were run as documented in section 12. The audit itself made no tracked source changes; the authorized fix phase is recorded in section 14. `docs/verification-baseline.md` remains the baseline for the fix/CI workflow.

For each fix batch:

1. Branch from current `standalone/main` and keep it up to date.
2. Add a JVM-safe regression test using latches/failure injection for state races and partial-failure paths. Prefer runtime assertions over source-string checks.
3. Push and run the required GitHub Actions `build` context: `:app:testPrereleaseDebugUnitTest`, `:app:lintPrereleaseDebug`, `:app:assemblePrereleaseDebug`, `:library:checkKotlinAbi`.
4. Squash-merge only after the required checks are green on the up-to-date branch.
5. For release workflow changes, exercise both new-release and existing-release branches with an intentional upload/verify failure and confirm existing assets remain intact.
6. After merge, dispatch `.github/workflows/release.yml` from `main` and verify asset names, hashes, `SHA256SUMS.txt`, release body commit, signature/provenance and the existing-release rerun path.

### Baseline reference

- Current baseline: `15da85ac1a469bf0fd4c0f21f45c40a887fd994d` (`standalone/main`, PR #116)
- Post-audit fix baseline: `7b7144f6e2b22e884428d656d5eb5c35264f9706` (`standalone/main`, PR #117, merged 2026-12-23)
- Previous baseline: `0f055b9a2d921f7a703f9b4f7c145bb953ff9243` (PR #107)
- Included fix range: PRs #108-#116 (`76e38cea7`, `c146d8f62`, `e7a267868`, `495c2cae1`, `594595472`, `096dc2b86`, `216582ecc`, `a1ed3e403`, `15da85ac1`)
- Prior report: `docs/full-audit-2026-12-21.md` - 152 findings (25 P1, 82 P2, 45 P3/ENH)
- Required CI context: `build`
- Release workflow: `.github/workflows/release.yml`
- Verification constraints: `docs/verification-baseline.md`; static review plus user-authorized local warm-cache unit tests (section 12); live GitHub Actions device, CI and release verification completed post-merge (section 14)

---

## 14. Fix implementation and validation

All 20 findings were implemented in the working tree on top of baseline `15da85ac1a469bf0fd4c0f21f45c40a887fd994d`. The fixes were committed as `91bb4f06aa6b88a4248ecd5f2cbebe0f363f8d80` on `audit/fix-2026-12-23`, passed PR #117 checks, and were squash-merged to `standalone/main` as `7b7144f6e2b22e884428d656d5eb5c35264f9706` on 2026-12-23. The local working tree is clean at that commit. The review rows in sections 2-10 retain the as-audited evidence and pre-fix line references; this section records the fixes and post-fix validation.

### Fix batches

| Batch | Findings | Source changes | Regression tests |
|---|---|---|---|
| A: release, secrets, storage, plugins | `N-REL-01`, `N-DS-01`, `N-DS-02`, `N-DS-03` | `release.yml` sources new `.github/scripts/release-assets.sh`, which uploads existing-release replacements under temporary names, verifies digests with download fallback, swaps only after verification, and removes staged copies on failure. `DataStore.kt`, `CloudStreamApp.kt`, `DataStoreHelper.kt` make secure writes/removals return success and update `PreferenceDelegate` cache only after persistence. `SecureStore.kt` removes the legacy `.orEmpty()` wrappers; `SettingsUpdatesScreen.kt`, `CloudSyncSettings.kt`, `CloudSyncManager.kt`, `strings.xml` use nullable encrypt/decrypt results, add `WebDavPasswordPolicy` to keep stored ciphertext when decryption fails, refuse saves on encryption failure, and fail `webDavConfig` on unreadable secrets. `LocalPluginSync.kt` backs up both copies, deletes source first, restores source when destination deletion fails, and confirms both are gone. | `Audit20261223BatchATest` (8 tests); updated `Batch5DownloadsPluginsSecurityTest` (29 tests). |
| B: credentials, parsers | `N-CAST-01`, `N-NET-01`, `N-NET-02` | `M3u8Helper.kt` applies origin-aware header filtering (scheme/host/port, stripping credential headers cross-origin) to segment, init and key requests, and strictly rejects malformed or overflowing byte-range offsets/lengths. `CastProxyPolicy.kt` and `CastProxyServer.kt` route `/sub/` fetches through origin-aware header filtering with manual redirect following that strips credentials on cross-origin hops; the unused `subtitleRedirectOrigins` policy field was removed. | `M3u8HelperTest` (46 tests), `CastProtocolSimulationTest` (41 tests), `CastBatch5PolicyTest` (8 tests), with updated `M3u8HelperTest`. |
| C: download state races | `N-NET-03`, `N-NET-04` | `DownloadManager.kt` routes metadata transitions through a lock-guarded transition helper so Stop/Pause cannot be overwritten by Pending/Downloading/Failed/Done, Done is reachable only from Pending/Downloading, and the stop listener runs once. New `DownloadPauseRegistry.kt` and `DownloadQueueService.kt` replace the synchronized sets with one-lock snapshots, compound checks, cause clearing and resume dispatch. | `Audit20261223BatchCTest` (10 tests); updated source assertions in `WholeProjectAuditRegressionTest` and `Wave1BDownloadsServicesBackupTest`. |
| D: bounded parsers and staging | `N-LIB-01`, `N-LIB-02`, `N-NET-05` | `Fmp4Cbcs.kt` caps samples at 1,000,000, validates `trun` sample counts and optional first-sample-flags bounds against remaining bytes before allocation, and caps total `senc` subsamples at 1,000,000. `JsInterpreter.kt` enforces a 1,000,000-element array cap and 4,000,000 cumulative elements per evaluation, charging allocation/growth against the instruction budget and throwing script-visible `RangeError` past bounds. `RepositoryManager.kt` stages plugin downloads in app-private `cacheDir/plugin_staging`, streams with a 64 MiB hard cap, and deletes temporary files on every failure. | `Audit20261223BatchDTest` (4 tests), `Fmp4CbcsBoundsTest` (3 tests), `JsInterpreterAllocationBoundsTest` (5 tests). |
| E: player, cast, UI, updater | `N-PL-01`, `N-PL-02`, `N-CAST-02`, `N-RS-01`, `N-RS-02`, `N-RS-03`, `N-XC-01`, `N-UI-01` | `ResultTrailerPlayer.kt` calls `super.playerDimensionsLoaded` first so the phone result flow marks the trailer ready and shows it. `CS3IPlayer.kt` removes the static `simpleCache` and resolves `PlayerDataSourceFactory.getCache(context, simpleCacheSize)` per creation so size changes release/recreate caches. `FcastManager.stop` clears `_currentDevices` under its lock. `AccountHelper.kt` and `AccountViewModel.kt` use `AccountDeletionPolicy` for the delete button, click guard and `handleAccountDelete`. `ResultFragmentTv.kt` null-resume branch hides resume/progress, clears listeners and restores coming-soon/play visibility and focus. `AndroidManifest.xml` declares `ACTION_WEB_SEARCH` under `<queries>`; `ActorFilmographySheet.kt` launches the web-search intent directly and catches `ActivityNotFoundException`. `InAppUpdater.kt` adds `created_at`/`published_at` to `GithubRelease` and `selectPreRelease` deterministically selects the newest matching prerelease by timestamp (API order tie-break). `TestViewModel2.kt` and `TestScreen.kt` add `TestLogLevelFilterPolicy` so the Failed/Error filter includes Fatal results and the Failed chip count sums Error and Fatal. | `Audit20261223BatchETest` (11 tests). |

### Post-fix validation

- `.\gradlew.bat :app:testPrereleaseDebugUnitTest --offline --console=plain --rerun-tasks` - PASS: 110 suites, 907 tests, 0 failures, 0 errors, 0 skipped (+4 suites/+35 tests over the pre-fix baseline).
- `.\gradlew.bat :library:jvmTest --offline --console=plain --rerun-tasks` - PASS: 23 suites, 648 tests, 0 failures, 0 errors, 0 skipped (+2 suites/+12 tests over the pre-fix baseline).
- `.\gradlew.bat :app:lintPrereleaseDebug :app:assemblePrereleaseDebug :library:checkKotlinAbi --offline --console=plain` - BUILD SUCCESSFUL. Lint report: 0 errors, 1 warning, 22 hints. APK assembled at `app/build/outputs/apk/prerelease/debug/app-prerelease-debug.apk`; `checkKotlinAbi` passed.
- `.github/scripts/release-assets.sh` was syntax-checked (`wsl bash -n`, exit 0) and exercised with a temporary fake-`gh` harness covering success with digest, success via download fallback, upload-failure cleanup, digest-mismatch cleanup, download-checksum-failure cleanup and missing-asset cleanup; all live assets were preserved on failures and staged assets cleaned. The temporary harness was deleted after evidence capture.

### Live CI, device and release verification (post-merge)

- PR #117 (`91bb4f06aa6b88a4248ecd5f2cbebe0f363f8d80`, `audit/fix-2026-12-23`): CloudStream Pro CI `build` run `51326673269` success; Android Instrumentation run `51326673154` (`Instrumented tests (API 34)`) success; Android Nightly run `51326673260` (`Nightly device tests (API 34)`) success; CodeQL Security Scan run `51326673178` success; Dependency Review run `51326673246` and PR Labeler run `51326673257` success.
- Merged `main` at `7b7144f6e2b22e884428d656d5eb5c35264f9706`: CloudStream Pro CI run `51329305612` `build` success; Android Instrumentation run `51329305680` `Instrumented tests (API 34)` success; CodeQL Security Scan run `51329305617` success.
- Release APK run `51329339544` dispatched from `main` with `tag=pre-release` and `dry_run=false`: `verify`, `build` and `publish` jobs all success. The existing `pre-release` release was replaced through the staging/verification path. Live assets after publish: `app-prerelease-release.apk` (83,114,432 bytes, digest `sha256:a4d2a6ec1a7d72dc88de0cf5f16a1a67c8349cbc8de3022e658caf1e009e6c93`) and `SHA256SUMS.txt`; the downloaded checksum file lists that exact APK digest. The release body header references commit `7b7144f`; `refs/tags/pre-release` moved to `7b7144f6e2b22e884428d656d5eb5c35264f9706`; one build-provenance attestation is recorded for the APK digest, and the publish workflow's signed-identity check passed.
- Live GitHub API failure injection against a temporary private repository: injected `gh release upload` failure returned failure, cleaned staged assets and left the existing `app-prerelease-release.apk`, `SHA256SUMS.txt` and `obsolete.txt` assets byte-identical; injected digest mismatch during verification returned failure, removed the `.staged-local-*` assets and left all existing assets byte-identical; real replacement uploaded staged assets, verified them, removed the obsolete asset and renamed staged assets into place. The temporary repository and harness script were deleted afterward.
- A release workflow dry-run dispatched from `audit/fix-2026-12-23` (run `51326793621`) passed the `verify` job and was blocked at `build` by the `release` environment branch protection; the production publish above ran from `main` as intended.

### Working tree state

- Merged fix commit is `7b7144f6e2b22e884428d656d5eb5c35264f9706` (`standalone/main`, PR #117), based on `15da85ac1a469bf0fd4c0f21f45c40a887fd994d`; 45 files changed (+3555/-351). New fix files are `.github/scripts/release-assets.sh`, `DownloadPauseRegistry.kt`, `Audit20261223BatchATest.kt`, `Audit20261223BatchCTest.kt`, `Audit20261223BatchDTest.kt`, `Audit20261223BatchETest.kt`, `Fmp4CbcsBoundsTest.kt` and `JsInterpreterAllocationBoundsTest.kt`.
- At the fix merge, local `main` matched `standalone/main` at `7b7144f6e`, the working tree was clean, and the `audit/fix-2026-12-23` remote branch was deleted on merge.
- No transient probe files remain, `local.properties` is unmodified, and the session diff contains no signing, keystore or API-key secrets.
- All verification lanes described in section 13 are now exercised: local JVM suites/lint/ABI checks, live API 34 instrumentation and nightly device tests, live existing-release replacement, and live upload/verification failure injection. The finding set in sections 2-10 is fully fixed and deployed on `standalone/main`.

---

## 15. Residual hardening follow-up

Post-merge review of the deployed fixes on baseline `c80b1601b706e6d156c9bec3db376dc318192bd2` (PR #118) found residual hardening gaps in release-asset replacement rollback coverage, pause/resume dispatch races, and JS string-allocation bounds. They were implemented on branch `fix/audit-residual-hardening-2026-12-23`:

- `.github/scripts/release-assets.sh`: replaced deletion-first existing-release updates with staged upload under unique names, digest/checksum verification, backup-and-swap with reverse rollback on rename failures, bounded delete retries, and cleanup of every staged asset on failure. `Audit20261223ReleaseAssetScriptTest` executes the script against a fake `gh` harness (`app/src/test/resources/release-assets-harness.sh`) covering success, listing/upload/verify failures, digest matching with download fallback, backup/swap rollback failures, obsolete-delete failure, and temp-asset cleanup (13 scenarios).
- `DownloadPauseRegistry.kt` and `DownloadQueueService.kt`: kept the registry monitor memory-only, added per-download intervention/user-pause epochs and per-thread pause/resume dispatch markers, made automatic resume claims stale on concurrent user pause/stop, prevented automatic Resume listeners from clearing a concurrent user pause, and repaired status events so a stale `IsDownloading` dispatch cannot outlive a user pause.
- `DownloadManager.kt`: replaced paused polling loops with a `MutableStateFlow` state event (`awaitStateChange`) emitted under the state lock.
- `JsInterpreter.kt`: added `JS_MAX_STRING_LENGTH` (4,000,000), cumulative `JS_MAX_STRING_CHARS_PER_EVAL` (16,000,000), bounded `split` result counts, `repeat` length/overflow checks, and `padStart`/`padEnd` target bounds with allocation charging.
- `Audit20261223BatchCTest.kt`, `JsInterpreterAllocationBoundsTest.kt`, `Audit20261223BatchATest.kt` and `WholeProjectAuditRegressionTest.kt`: added regression coverage for epoch invalidation, user-pause preservation, dispatch marker cleanup, non-polling wake, string/repeat/pad/split bounds, and staged release replacement.

Local warm-cache validation on the branch:

- `.\gradlew.bat --offline :app:testPrereleaseDebugUnitTest :library:jvmTest :app:lintPrereleaseDebug :app:assemblePrereleaseDebug :library:checkKotlinAbi --console=plain` - BUILD SUCCESSFUL.
- App unit tests: 111 suites, 911 tests, 0 failures, 0 errors, 0 skipped. Library JVM tests: 23 suites, 652 tests, 0 failures, 0 errors, 0 skipped.
- Lint: 0 errors, 1 warning, 22 hints. `checkKotlinAbi` passed; APK assembled at `app/build/outputs/apk/prerelease/debug/app-prerelease-debug.apk`.
- `.github/scripts/release-assets.sh` passed `bash -n` and the executable fake-`gh` harness.

## 16. Follow-up completion record

- Residual hardening (section 15) was squash-merged from PR #119 (`93f1834c7752c03c1bb9a96ab3baa2a73700021c`) to `main` as `923efad520fd204b55e57b2c3ba60b26bcc9769c` on 2026-12-23T15:12:42Z. Main CI runs at that commit passed: CloudStream Pro CI `51365601127`, Android Instrumentation `51365600830`, CodeQL Security Scan `51365600862`.
- Dependabot PR #106 (`org.json:json` 20260814 -> 20261213) was repaired with regenerated `app/gradle.lockfile`, `app/gradle-linux.lockfile` and `gradle/verification-metadata.xml` entries on head `3ee7a1e4b7c07d32736c634bc72fad4cc86d4ddb`; all PR checks passed (including `build`, Analyze, CodeQL, API 34 instrumented tests, nightly device tests and dependency review) and it was squash-merged as `885f5a5fcd73cee8b22c3cc1ceb2aad724281b5e` on 2026-12-23T15:46:23Z. Local offline `:app:testPrereleaseDebugUnitTest` passed on the branch. Main runs at that commit: Android Instrumentation `51372899956` and CodeQL `51372899797` passed; the CloudStream Pro CI run was superseded by the next merge.
- Dependabot PR #105 (group bump: `core-ktx` 1.20.0, `fragmentKtx` 1.9.2, `ktor` 3.6.3, `haze`/`haze-blur` 2.3.0) was rebased onto `main`, lockfiles and `gradle/verification-metadata.xml` were regenerated, and Linux lockfiles were derived from the regenerated Windows lockfiles by swapping the three platform-specific coordinates (`desktop-jvm-windows-x64` and `skiko-awt-runtime-windows-x64` to `-linux-x64`), matching the pre-existing platform-only delta. Head `5825af47f793e67d4e15a3cfd17bdfea8e8ac052` passed all PR checks (`build`, Analyze, CodeQL, API 34 instrumented tests, nightly device tests, dependency review, label), confirming strict Linux lock validation, and was squash-merged as `e10a6483c2ed60dca0a24f4f80184e2021267fa3` on 2026-12-23T15:55:03Z. Local offline `:app:testPrereleaseDebugUnitTest :library:jvmTest :library:checkKotlinAbi` passed before commit, and `:app:testPrereleaseDebugUnitTest :library:jvmTest :app:lintPrereleaseDebug :library:checkKotlinAbi` passed on the rebased branch.
- Main CI at `e10a6483c2ed60dca0a24f4f80184e2021267fa3` passed: CloudStream Pro CI `51374739828` (`build`), Android Instrumentation `51374739761`, CodeQL Security Scan `51374739989`.
- Release APK run `51374766746` was dispatched from `main` with `tag=pre-release` and `dry_run=false`; `verify`, `build` and `publish` jobs all succeeded. Live `pre-release` assets after publish: `app-prerelease-release.apk` (83,154,140 bytes, SHA-256 `d932408bfba37307f66fd65ae661022695c3a8744641412dac01d2f74c48efa2`) and `SHA256SUMS.txt` with that matching digest. `refs/tags/pre-release` points to `e10a6483c2ed60dca0a24f4f80184e2021267fa3`; the release body header references `e10a6483c`. The APK verifies with `apksigner` (signer DN `CN=CloudStream Local Release, OU=Dev, O=CloudStream, L=Local, ST=NA, C=IN`, certificate SHA-256 `ed88fbb000fd5faa56c9e0ad1e566ef88152c8f79d99c26a531e4d90b92cb0b4`), and `gh attestation verify` confirms a build-provenance attestation for workflow `release.yml` at `refs/heads/main` with workflow SHA `e10a6483c2ed60dca0a24f4f80184e2021267fa3`. The downloaded verification directory was removed after checks.
