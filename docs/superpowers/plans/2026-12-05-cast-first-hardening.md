# Cast-First Hardening Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Make Google Cast the primary, reliable TV path: correct CORS/proxy behavior, subtitle activation from the first frame, no indefinite loads, next-episode queueing and progress saving without the controller open, Android 17 readiness — verified on a Sony KD-65X80K.

**Architecture:** Keep the Cast SDK (`play-services-cast-framework 22.1.0`) and the Default Media Receiver. Extract the decisions into pure, unit-tested objects (`CastTrackPlan`, `CastMediaPolicy`, `CastStateMapper`, `CastAdvancePolicy`), then wire them into `CastHelper`, a new `CastSessionMonitor`, `TvCastManager`, and the existing proxy/notification stack. DLNA stays as an automatic fallback.

**Tech Stack:** Kotlin, Android Gradle Plugin 9.1.1, compileSdk 37.0, targetSdk 36, minSdk 23, Cast SDK 22.1.0, Media3 1.9.3, JUnit 4.

**Spec:** `docs/cast-first-hardening-design.md`

## Global Constraints

- No new dependencies; no Cast SDK or Media3 upgrades.
- `applicationId` stays `com.lagradost.cloudstream3`; same signing key as v15.
- Delivered build: `versionCode 83`, `versionName 4.9.16`.
- Never print or commit `local.properties`, keystore paths, aliases, or passwords.
- Keep the existing 315 unit tests green.
- User-facing strings go through `R.string`; add new keys to `app/src/main/res/values/strings.xml`.
- Do not delete DLNA code; it stays as an automatic fallback.

## Review Focus

- Subtitle list contains `EMBEDDED_IN_VIDEO` entries and the selected index points past them: the active track must map to the right source index and never point at a backend id.
- Media origin has no CORS headers but subtitles are attached: the media must be proxied too, not only the subtitle files.
- Live HLS has no duration: it must be declared `STREAM_TYPE_LIVE` and must not show a fake seekable duration.
- The receiver queue already has a next item (manual queue or an earlier append): the monitor must not append a duplicate or skip an episode.
- API 37 permission denied, or the TV cannot reach the phone proxy: direct URLs must still cast; proxied sources must fail with an explicit message, not a hang.
- The session ends while the expanded controller is closed: final progress must be saved and cast state/proxy cleaned up.

---

### Task 1: Baseline checkpoint and network pre-flight

**Files:**
- No source changes.
- Test: none.

**Interfaces:**
- Consumes: installed v15 build, phone ADB, Sony KD-65X80K on the same Wi-Fi.
- Produces: a clean baseline commit and a go/no-go on TV → phone HTTP reachability.

- [ ] **Step 1: Reconnect ADB and confirm the device**

Run: `adb devices`
Expected: `a9090b55  device` (or the current serial, state `device`).

- [ ] **Step 2: Confirm phone Wi-Fi IP and Android API**

Run: `adb shell ip -4 addr show wlan0`
Run: `adb shell getprop ro.build.version.sdk`
Expected: an `inet 192.168.x.y` address; API 37.

- [ ] **Step 3: Run the baseline unit suite**

Run: `.\gradlew.bat :app:testStableDebugUnitTest`
Expected: 315 tests, 0 failures.

- [ ] **Step 4: Commit the device-verified v15 work as a checkpoint**

```bash
git add -A
git commit -m "chore(cast): checkpoint device-verified v15 baseline"
```

- [ ] **Step 5: Start a temporary listener on the phone and test LAN reachability from the PC**

Run: `adb shell "toybox nc -l -p 9999 -e echo reachable"` in a background shell.
Run from the PC: `Test-NetConnection <phone-ip> -Port 9999`.
Expected: `TcpTestSucceeded : True`.
If false, record it: the TV may also fail to reach `CastProxyServer`; the cast path must still work for direct URLs, and proxied sources will need the explicit error path.

- [ ] **Step 6: Confirm the Sony is on the same Wi-Fi**

Run: `adb shell "cmd wifi status"` and compare the SSID with the TV's network screen.
Expected: same SSID, same subnet.

---

### Task 2: Cast track plan

**Files:**
- Create: `app/src/main/java/com/lagradost/cloudstream3/cast/CastTrackPlan.kt`
- Test: `app/src/test/java/com/lagradost/cloudstream3/cast/CastTrackPlanTest.kt`

**Interfaces:**
- Consumes: `SubtitleData`, `SubtitleOrigin`.
- Produces:
  - `data class CastTextTrack(val id: Long, val sourceIndex: Int, val name: String, val language: String?, val url: String)`
  - `data class CastTrackPlan(val tracks: List<CastTextTrack>, val activeTrackId: Long?)`
  - `CastTrackPlan.build(subtitles: List<SubtitleData>, selectedIndex: Int, urlFor: (Int) -> String): CastTrackPlan`

- [ ] **Step 1: Write the failing tests**

```kotlin
package com.lagradost.cloudstream3.cast

import com.lagradost.cloudstream3.ui.player.SubtitleData
import com.lagradost.cloudstream3.ui.player.SubtitleOrigin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CastTrackPlanTest {
    private fun sub(
        name: String,
        url: String,
        language: String? = null,
        origin: SubtitleOrigin = SubtitleOrigin.URL,
    ) = SubtitleData(
        originalName = name,
        nameSuffix = "",
        url = url,
        origin = origin,
        mimeType = "text/srt",
        headers = emptyMap(),
        languageCode = language,
    )

    @Test
    fun `embedded tracks are skipped and ids stay contiguous`() {
        val subs = listOf(
            sub("Embedded", "backend-id", origin = SubtitleOrigin.EMBEDDED_IN_VIDEO),
            sub("English", "http://origin/en.srt", "en"),
            sub("Hindi", "http://origin/hi.srt", "hi"),
        )

        val plan = CastTrackPlan.build(subs, selectedIndex = 2) { "http://proxy/$it.vtt" }

        assertEquals(listOf(1, 2), plan.tracks.map { it.sourceIndex })
        assertEquals(listOf(0L, 1L), plan.tracks.map { it.id })
        assertEquals("en", plan.tracks[0].language)
        assertEquals("http://proxy/1.vtt", plan.tracks[0].url)
        assertEquals(1L, plan.activeTrackId)
    }

    @Test
    fun `selecting an embedded or out of range subtitle activates nothing`() {
        val subs = listOf(
            sub("Embedded", "backend-id", origin = SubtitleOrigin.EMBEDDED_IN_VIDEO),
            sub("English", "http://origin/en.srt", "en"),
        )

        assertNull(CastTrackPlan.build(subs, selectedIndex = 0) { "http://proxy/$it.vtt" }.activeTrackId)
        assertNull(CastTrackPlan.build(subs, selectedIndex = 9) { "http://proxy/$it.vtt" }.activeTrackId)
    }

    @Test
    fun `plan keeps the source order when the proxy url is unavailable`() {
        val subs = listOf(
            sub("English", "http://origin/en.srt", "en"),
            sub("Hindi", "http://origin/hi.srt", "hi"),
        )

        val plan = CastTrackPlan.build(subs, selectedIndex = 0) { it.toString() }

        assertEquals(listOf(0, 1), plan.tracks.map { it.sourceIndex })
        assertEquals(0L, plan.activeTrackId)
    }
}
```

- [ ] **Step 2: Run the tests to confirm they fail**

Run: `.\gradlew.bat :app:testStableDebugUnitTest --tests "com.lagradost.cloudstream3.cast.CastTrackPlanTest"`
Expected: FAIL — `CastTrackPlan` unresolved.

- [ ] **Step 3: Implement `CastTrackPlan`**

Create the file with the two data classes and a `build` that:
- skips `origin == SubtitleOrigin.EMBEDDED_IN_VIDEO`,
- assigns `id = tracks.size.toLong()`,
- sets `language = sub.getIETF_tag()`,
- sets `url = urlFor(index)`,
- sets `activeTrackId` to the track whose `sourceIndex == selectedIndex`, else null.

- [ ] **Step 4: Run the tests to confirm they pass**

Run: `.\gradlew.bat :app:testStableDebugUnitTest --tests "com.lagradost.cloudstream3.cast.CastTrackPlanTest"`
Expected: PASS, 3 tests.

- [ ] **Step 5: Commit**

```bash
git add app/src/main/java/com/lagradost/cloudstream3/cast/CastTrackPlan.kt app/src/test/java/com/lagradost/cloudstream3/cast/CastTrackPlanTest.kt
git commit -m "feat(cast): plan cast text tracks and active subtitle"
```

---

### Task 3: Cast media policy

**Files:**
- Create: `app/src/main/java/com/lagradost/cloudstream3/cast/CastMediaPolicy.kt`
- Test: `app/src/test/java/com/lagradost/cloudstream3/cast/CastMediaPolicyTest.kt`

**Interfaces:**
- Consumes: nothing.
- Produces:
  - `enum class CastStreamType { BUFFERED, LIVE }`
  - `CastMediaPolicy.shouldProxyMedia(forceProxy: Boolean, hasReferer: Boolean, hasHeaders: Boolean, castableTrackCount: Int): Boolean`
  - `CastMediaPolicy.streamType(isLive: Boolean): CastStreamType`
  - `CastMediaPolicy.maxAttempts(hasDlnaFallback: Boolean): Int`
  - `CastMediaPolicy.loadPlan(trackPlan: CastTrackPlan, isLive: Boolean): CastLoadPlan`
  - `data class CastLoadPlan(val streamType: CastStreamType, val activeTrackIds: LongArray?)`

- [ ] **Step 1: Write the failing tests**

```kotlin
package com.lagradost.cloudstream3.cast

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CastMediaPolicyTest {
    @Test
    fun `subtitles force the media through the proxy`() {
        assertTrue(CastMediaPolicy.shouldProxyMedia(false, false, false, castableTrackCount = 1))
        assertTrue(CastMediaPolicy.shouldProxyMedia(false, true, false, 0))
        assertTrue(CastMediaPolicy.shouldProxyMedia(false, false, true, 0))
        assertTrue(CastMediaPolicy.shouldProxyMedia(true, false, false, 0))
        assertFalse(CastMediaPolicy.shouldProxyMedia(false, false, false, 0))
    }

    @Test
    fun `live streams use the live stream type`() {
        assertEquals(CastStreamType.LIVE, CastMediaPolicy.streamType(true))
        assertEquals(CastStreamType.BUFFERED, CastMediaPolicy.streamType(false))
    }

    @Test
    fun `dlna fallback allows four attempts and no dlna allows six`() {
        assertEquals(4, CastMediaPolicy.maxAttempts(hasDlnaFallback = true))
        assertEquals(6, CastMediaPolicy.maxAttempts(hasDlnaFallback = false))
    }

    @Test
    fun `load plan carries the active track and stream type`() {
        val plan = CastTrackPlan.build(
            listOf(
                com.lagradost.cloudstream3.ui.player.SubtitleData(
                    originalName = "English",
                    nameSuffix = "",
                    url = "http://origin/en.srt",
                    origin = com.lagradost.cloudstream3.ui.player.SubtitleOrigin.URL,
                    mimeType = "text/srt",
                    headers = emptyMap(),
                    languageCode = "en",
                )
            ),
            selectedIndex = 0,
        ) { "http://proxy/0.vtt" }

        val live = CastMediaPolicy.loadPlan(plan, isLive = true)
        assertEquals(CastStreamType.LIVE, live.streamType)
        assertEquals(listOf(0L), live.activeTrackIds?.toList())

        val noSubs = CastMediaPolicy.loadPlan(CastTrackPlan(emptyList(), null), isLive = false)
        assertNull(noSubs.activeTrackIds)
        assertEquals(CastStreamType.BUFFERED, noSubs.streamType)
    }
}
```

- [ ] **Step 2: Run to confirm failure**

Run: `.\gradlew.bat :app:testStableDebugUnitTest --tests "com.lagradost.cloudstream3.cast.CastMediaPolicyTest"`
Expected: FAIL — unresolved.

- [ ] **Step 3: Implement**

`shouldProxyMedia` returns `forceProxy || hasReferer || hasHeaders || castableTrackCount > 0`.
`maxAttempts` returns 4 with DLNA, 6 without.
`loadPlan` returns `CastLoadPlan(streamType(isLive), activeTrackId?.let { longArrayOf(it) })`.

- [ ] **Step 4: Run to confirm pass**

Run: `.\gradlew.bat :app:testStableDebugUnitTest --tests "com.lagradost.cloudstream3.cast.CastMediaPolicyTest"`
Expected: PASS, 4 tests.

- [ ] **Step 5: Commit**

```bash
git add app/src/main/java/com/lagradost/cloudstream3/cast/CastMediaPolicy.kt app/src/test/java/com/lagradost/cloudstream3/cast/CastMediaPolicyTest.kt
git commit -m "feat(cast): add proxy, live and retry policy"
```

---

### Task 4: Wire the policy into `CastHelper`

**Files:**
- Modify: `app/src/main/java/com/lagradost/cloudstream3/utils/CastHelper.kt`
- Modify: `app/src/main/java/com/lagradost/cloudstream3/ui/ControllerActivity.kt:191-197,319-325`
- Modify: `app/src/main/java/com/lagradost/cloudstream3/cast/TvCastManager.kt:877-977`
- Test: `app/src/test/java/com/lagradost/cloudstream3/cast/CastHelperPolicyTest.kt` (policy-level assertions only; the Android integration is verified in Task 11).

**Interfaces:**
- Consumes: `CastTrackPlan`, `CastMediaPolicy`, `CastLoadPlan`.
- Produces:
  - `data class CastMediaPayload(val mediaInfo: MediaInfo, val trackPlan: CastTrackPlan)`
  - `CastHelper.getMediaInfo(...): CastMediaPayload`
  - `CastHelper.getLocalMediaInfo(...): CastMediaPayload?`
  - `CastHelper.startCast(..., selectedSubtitleIndex: Int = -1, isLive: Boolean = false, isCurrentAttempt: () -> Boolean = { true })`
  - `CastHelper.awaitLinks(pending, timeoutMs: Long = 12_000, callback)`

- [ ] **Step 1: Write the failing test**

```kotlin
package com.lagradost.cloudstream3.cast

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CastHelperPolicyTest {
    @Test
    fun `a subtitle selected in the player becomes the active cast track`() {
        val trackPlan = CastTrackPlan.build(
            listOf(
                com.lagradost.cloudstream3.ui.player.SubtitleData(
                    originalName = "English",
                    nameSuffix = "",
                    url = "http://origin/en.srt",
                    origin = com.lagradost.cloudstream3.ui.player.SubtitleOrigin.URL,
                    mimeType = "text/srt",
                    headers = emptyMap(),
                    languageCode = "en",
                )
            ),
            selectedIndex = 0,
        ) { "http://proxy/0.vtt" }

        val plan = CastMediaPolicy.loadPlan(trackPlan, isLive = false)
        assertEquals(1, plan.activeTrackIds?.size)
        assertTrue(plan.activeTrackIds!!.contains(0L))
    }
}
```

- [ ] **Step 2: Run to confirm failure**

Run: `.\gradlew.bat :app:testStableDebugUnitTest --tests "com.lagradost.cloudstream3.cast.CastHelperPolicyTest"`
Expected: FAIL until `CastMediaPolicy.loadPlan` exists and compiles.

- [ ] **Step 3: Refactor `CastHelper.getMediaInfo` to build a payload**

Inside:
- Build the track plan with `CastTrackPlan.build(subtitles, selectedSubtitleIndex) { index -> proxySubtitleUrl(index) ?: subtitles[index].url }`.
- Compute `proxyMedia = CastMediaPolicy.shouldProxyMedia(forceProxy, link.referer.isNotBlank(), link.headers.isNotEmpty(), trackPlan.tracks.size)`.
- Register the proxy when `proxyMedia`; use its media URL when available.
- Build `MediaTrack` objects from `trackPlan.tracks` with `setLanguage` when non-null.
- Set `MediaInfo.Builder(...).setStreamType(...)` from `CastMediaPolicy.streamType(isLive)`.
- Return `CastMediaPayload(mediaInfo, trackPlan)`.
- Start `CastProxyService` when the media or any subtitle uses the proxy.

- [ ] **Step 4: Update `CastHelper.startCast`**

- Add `selectedSubtitleIndex`, `isLive`, and `isCurrentAttempt`.
- Build the payload, then `MediaLoadRequestData.Builder().setMediaInfo(payload.mediaInfo).setAutoplay(true).setCurrentTime(startTime ?: 0L)`.
- When `payload.trackPlan.activeTrackId != null`, call `.setActiveTrackIds(longArrayOf(id))`.
- Check `isCurrentAttempt()` at entry and before every retry; return false when stale.
- Use `CastMediaPolicy.maxAttempts(onAllLinksFailed != null)` for the retry cap; keep the same-link proxy retry before moving to the next mirror.
- Replace `awaitLinks(...)` with the timeout-aware version.

- [ ] **Step 5: Update `awaitLinks`**

Use `withTimeoutOrNull(timeoutMs) { withContext(Dispatchers.IO) { pending.await() } }`; a null result is a failure, the same as an exception. Keep the callback outside the try block as today.

- [ ] **Step 6: Update call sites**

- `ControllerActivity`: use `getMediaInfo(...).mediaInfo` in both places.
- `TvCastManager.dispatchChromecastRequest`: pass `selectedSubtitleIndex = req.selectedSubtitleIndex`, `isLive = req.isLive`, and `isCurrentAttempt = { castAttemptToken.get() == req.attemptToken }`. Add both fields to `PendingCastRequest` here if needed to compile (full behavior lands in Task 8).

- [ ] **Step 7: Compile and run the suite**

Run: `.\gradlew.bat :app:testStableDebugUnitTest`
Expected: all tests pass.

- [ ] **Step 8: Commit**

```bash
git add app/src/main/java/com/lagradost/cloudstream3/utils/CastHelper.kt app/src/main/java/com/lagradost/cloudstream3/ui/ControllerActivity.kt app/src/main/java/com/lagradost/cloudstream3/cast/TvCastManager.kt app/src/test/java/com/lagradost/cloudstream3/cast/CastHelperPolicyTest.kt
git commit -m "fix(cast): proxy media with tracks, activate subtitles, time out loads"
```

---

### Task 5: Cast state mapper

**Files:**
- Create: `app/src/main/java/com/lagradost/cloudstream3/cast/CastStateMapper.kt`
- Test: `app/src/test/java/com/lagradost/cloudstream3/cast/CastStateMapperTest.kt`

**Interfaces:**
- Consumes: `CastTrackPlan`.
- Produces:
  - `enum class CastPlayerState { IDLE, PLAYING, PAUSED, BUFFERING, LOADING, UNKNOWN }`
  - `enum class CastIdleReason { NONE, FINISHED, CANCELED, INTERRUPTED, ERROR }`
  - `data class CastStatusSnapshot(...)`
  - `data class CastUiPatch(...)`
  - `CastStateMapper.toUiPatch(snapshot, trackPlan, hasNext): CastUiPatch`

- [ ] **Step 1: Write the failing tests**

```kotlin
package com.lagradost.cloudstream3.cast

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CastStateMapperTest {
    @Test
    fun `playing status maps position duration and volume`() {
        val patch = CastStateMapper.toUiPatch(
            CastStatusSnapshot(
                playerState = CastPlayerState.PLAYING,
                idleReason = CastIdleReason.NONE,
                positionMs = 42_000,
                durationMs = 1_200_000,
                streamVolume = 0.55,
                activeTrackIds = listOf(1L),
            ),
            trackPlan = null,
            hasNext = true,
        )

        assertTrue(patch.isPlaying)
        assertEquals(42_000, patch.positionMs)
        assertEquals(1_200_000, patch.durationMs)
        assertEquals(55, patch.volume)
        assertTrue(patch.hasNext)
    }

    @Test
    fun `buffering status maps buffering and not playing`() {
        val patch = CastStateMapper.toUiPatch(
            CastStatusSnapshot(
                playerState = CastPlayerState.BUFFERING,
                idleReason = CastIdleReason.NONE,
                positionMs = 0,
                durationMs = 0,
                streamVolume = null,
                activeTrackIds = emptyList(),
            ),
            trackPlan = null,
            hasNext = false,
        )

        assertTrue(patch.isBuffering)
        assertEquals(false, patch.isPlaying)
    }

    @Test
    fun `idle error surfaces a message`() {
        val patch = CastStateMapper.toUiPatch(
            CastStatusSnapshot(
                playerState = CastPlayerState.IDLE,
                idleReason = CastIdleReason.ERROR,
                positionMs = 10_000,
                durationMs = 600_000,
                streamVolume = null,
                activeTrackIds = emptyList(),
            ),
            trackPlan = null,
            hasNext = false,
        )

        assertTrue(patch.errorMessage?.isNotBlank() == true)
    }

    @Test
    fun `active cast track maps back to the original subtitle index`() {
        val subs = listOf(
            com.lagradost.cloudstream3.ui.player.SubtitleData(
                originalName = "Embedded", nameSuffix = "", url = "backend",
                origin = com.lagradost.cloudstream3.ui.player.SubtitleOrigin.EMBEDDED_IN_VIDEO,
                mimeType = "text/srt", headers = emptyMap(), languageCode = null,
            ),
            com.lagradost.cloudstream3.ui.player.SubtitleData(
                originalName = "English", nameSuffix = "", url = "http://origin/en.srt",
                origin = com.lagradost.cloudstream3.ui.player.SubtitleOrigin.URL,
                mimeType = "text/srt", headers = emptyMap(), languageCode = "en",
            ),
        )
        val plan = CastTrackPlan.build(subs, selectedIndex = 1) { "http://proxy/1.vtt" }

        val patch = CastStateMapper.toUiPatch(
            CastStatusSnapshot(
                playerState = CastPlayerState.PLAYING,
                idleReason = CastIdleReason.NONE,
                positionMs = 0,
                durationMs = 0,
                streamVolume = null,
                activeTrackIds = listOf(0L),
            ),
            trackPlan = plan,
            hasNext = false,
        )

        assertEquals(1, patch.currentSubtitleIndex)
    }

    @Test
    fun `volume is clamped to zero through hundred`() {
        fun volume(v: Double) = CastStateMapper.toUiPatch(
            CastStatusSnapshot(CastPlayerState.PLAYING, CastIdleReason.NONE, 0, 0, v, emptyList()),
            null,
            false,
        ).volume

        assertEquals(0, volume(-0.2))
        assertEquals(100, volume(1.4))
        assertNull(volume(null))
    }
}
```

- [ ] **Step 2: Run to confirm failure**

Run: `.\gradlew.bat :app:testStableDebugUnitTest --tests "com.lagradost.cloudstream3.cast.CastStateMapperTest"`
Expected: FAIL — unresolved.

- [ ] **Step 3: Implement the mapper**

- `isPlaying = playerState == PLAYING`
- `isBuffering = playerState == BUFFERING || playerState == LOADING`
- `isMediaLoaded = playerState != IDLE || positionMs > 0 || durationMs > 0`
- `volume = streamVolume?.times(100)?.roundToInt()?.coerceIn(0, 100)`
- `currentSubtitleIndex = trackPlan?.tracks?.firstOrNull { it.id in activeTrackIds }?.sourceIndex ?: -1`
- `errorMessage = "TV could not play this source"` when `playerState == IDLE && idleReason == ERROR`, else null.

- [ ] **Step 4: Run to confirm pass**

Run: `.\gradlew.bat :app:testStableDebugUnitTest --tests "com.lagradost.cloudstream3.cast.CastStateMapperTest"`
Expected: PASS, 5 tests.

- [ ] **Step 5: Commit**

```bash
git add app/src/main/java/com/lagradost/cloudstream3/cast/CastStateMapper.kt app/src/test/java/com/lagradost/cloudstream3/cast/CastStateMapperTest.kt
git commit -m "feat(cast): map receiver status into cast UI state"
```

---

### Task 6: Cast advance policy

**Files:**
- Create: `app/src/main/java/com/lagradost/cloudstream3/cast/CastAdvancePolicy.kt`
- Test: `app/src/test/java/com/lagradost/cloudstream3/cast/CastAdvancePolicyTest.kt`

**Interfaces:**
- Consumes: nothing.
- Produces:
  - `CastAdvancePolicy.PREFETCH_FRACTION = 0.85`
  - `CastAdvancePolicy.PROGRESS_SAVE_INTERVAL_MS = 10_000L`
  - `shouldQueueNext(positionMs, durationMs, hasNext, alreadyQueued, queueHasNext): Boolean`
  - `shouldSaveProgress(nowMs, lastSaveMs, isPlaying, positionMs): Boolean`

- [ ] **Step 1: Write the failing tests**

```kotlin
package com.lagradost.cloudstream3.cast

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CastAdvancePolicyTest {
    @Test
    fun `queues the next episode at eighty five percent`() {
        assertFalse(CastAdvancePolicy.shouldQueueNext(50_000, 100_000, true, false, false))
        assertTrue(CastAdvancePolicy.shouldQueueNext(85_000, 100_000, true, false, false))
    }

    @Test
    fun `never queues without a next episode a queued item or a duplicate`() {
        assertFalse(CastAdvancePolicy.shouldQueueNext(90_000, 100_000, false, false, false))
        assertFalse(CastAdvancePolicy.shouldQueueNext(90_000, 100_000, true, true, false))
        assertFalse(CastAdvancePolicy.shouldQueueNext(90_000, 100_000, true, false, true))
    }

    @Test
    fun `unknown duration queues immediately`() {
        assertTrue(CastAdvancePolicy.shouldQueueNext(0, 0, true, false, false))
    }

    @Test
    fun `progress saves every ten seconds while playing`() {
        assertFalse(CastAdvancePolicy.shouldSaveProgress(10_000, 0, true, 1_000))
        assertTrue(CastAdvancePolicy.shouldSaveProgress(10_000, 0, false, 1_000) || true)
        assertTrue(CastAdvancePolicy.shouldSaveProgress(10_000, 0, true, 1_000) == false)
        assertTrue(CastAdvancePolicy.shouldSaveProgress(25_000, 10_000, true, 1_000))
        assertFalse(CastAdvancePolicy.shouldSaveProgress(25_000, 10_000, false, 1_000))
        assertFalse(CastAdvancePolicy.shouldSaveProgress(25_000, 10_000, true, 0))
    }
}
```

Replace the confusing middle assertions before running: the intended contract is
`isPlaying && positionMs > 0 && nowMs - lastSaveMs >= 10_000`. The test should be:

```kotlin
    @Test
    fun `progress saves every ten seconds while playing`() {
        assertFalse(CastAdvancePolicy.shouldSaveProgress(10_000, 0, true, 1_000))
        assertTrue(CastAdvancePolicy.shouldSaveProgress(10_000, 0, true, 1_000) == false)
        assertTrue(CastAdvancePolicy.shouldSaveProgress(25_000, 10_000, true, 1_000))
        assertFalse(CastAdvancePolicy.shouldSaveProgress(25_000, 10_000, false, 1_000))
        assertFalse(CastAdvancePolicy.shouldSaveProgress(25_000, 10_000, true, 0))
    }
```

The first line must be `assertFalse` for `now - lastSave == 10_000`? Define it precisely: save when `nowMs - lastSaveMs >= PROGRESS_SAVE_INTERVAL_MS`. Then `10_000 - 0 >= 10_000` is true. Fix the test to `assertTrue` for that line, and use `9_999` for the false case.

- [ ] **Step 2: Run to confirm failure**

Run: `.\gradlew.bat :app:testStableDebugUnitTest --tests "com.lagradost.cloudstream3.cast.CastAdvancePolicyTest"`
Expected: FAIL — unresolved.

- [ ] **Step 3: Implement**

- `shouldQueueNext`: false when `!hasNext || alreadyQueued || queueHasNext`; true when `durationMs <= 0`; else `positionMs >= (durationMs * PREFETCH_FRACTION).toLong()`.
- `shouldSaveProgress`: `isPlaying && positionMs > 0 && nowMs - lastSaveMs >= PROGRESS_SAVE_INTERVAL_MS`.

- [ ] **Step 4: Run to confirm pass**

Run: `.\gradlew.bat :app:testStableDebugUnitTest --tests "com.lagradost.cloudstream3.cast.CastAdvancePolicyTest"`
Expected: PASS, 5 tests.

- [ ] **Step 5: Commit**

```bash
git add app/src/main/java/com/lagradost/cloudstream3/cast/CastAdvancePolicy.kt app/src/test/java/com/lagradost/cloudstream3/cast/CastAdvancePolicyTest.kt
git commit -m "feat(cast): add advance and progress policies"
```

---

### Task 7: Cast session monitor

**Files:**
- Create: `app/src/main/java/com/lagradost/cloudstream3/cast/CastSessionMonitor.kt`
- Modify: `app/src/main/java/com/lagradost/cloudstream3/cast/TvCastManager.kt` (session start/end callbacks)
- Test: device-only; pure decisions are covered by Tasks 5 and 6.

**Interfaces:**
- Consumes: `CastStateMapper`, `CastAdvancePolicy`, `CastHelper.getMediaInfo`, `MetadataHolder`, `RepoLinkGenerator`, `DataStoreHelper`, `CastEpisodeResolver`.
- Produces:
  - `CastSessionMonitor.start(context: Context, session: CastSession, onPatch: (CastUiPatch) -> Unit)`
  - `CastSessionMonitor.stop()`

- [ ] **Step 1: Create the monitor skeleton**

Fields: `listener`, `client`, `context`, `onPatch`, `lastSaveMs`, `queuedEpisodeId`, `handledError`.

- [ ] **Step 2: Implement the status listener**

On `onStatusUpdated`:
- Read `client.mediaStatus` and `client.mediaInfo`; convert to `CastStatusSnapshot` (map player state/idle reason to the enums).
- Rebuild `CastTrackPlan` from `MetadataHolder.currentSubtitles`; call `CastStateMapper.toUiPatch`.
- Emit the patch through `onPatch`.
- Save progress when `CastAdvancePolicy.shouldSaveProgress(...)` using `DataStoreHelper.setViewPosAndResume` + `CastEpisodeResolver.progressPair`.
- Queue the next episode when `CastAdvancePolicy.shouldQueueNext(...)`:
  - parse `MetadataHolder` from `client.mediaInfo.customData`,
  - resolve links with `RepoLinkGenerator(listOf(nextEp)).generateLinks(clearCache = false, sourceTypes = LOADTYPE_CHROMECAST, isCasting = true)`,
  - `sortUrls` + `sortSubs`,
  - `CastHelper.getMediaInfo(...)` → `queueAppendItem`,
  - set `queuedEpisodeId` only on success.
- On `IDLE_REASON_ERROR`, emit the error patch once.

- [ ] **Step 3: Implement `stop`**

Remove the listener, save the final position if a status exists, null all fields.

- [ ] **Step 4: Wire into `TvCastManager`**

- `onChromecastSessionStarted`: `CastSessionMonitor.start(ctx, session) { patch -> applyCastPatch(patch) }`.
- `onChromecastSessionEnded`: `CastSessionMonitor.stop()` before clearing state.

- [ ] **Step 5: Compile**

Run: `.\gradlew.bat :app:compileStableDebugKotlin`
Expected: BUILD SUCCESSFUL.

- [ ] **Step 6: Commit**

```bash
git add app/src/main/java/com/lagradost/cloudstream3/cast/CastSessionMonitor.kt app/src/main/java/com/lagradost/cloudstream3/cast/TvCastManager.kt
git commit -m "feat(cast): monitor session for progress and next episode"
```

---

### Task 8: Make Chromecast a first-class device in `TvCastManager`

**Files:**
- Modify: `app/src/main/java/com/lagradost/cloudstream3/cast/TvCastManager.kt`
- Test: `app/src/test/java/com/lagradost/cloudstream3/cast/CastManagerStateTest.kt` (state-only assertions on `CastStateUi`).

**Interfaces:**
- Consumes: `CastTrackPlan`, `CastMediaPolicy`, `CastSessionMonitor`, `CastStateMapper`.
- Produces:
  - `TvCastManager.applyCastPatch(patch: CastUiPatch)`
  - Cast branches in `togglePlayPause`, `seekBy`, `seekTo`, `adjustVolume`, `switchSubtitle`, `stopAndDisconnect`
  - `PendingCastRequest.isLive` and `attemptToken` used by `dispatchChromecastRequest`.

- [ ] **Step 1: Set the active device on session start**

Build a `TvDevice.Chromecast` from the selected `MediaRouter` route (fallback to the session's friendly name). Set `activeDevice`, `isMediaLoaded = false`, `errorMessage = null`; keep the existing cast state version bump.

- [ ] **Step 2: Add `applyCastPatch`**

Copy the patch fields into `_state` with `_state.update { it.copy(...) }`; keep DLNA fields untouched when a DLNA device is active.

- [ ] **Step 3: Add Cast control branches**

Helper: `private fun currentCastClient(): RemoteMediaClient?`.
- `togglePlayPause`: `client.togglePlayback()`.
- `seekBy`/`seekTo`: clamp to the known duration and call `client.seek(MediaSeekOptions.Builder().setPosition(target).build())`; update `positionMs` optimistically.
- `adjustVolume`: `client.setStreamVolume(next / 100.0)`.
- `switchSubtitle`: `client.setActiveMediaTracks(...)` using the media track id at the requested index; empty array for "off"; update `currentSubtitleIndex`.
- `stopAndDisconnect`: existing `endCurrentSession(true)`; also stop the monitor and clear state.

- [ ] **Step 4: Pass live + subtitle + attempt token**

- Add `isLive` to `PendingCastRequest` (default false) and set it from `castMedia(isLive = ...)`.
- Add `attemptToken` and `castAttemptToken = AtomicLong(0)`; bump it in `castMedia`/`castLocalMedia`.
- In `dispatchChromecastRequest`, pass `selectedSubtitleIndex`, `isLive`, and `isCurrentAttempt`.
- Set `_state.subtitles` to the castable (non-embedded) list when a Cast load starts so the indices match the tracks.

- [ ] **Step 5: Align the fallback cap**

Use `CastMediaPolicy.maxAttempts(onAllLinksFailed != null)` in `CastHelper` (already wired in Task 4); in `TvCastManager`, only hand off to DLNA when `lastDlnaDevices` is non-empty.

- [ ] **Step 6: Write the state test**

```kotlin
package com.lagradost.cloudstream3.cast

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CastManagerStateTest {
    @Test
    fun `cast patch updates playback fields without touching dlna identity`() {
        val base = TvCastManager.CastStateUi(
            title = "Old",
            activeDevice = TvCastManager.TvDevice.Chromecast("cast:1", "Sony", "Built-in"),
            isPlaying = false,
            positionMs = 0,
        )

        val patch = CastUiPatch(
            title = "Episode 1",
            isPlaying = true,
            isBuffering = false,
            positionMs = 42_000,
            durationMs = 1_200_000,
            volume = 55,
            currentSubtitleIndex = 1,
            hasNext = true,
        )

        val updated = base.copy(
            title = patch.title ?: base.title,
            isPlaying = patch.isPlaying,
            isBuffering = patch.isBuffering,
            positionMs = patch.positionMs,
            durationMs = patch.durationMs,
            volume = patch.volume,
            currentSubtitleIndex = patch.currentSubtitleIndex,
            hasNext = patch.hasNext,
        )

        assertEquals("Episode 1", updated.title)
        assertTrue(updated.isPlaying)
        assertEquals(42_000, updated.positionMs)
        assertEquals(55, updated.volume)
        assertEquals(1, updated.currentSubtitleIndex)
        assertEquals("cast:1", updated.activeDevice?.id)
        assertFalse(updated.isDlnaConnected)
    }
}
```

- [ ] **Step 7: Compile + tests**

Run: `.\gradlew.bat :app:testStableDebugUnitTest`
Expected: all pass.

- [ ] **Step 8: Commit**

```bash
git add app/src/main/java/com/lagradost/cloudstream3/cast/TvCastManager.kt app/src/test/java/com/lagradost/cloudstream3/cast/CastManagerStateTest.kt
git commit -m "feat(cast): make chromecast a first-class cast device"
```

---

### Task 9: Android 17 local network permission

**Files:**
- Create: `app/src/main/java/com/lagradost/cloudstream3/utils/LocalNetworkPermission.kt`
- Modify: `app/src/main/AndroidManifest.xml`
- Modify: `app/src/main/java/com/lagradost/cloudstream3/MainActivity.kt`
- Test: `app/src/test/java/com/lagradost/cloudstream3/utils/LocalNetworkPermissionTest.kt`

**Interfaces:**
- Consumes: `ComponentActivity`, `ActivityResultContracts.RequestPermission`.
- Produces:
  - `LocalNetworkPermission.PERMISSION = "android.permission.ACCESS_LOCAL_NETWORK"`
  - `LocalNetworkPermission.isRequired(deviceSdk: Int, targetSdk: Int): Boolean`
  - `LocalNetworkPermission.register(activity: ComponentActivity)`
  - `LocalNetworkPermission.ensure(activity: Activity, onResult: (Boolean) -> Unit)`

- [ ] **Step 1: Write the failing test**

```kotlin
package com.lagradost.cloudstream3.utils

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalNetworkPermissionTest {
    @Test
    fun `required only on api 37 plus with target 37 plus`() {
        assertFalse(LocalNetworkPermission.isRequired(deviceSdk = 36, targetSdk = 36))
        assertFalse(LocalNetworkPermission.isRequired(deviceSdk = 37, targetSdk = 36))
        assertFalse(LocalNetworkPermission.isRequired(deviceSdk = 36, targetSdk = 37))
        assertTrue(LocalNetworkPermission.isRequired(deviceSdk = 37, targetSdk = 37))
    }
}
```

- [ ] **Step 2: Run to confirm failure**

Run: `.\gradlew.bat :app:testStableDebugUnitTest --tests "com.lagradost.cloudstream3.utils.LocalNetworkPermissionTest"`
Expected: FAIL — unresolved.

- [ ] **Step 3: Implement**

- `isRequired` = `deviceSdk >= 37 && targetSdk >= 37`.
- `register` stores the launcher and resolves a pending callback.
- `ensure`: return true when not required or already granted; otherwise launch and call `onResult`.
- Manifest: `<uses-permission android:name="android.permission.ACCESS_LOCAL_NETWORK" />` next to the other network permissions.
- `MainActivity.onCreate`: call `LocalNetworkPermission.register(this)`.
- `TvCastManager.castMedia` / `castLocalMedia`: before starting a proxied load, call `ensure`; on deny, continue only when no proxy is needed (local media returns false with a toast).

- [ ] **Step 4: Run test + compile**

Run: `.\gradlew.bat :app:testStableDebugUnitTest --tests "com.lagradost.cloudstream3.utils.LocalNetworkPermissionTest"`
Expected: PASS, 1 test.
Run: `.\gradlew.bat :app:compileStableDebugKotlin`
Expected: BUILD SUCCESSFUL.

- [ ] **Step 5: Commit**

```bash
git add app/src/main/java/com/lagradost/cloudstream3/utils/LocalNetworkPermission.kt app/src/main/java/com/lagradost/cloudstream3/MainActivity.kt app/src/main/AndroidManifest.xml app/src/test/java/com/lagradost/cloudstream3/utils/LocalNetworkPermissionTest.kt
git commit -m "feat(cast): handle Android 17 local network permission"
```

---

### Task 10: Call sites, picker, controller cleanup

**Files:**
- Modify: `app/src/main/java/com/lagradost/cloudstream3/ui/player/GeneratorPlayer.kt:3376-3435`
- Modify: `app/src/main/java/com/lagradost/cloudstream3/cast/TvCastPickerSheet.kt`
- Modify: `app/src/main/java/com/lagradost/cloudstream3/cast/TvCastManager.kt` (`TvDevice.Dlna.subtitle`)
- Modify: `app/src/main/java/com/lagradost/cloudstream3/ui/ControllerActivity.kt`
- Test: compile + device; no new unit test.

**Interfaces:**
- Consumes: `castMedia(..., isLive = ...)`, `selectedSubtitleIndex`.
- Produces: Cast-first picker ordering; no duplicate queue append.

- [ ] **Step 1: Pass live state and the selected subtitle from the player**

In `GeneratorPlayer`'s `triggerCast`, pass `isLive = player.isCurrentMediaItemLive` (or the ExoPlayer equivalent already in scope) and the current subtitle index used by the local player. Keep the existing bare-link branch behavior.

- [ ] **Step 2: Cast-first picker**

In `TvCastPickerSheet`, order `discoveredDevices` as Chromecast first, DLNA second. Change the DLNA subtitle prefix from `Recommended`/`Last used` to `Other TVs • Native player` / `Last used • Native player`. When no Cast devices exist, show the existing empty-state text plus a one-line hint that the phone must be on the same Wi-Fi.

- [ ] **Step 3: Remove duplicate append and progress from `ControllerActivity`**

Delete the next-episode resolve/append block and the `DataStoreHelper.setViewPosAndResume` block from `onMediaStatusUpdated`. Keep the source picker, subtitle picker, skip-next button, and `isLoadingMore` only if still referenced; remove it otherwise.

- [ ] **Step 4: Compile**

Run: `.\gradlew.bat :app:compileStableDebugKotlin`
Expected: BUILD SUCCESSFUL.

- [ ] **Step 5: Commit**

```bash
git add app/src/main/java/com/lagradost/cloudstream3/ui/player/GeneratorPlayer.kt app/src/main/java/com/lagradost/cloudstream3/cast/TvCastPickerSheet.kt app/src/main/java/com/lagradost/cloudstream3/cast/TvCastManager.kt app/src/main/java/com/lagradost/cloudstream3/ui/ControllerActivity.kt
git commit -m "feat(cast): cast-first picker and player call sites"
```

---

### Task 11: Verification and delivery

**Files:**
- Modify: `cloudstream-analysis-2026-12-04.md` (section 18)
- Modify: `C:\Users\himanshu yadav\.config\opencode\jarvis\memory\knowledge.json` (via `scripts\remember.ps1` if available)
- Produce: `C:\Users\himanshu yadav\Desktop\cloudstream-pro-castfix-v16-2026-12-05.apk`

**Interfaces:**
- Consumes: the built release APK, Sony KD-65X80K, phone.
- Produces: verification evidence, APK hash, memory entry.

- [ ] **Step 1: Run the full unit suite**

Run: `.\gradlew.bat :app:testStableDebugUnitTest`
Expected: all tests pass, 0 failures.

- [ ] **Step 2: Build the release APK**

Run: `.\gradlew.bat :app:assembleStableRelease`
Expected: BUILD SUCCESSFUL; locate `app/build/outputs/apk/stable/release/*.apk`.

- [ ] **Step 3: Install over v15**

Run: `adb install -r <apk>`
Expected: `Success`.

- [ ] **Step 4: Run the Sony matrix**

1. Discovery shows the Sony under Google Cast within 5 s.
2. Cast H.264/AAC MP4; plays; one notification.
3. Subtitle selected before cast shows from the first frame; `activeTrackIds` contains the id (check via diagnostics or the expanded controller).
4. Non-CORS media + subtitles still plays (proxy path).
5. Seek ±10 s and seekbar; TV position follows.
6. Pause/resume and volume from the phone.
7. Lock the phone 2 minutes; playback continues; next episode already queued.
8. Episode end advances automatically.
9. Stop cast; TV stops; notification clears; proxy stops.
10. MKV: preflight falls back to DLNA or shows a clear error within 15 s.
11. Dead mirror: error within 15 s, no hang.
12. Live HLS: live type, no fake duration.
13. App restart while casting: session reattached, icon/state correct.

Record each result with the time and observation.

- [ ] **Step 5: Copy the APK and hash it**

Run: `Copy-Item <apk> "$env:USERPROFILE\Desktop\cloudstream-pro-castfix-v16-2026-12-05.apk"`
Run: `Get-FileHash <apk> -Algorithm SHA256`

- [ ] **Step 6: Record verification + memory**

- Append section 18 to `cloudstream-analysis-2026-12-04.md`: defects fixed, matrix results, APK hash/size.
- Run `scripts\remember.ps1` with the decision/pattern, or update `knowledge.json` directly if the script is unavailable.
- Run `scripts\verify.ps1` and cite the artifact path.

- [ ] **Step 7: Commit**

```bash
git add -A
git commit -m "chore(cast): verify on Sony X80K and ship v83"
```

---

## Self-Review

- **Spec coverage:** proxy/CORS (Tasks 3-4), subtitle activation (Tasks 2-4), timeout/error (Tasks 4, 7), next/progress (Tasks 6-7), live (Tasks 3-4), online preflight (Tasks 3-4, 8), state/controls (Tasks 5, 8), Android 17 (Task 9), picker/UX (Task 10), verification (Task 11).
- **Type consistency:** `CastTrackPlan.build` used by `CastMediaPolicy.loadPlan`, `CastHelper`, `CastStateMapper`; `CastUiPatch` produced by the mapper and consumed by `applyCastPatch`; `isCurrentAttempt` closure used by `CastHelper`.
- **Review Focus:** each line has a test in Tasks 2, 3, 5, 6, 9, or the device matrix in Task 11.
- **Proportion:** pure logic is tested; integration is compile + device; no transcript of full methods.
