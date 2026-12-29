# Verification baseline

What CI actually proves, what it does not, and where the known holes are.
Baseline snapshot: base commit `495c2cae1` for the batch-5 audit changes.
Run IDs below are historical references for the trees named with them; current
verification is the latest green `build` run on `main`. Test counts in older
milestone notes are frozen to their pinned commit; current totals are printed by
the CI summary rather than hard-coded here. This update covers the cloud-sync
policy/limits work, release workflow hardening, action SHA pinning, docs
consistency checks and fastlane metadata. This revision also records the
`#121`/`#122` All Extensions and target-quality verification: the required CI
build and post-merge main run remain the gate, while the device lane now pins
dialog rendering, layout variants, chip persistence, D-pad focus wiring and
adapter probe-pill rendering. Earlier milestone lines about `#92-#94` stay
pinned to the tree at that commit; review the current workflow files for the
authoritative gate.

No local compile is expected or permitted on the operator machine. Gradle,
Kotlin and NDK work is CPU/thermal/SSD-expensive and is treated as hardware
harm; all verification runs on GitHub-hosted runners. The repo is public, so
those runners are free and unmetered.

### `#121`/`#122` All Extensions verification

The in-player All Extensions page and target-quality selector merged through
PR `#122` (`927d1e58`). Verification for that change:

- Required CI `build` run `51776470262` on `81052930d` passed.
- Post-merge `main` CI `build` run `51778193708` on `927d1e58` passed.
- JVM class `Issue121AllExtensionsTargetQualityTest` pins the aggregation,
  target-quality ranking, normalization and persistence policy.
- Device class `AllExtensionsDeviceVerificationTest` (androidTest) inflates
  `dialog_all_extensions` in a themed Activity and verifies its binding,
  header, target-quality container, list, empty state and retry control;
  checks both `player_select_source_and_subs` orientation variants expose
  `target_quality_scroll`, `target_quality_chips` and `all_extensions_btt`,
  with `NonFocusableHorizontalScrollView` keeping the scroll container out of
  the D-pad focus order while chips and lists stay focusable;
  binds `TargetQualitySelector` with nine chips, selected state, click
  persistence, stable chip IDs and D-pad `nextFocusUpId`/`nextFocusDownId`
  propagation; isolates profiles/accounts and normalizes Unknown/invalid values
  to Auto; and renders synthetic `AllExtensionsAdapter` rows in a themed
  context against cached `GhostScanner` probes so title, provider,
  quality/protocol/audio pills and health text/visibility are asserted without
  any network probe.

Target quality is also editable per profile in the profile settings dialog
(Settings → Player → Source priority → Edit → profile settings gear). That row
reuses `TargetQualitySelector.labels`/`optionLabel` and `QualityDataHelper`
persistence, while the in-player target-quality chips and selection order are
unchanged.

Device-only behavior that remains unproven by these deterministic tests:
real third-party provider aggregation, live probe and Cloudflare/WebView
flows, real TV hardware and HDMI D-pad navigation, and tunneled or HDR
playback on hardware decoders. No live-provider coverage is claimed.

## The gate

Workflow: `.github/workflows/ci.yml`, job id **`build`**.

### Branch rules

`main` is protected by the ruleset "Protect main", not by classic branch
protection. Everything reaches `main` through a pull request whose `build`
check is green, and the ruleset has **no bypass actors** - repository admins
included. Direct pushes are rejected, so no commit can be verified only after
it has landed.

Two consequences worth knowing before editing `ci.yml`:

- The `pull_request` trigger must never be path-filtered. A docs-only PR would
  produce no `build` check, and a required check that never reports blocks the
  PR forever instead of leaving it unverified.
- The job id must stay `build`. The ruleset requires that exact context.

The job id is not cosmetic. The "Protect main" ruleset requires a status check
whose context is `build`. Renaming the job removes that context and blocks
every pull request, and it only shows up as a bypass notice on a direct admin
push. Leave it alone.

| Step | Covers |
| --- | --- |
| Verify workflow action pins | Every action `uses:` line in `.github/workflows/*.yml` is a full commit SHA with a `# vN` comment (Dependabot updates the pins) |
| Verify plugin ABI contract | `:library:checkKotlinAbi` - the extension binary surface |
| Compile all modules | `:library:compileAndroidMain`, `:library:compileKotlinJvm`, `:shared:compileAndroidMain`, `:desktopApp:compileKotlinJvm`, `:app:compilePrereleaseDebugKotlin`, `:app:compilePrereleaseDebugAndroidTestKotlin`, `:app:compileStableReleaseKotlin` |
| Unit tests | `:app:testPrereleaseDebugUnitTest` + `:library:jvmTest` (counts are printed by the CI summary). Stable-release unit tests are not in the merge gate; the release workflow's `verify` job runs release gates before build/publish |
| Android Lint | `:app:lintPrereleaseDebug` and `:app:lintStableRelease` - fails on errors, reports warnings across both reports |
| Assemble | `:app:assemblePrereleaseDebug` and `:testplugin:assembleDebug`, uploaded as artifacts |
| Dependency integrity | `gradle/verification-metadata.xml` verifies SHA-256 checksums for all resolved plugins/dependencies; per-project `gradle.lockfile` files (plus `settings-gradle.lockfile`) lock resolved versions through `dependencyLocking { lockAllConfigurations() }`; `settings.gradle.kts` adds content filters on JitPack and the Gradle Plugin Portal |

`:desktopApp` is a 97-line Compose desktop demo, not a shipping app. It is
compiled only so it cannot rot unnoticed. `:docs` is a Dokka aggregator with
no source files and is not built.

### Instrumentation lane

Workflow: `.github/workflows/android-instrumentation.yml`, job **`instrumented`**.
It is deliberately **not** a required check: `build` stays the only merge gate.
It runs on pushes to `main`, on pull requests that touch `app/`, `shared/`,
`library/`, `gradle/` or the workflow itself, and on dispatch. The job uses an
API 34 `google_apis` x86_64 emulator on `ubuntu-latest` with `/dev/kvm`
(`reactivecircus/android-emulator-runner@v2`) and runs
`:app:connectedPrereleaseDebugAndroidTest` with a curated class filter:

| Test | Proves on a device |
| --- | --- |
| `ExampleInstrumentedTest#layoutTest` | `MainActivity` launches and every view binding binds its layout. Repaired in #69: the trailer layout was cross-bound to the player binding, which broke when `player_binge_cancel_button` was added. |
| `UriSerializerTest` (3) | `Uri` serialization and round trips through kotlinx. |
| `PlayerDeepLinkTest` (6) | Opaque, path-only and blank-authority `cloudstreamplayer:` links are rejected before `getQueryParameter`; the encoded URL is decoded once; `name` and malformed escapes behave. |
| `OfflinePlaybackExtrasTest` (6) | `pos`/`position` and `dur`/`duration` are read as Long or Int, and the extra keys are stable. |
| `NsfwProviderPreferenceTest` (2) | The Providers switch and `MainActivity`'s raw preference read agree on `enable_nsfw_on_providers_key`, default off. |
| `AllExtensionsDeviceVerificationTest` (7) | `dialog_all_extensions` and both `player_select_source_and_subs` orientations inflate in a themed Activity; `TargetQualitySelector` renders nine focusable chips with D-pad up/down wiring, updates selection in place with stable IDs, persists per profile/account and normalizes invalid values to Auto; `AllExtensionsAdapter` renders synthetic rows with cached `GhostScanner` probes for title, provider, quality/protocol/audio and health pills. Offline and deterministic. |

Historical baseline: run 49100946173 on `e6993a93f`, 18/18 tests, 8.3 minutes.
With `AllExtensionsDeviceVerificationTest` added, the deterministic class list
is 25 tests (18 historical + 7 new). The runner is GitHub-hosted: no local
emulator, SDK or Gradle is involved.

Deliberately excluded from this lane: `ExampleInstrumentedTest`'s provider tests
(every provider over the network) and `SerializationClassTester` (Instancio over
every serializable class). Both are slow and flaky and would make the lane
untrustworthy; they belong in a separate nightly lane. The androidTest sources
are still compiled by the required `build` job, so test code cannot rot silently
when this lane is skipped.

What the lane still cannot prove: hardware decode (DV/HDR10/tunneled playback),
real TV input and HDMI D-pad hardware, cast/LAN, WebView Cloudflare flows,
live third-party provider aggregation or live probes, real-session lifecycle
leaks, and the actual `handleAppIntent` navigation (the parser is covered, the
Activity path is not).

### Nightly lane

Workflow: `.github/workflows/android-nightly.yml`, job **`nightly`**. It runs on
the same API 34 emulator at 03:00 UTC, on dispatch, and on pull requests that
touch the workflow, `app/build.gradle.kts`, `app/src/main/**`,
`app/src/androidTest/**`, `library/**`, `shared/**`, `gradle/**`,
`build.gradle.kts`, `settings.gradle.kts` or `testplugin/**` - a workflow that
only exists on a PR cannot be dispatched, and the serialization/extension-load
checks need to run for PRs that change app code, the library or Gradle
configuration. It is not a required check.

The run is `SerializationClassTester` (2), the deterministic tests above
(18 historical + 7 `AllExtensionsDeviceVerificationTest` = 25) and the
3 `ExtensionLoadTest` tests: 30 tests once the new class is present (23 at the
older pinned baseline).

`SerializationClassTester` walks every `@Serializable` class in the dex with
Instancio and compares Jackson against kotlinx, in both directions. Two
constraints keep it working:

- Instancio is pinned to **3.7.1** (raised from 3.7.0 on #83; same major, same
  Java 8 bytecode). 4.x and up calls `ServiceLoader.stream()`, which Android's
  `ServiceLoader` does not have; the test died in provider loading on 438
  classes before comparing anything. Dependabot ignores `>=4.0.0`.
- The first successful run found **14 annotation drifts**, all fixed: fields
  with only `@SerialName` that Jackson wrote camelCase (TMDB discover, weekly
  schedule and cache payloads, AniList `Page`), `@Serializable` enum constants
  without `@JsonProperty` (`CloudSyncValueType`), and computed getters Jackson
  serialized but kotlinx ignored (`TmdbTitle.displayTitle/year/usable`,
  `TmdbDiscoverItem.displayTitle/releaseYear`, now `@get:JsonIgnore`).

Provider tests no longer pass vacuously. `:testplugin` is a pinned extension
built in this lane, copied into the androidTest assets and loaded with
`PluginManager.loadPlugin` - the same `PathClassLoader(plugin, host)` path a
`.cs3` takes. `ExtensionLoadTest` (3 tests) asserts that:

- `manifest.json` at the APK root is parsed, the class named in it is
  instantiated, and `BasePlugin.load()` registers a provider whose
  `sourcePlugin` is the fixture file, so a bundled provider of the same name
  could not satisfy the test
- `search`, `load` and `loadLinks` reach a loopback HTTP server the test starts,
  and the paths that arrived are asserted, so a result that never left the
  process fails the test
- `unloadPlugin` removes the provider and its plugin mapping again

Writing the test found a real leak. `removeAll { }` on the atomic provider lists
resolves to the stdlib extension, which walks `AtomicMutableList.iterator()` -
a snapshot - so it removed nothing: an uninstalled extension kept every provider
registered, and its per-provider home-cache entries alive, for the rest of the
process. `unloadPlugin` and the eviction in `APIRepository` now take a snapshot
and remove by element.

The site behind it is a small fixture server, not a real provider. The lane
proves the extension pipeline and the network stack on a device; it does not
prove any third-party extension or any live site. That is still why
`ExampleInstrumentedTest`'s `providerCorrectHomepage` / `testAllProvidersCorrect`
stay out of both lanes: they need real sites, and a red run would say nothing
about this tree.

A failed scheduled or dispatched run opens one issue labelled `nightly` (or
comments on the existing one); a green run closes it. Pull-request validation
never touches issues. The issue path was exercised on `d0eb53adf`: the recovery
step ran, found no open issue and succeeded.

Cloud sync adds 58 app tests: `CloudSyncMergeTest` (15) for value encoding and
the merge/tombstone/tie-break rules, `CloudSyncEngineTest` (14) for conflict and
concurrent-edit behavior including malicious-remote sanitization and
first-sync conflict retries, `CloudSyncPolicyTest` (8) for the sync allowlist,
type validation and document limits, `CloudSyncLocalApplyTest` (3) for the
shared re-read/commit lock, and `CloudSyncWebDavTest` (18) for the HTTP adapter
against a loopback `com.sun.net.httpserver` including Content-Length and streamed
size caps. `DataStoreCloudSyncLocalStore` commits synced preferences
synchronously (checked `commit()`) before writing the journal, excludes
`home_cache` alongside other non-transferable keys, and `CloudSyncManager`
primes the journal through the engine mutex. The contract is documented in
`docs/cloud-sync.md`. CI proves the JVM behavior only: a real WebDAV server,
WorkManager scheduling and the settings UI still need a device. `DataStore.setKey`/`removeKey`/`removeKeys` and `Editor.apply` acquire the same
`CloudSyncLocalWriteLock` as `CloudSyncLocalApply`, so a normal local edit cannot
interleave with the sync re-read/commit.

Discovery adds 36 app tests: `ActorFilmographyRepositoryTest` (8) and
`TmdbCatalogTest` (9) cover person resolution, credit mapping and the
filmography filter rules; `DiscoverQueryTest` (10) covers the catalogue-aware
TMDB query builder; `DiscoverRepositoryTest` (9) covers `/discover` payload
mapping, dedupe and pagination. TMDB is catalogue-only - selecting a card starts
a normal provider search. CI proves the JVM behavior only: TMDB is unconfigured
in CI (no API key), and no device has rendered the sheet, the Discover grid or
the TV focus path.

Auto-skip adds 19 app tests: `AutoSkipControllerTest` covers the configured
countdown, expiry, re-report no-op, declined windows, pause/tap cancel,
backward-seek re-arm (inside and after leaving the window), window-exit
dismissal, per-type filtering and the rounded label seconds. CI proves the JVM
state machine only. A second pass (#48) replaced the width animation with
transform-only reveal, kept the accessibility label stable (remaining time via
`stateDescription`), and gated label updates to once a second - but the motion,
tap decline through the touch layer, TV focus, haptic intensity and TalkBack
output still need a device. Stamp retrieval (AniSkip, TheIntroDB, IntroDb,
AnimeSkip) already existed and stays network-bound; the tests never call it.

DASH downloads add 9 app tests: `DashExportTest` covers manifest-URL detection,
the per-episode cache name, ISO-8601 duration parsing (days, hours, minutes,
seconds, fractional seconds, truncated input rejected), the size estimate
(duration x top bandwidth x1.15, single-quoted attributes, missing/zero/
oversized input) and a pin that `LOADTYPE_INAPP_DOWNLOAD` admits `DASH`. The
export path (#50) runs media3 Transformer - the engine that plays the manifest
- with the link's own headers and copies the resulting MP4 into the normal
download folder; Stop cancels it and a failed or stopped export removes its
placeholder entry. CI proves it compiles and that the pure decisions hold. No
device has exported a manifest, cancelled one with Stop, or copied a large
result over SAF, and Transformer selects the manifest's highest tracks, so a
low-quality label on a manifest that carries every quality downloads the top
one.

Dolby Vision adds 18 app tests: `DolbyVisionHdr10Test` (12) pins profile
parsing from codec strings, the TV/phone/profile-8 decision, Annex-B stripping
(RPU, enhancement layer, non-zero layer id, 3- and 4-byte start codes) and
length-delimited stripping with the malformed/unchanged split that lets the
caller probe a framing width. `DolbyVisionHdr10TrackOutputTest` (6) drives the
real `TrackOutput` seam with a recording delegate: the exact `Format` rewrite
to `video/hevc` + `hvc1.2.4.L153.B0`, the sample bytes that reach the renderer,
the strict pass-through on a phone, and the 2-byte length probe. The fallback
(#52) relabels a profile 7 track and drops its Dolby-only NALs, which is what
makes the HDR10 base layer decodable on TV; it does not convert DV7 to DV8.1,
because that needs the reference's native libdovi bridge and a device to prove
the 8.1 output. No device has played a remux through the path, so decoder
quirks, tunneled playback with HDR10 metadata and seek behaviour are
device-only checks. HLS and DASH are not covered at all: the wrap sits on the
container `ExtractorsFactory`, and adaptive streams never pass through it.

Local library adds 13 app tests: `LocalLibraryIndexTest` pins the video
extension filter (case, `.part`/`.tmp`, hidden and extensionless files), folder
grouping with the root labelled "Downloads", natural name order (`Episode 2`
before `Episode 10`), URI dedupe, folder and file filtering, and size totals.
The scanner (#54) walks the configured download folder through `SafeFile` on
`Dispatchers.IO`, capped at depth 6 and 2000 files, and keeps partial results
when a provider throws; the sheet is read-only and plays through
`OfflinePlaybackHelper.playUri`. CI proves the pure index only: no device has
listed a MediaStore-backed default directory, focused the sheet with a D-pad,
or played a file from it.

Weekly schedule adds 23 app tests: `WeeklyScheduleTest` pins the today-forward
seven-day window (ordered buckets, 1-31 clamp, out-of-range dates dropped, name
then season/episode order within a day), the dedupe identity
(show/season/episode, falling back to show/date), ISO air-date parsing (`null`,
empty, `"null"` and slash formats rejected), the TMDB mapping (`on_the_air`
page parsing, `next_episode_to_air` as the only air date, window filtering,
poster prefix, candidate id/name fallback) and the cache contract against a
fake transport (a fresh cache skips the network, force bypasses it, a failed
refresh serves the stale cache, no cache plus a failed fetch returns null, and
a week where every detail call fails takes the error path instead of caching an
empty week). The repository (#57) reads up to three `tv/on_the_air` pages and
makes one detail call per candidate, six in flight; the sheet is a Compose
dialog behind the Discover header, and every row starts a provider search
through `QuickSearchFragment`. CI proves the pure JVM behavior only: TMDB is
unconfigured in CI (no API key), so no run has shown a real week, and the
DataStore-backed 6-hour cache only round-trips in tests. Device-only: the lazy
list, D-pad focus on the rows, Coil poster loading and the locale-aware day
headers.

AniList browse adds 25 app tests: `AniListBrowseTest` pins the three-state
selection cycle (off -> include -> exclude -> off, never both buckets), the
GraphQL variable mapping (`genre_in`/`genre_not_in`/`tag_in`/`tag_not_in`,
trimmed search, season, year, format, a one-element sort list and
`isAdult: false`), the page and per-page clamps, the out-of-range year drop,
the preset rules (season from the calendar quarter, This season pins the
current year and TV format, Movies pins the format) and the parser/repository
contract against a fake transport (English -> romaji -> native titles,
medium-poster fallback, movie format, dropped adult/blank/id-less rows,
duplicate collapse, GraphQL errors, malformed JSON, and a page whose every row
was dropped suppressing `hasNext`). The sheet (#59) reads
`Page.media(type: ANIME)` behind the Discover header through a 10-second
transport; genre and tag chips cycle three states, with search, sort, season,
year, format and four built-in presets. CI proves the pure JVM behavior only:
no test calls AniList, the sheet has never rendered on a device, and D-pad
focus, the dropdown menus and Coil posters are device-only. Not ported: the
reference's dedicated tab, user-saved default filter sets, the full tag
taxonomy and the OAuth-specific search fixes (browse is unauthenticated).

LAN/QR remote play adds 13 app tests: `RemotePlayPageTest` pins the route
builders (`/play`, `/stream`, `/hls`, `/sub`), the unknown-extension clamp to
mp4, the direct/HLS/unsupported page states, subtitle `<track>` emission (label,
`srclang` only when a tag is known, sidecar paths), header title and source
rendering, the blank-title fallback and full HTML escaping of titles, labels and
paths. The page (#61) is served by the existing cast proxy at `/play/<token>`;
the cast picker's new row registers the selected link or downloaded file, starts
the cast foreground service and shows the QR hand-off. Direct streams reuse
`/stream` with Range support, HLS the rewritten `/hls` playlist, and sidecar
subtitles `/sub` as WebVTT. DASH sources render a notice instead of a broken
`<video>`. CI proves the markup and route builders only: no test opens a socket,
no TV has scanned the code, and native HLS on Tizen/webOS plus D-pad focus in
the picker remain device-only.

Cast adds no renderer tests after #93: `DlnaCastEngine`, `DlnaCapabilities`,
`CastAutoAdvance` and the renderer SOAP/polling tests are gone, so
`CastProtocolSimulationTest` (29) covers the HTTP wire only - range handling,
HEAD synthesis, HLS rewriting, subtitle conversion, DNS-rebinding guards and
CORS - and `CastProxyUnitTest` (12) covers mime and container sniffing, session
eviction and the proxy header budget; `CastMediaPolicyTest` (4) pins the
six-mirror budget. That is 22 fewer app tests than #92. What the JVM cannot
reach is the Cast session itself: MediaRouter discovery, `RemoteMediaClient`
load and pre-queue need a receiver, so the device lane and the manual Sony
checklist below are the only proof for them. The proxy is the part of the cast
path with real wire coverage, which is why it stayed.

Per-profile extension visibility adds 10 app tests:
`ProfilePluginVisibilityTest` pins the path-to-file-name normalization (forward
and Windows separators, blank and directory-only input), set normalization
(trim, dedupe, drop blanks), the toggle round trip, case sensitivity, and the
rule that a provider is hidden only when its owning plugin is hidden - bundled
providers have no `sourcePlugin` and stay visible. The feature (#64) stores the
hidden set through `UserPreferenceDelegate`, so it is account-scoped like the
rest of the profile data, and `filterProviderByPreferredMedia` drops hidden
plugins for home, quick search and search in one place. A hidden extension is
also skipped when it is the selected home page, and `setAccount` reloads home
when two profiles hide different sets. CI proves the pure helper only: no test
renders the extension dialog, switches profiles or observes a provider map, so
the toggle, the toast, the home fallback and D-pad focus in the dialog remain
device-only. Plugin *storage* is still global: hiding is a visibility filter,
not a sandbox, and an existing library entry can still reach the hidden
provider.

The upstream audit (#67) adds no JVM tests: the subtitle-id and player-URI fixes
are input-validation branches, the two leak fixes are lifecycle references, and
the NSFW switch reuses the preference reader that already existed in
`MainActivity`. The device lane (#69) now covers the player-link parser, the
offline-intent extras and the NSFW key agreement. The leak fixes, the actual
provider opt-in filtering and the malformed-intent Activity path remain
device-only checks, as does everything that needs a real third-party extension -
the nightly lane loads a fixture extension, which covers the loader and the
provider pipeline but not any site it would talk to.

The previous workflow ran the app tests only. The library JVM suite (547 tests
at the time) had never been executed by any workflow, and `:desktopApp` had
never been compiled at all.

### Labeler trigger

`labeler.yml` runs on `pull_request`, not `pull_request_target`. The latter
executes the base branch's copy with a write token, so a change to it can only
be validated after merge, and it is the standard fork-PR token-theft pattern.
`pull_request` executes the head branch's copy, so the PR that changes the
labeler also verifies it. Same-repo PRs still get a writable token; fork PRs are
skipped explicitly.

The workflow sat in `startup_failure` from 2026-12-02 to 2026-12-09 with no
change to its own file - 6 successful runs, then 9 failures. Node 20 was ruled
out as the cause: `dependency-review-action@v4` and `upload-artifact@v4` are
both `node20` and run fine. The trigger was the only unique factor.

### Deliberately declined updates

Nothing is held back for a platform-version reason any more. The four AndroidX
artifacts that used to be pinned below their `minSdk 24` releases, and the alpha
biometric pin that only existed because the floor was 23, all moved when the
floor did; the record is in "The minSdk ceiling" below. `dependabot.yml` keeps
exactly two `ignore` entries, and both fail for an API reason a newer release
does not fix: `org.instancio:instancio-core` 4+ and `org.jetbrains.kotlin*`
2.5+.

`org.jetbrains.kotlin` 2.5.0 is blocked because it changes what the ABI gate
requires. Under 2.5 the plugin also expects an Android dump:

```
ABI check failed for project library
Expected file with ABI declarations 'library/api/android/library.api' does not exist.
```

The gate runs before compilation, so the upgrade never reached a compile. It
would add a second committed contract baseline for `library`'s androidMain
surface - a deliberate migration, not a bump. That baseline now exists
(`library/api/android/library.api`, committed in #25 and generated in CI), so
the 2.5 block is no longer a missing file: it is that 2.5's ABI tooling would
be compared against a dump produced by 2.4's, which nobody has run, and 2.5
moves the language, the serialization plugin and the Compose compiler plugin
together. Hold until that run is deliberate.

`org.jetbrains.compose` 1.13.0 used to be declined here on the belief that it
required a platform this project could not express. That was wrong, and the
correction is recorded under "The minSdk ceiling": 1.13.0 landed in #89 on
`compileSdk 37.1`. The two lessons survive the change:

- The old ignore bound was `1.13.0-0`, not `1.13.0`, because semver orders
  `1.13.0-rc01` below `1.13.0`, so a release-level bound still let #21 through.
  Any future pre-release bound needs the same treatment.
- The "only a device can prove the UI" rule did not block the bump. The PR
  proved compile, the ABI dump and the full suite, which is what automated
  evidence can prove; rendering and playback remain device-only and are listed
  as such, not waved away.

The Kotlin/Gradle/AGP/Compose toolchain stays excluded from the minor-and-patch
group. Bundled with 39 unrelated bumps it produced #8, which failed on AAR
metadata (at the time Compose 1.13.0 required `compileSdk 37.1` and the project
compiled against 37.0) and became unmergeable as a whole. Toolchain moves
arrive as their own PRs, behind a compile and a test run.

Exclusions match **plugin ids**, not artifact names, which is why the Android
pattern is `com.android*`. `com.android.application*` and
`com.android.tools.build*` were in place when AGP 9.1.1 became 9.5.3, but the
bump arrived as `com.android.lint` and
`com.android.kotlin.multiplatform.library`, so #18 moved the whole Android
platform inside a group advertised as "2 updates". AGP 9.5.3 landed
deliberately as #18 only after release dry-run `48247155727` proved packaging
and signing on the new plugin.

Kotlin patch bumps are routine: 2.4.21 landed as #24 green on the AGP 9.5.3
base (`build` 10m50s) with no ABI movement. Kotlin 2.5 stays blocked because
it moves the ABI tooling, the language and the Compose compiler plugin at
once, not because anything is missing.

Plugin resolution flakes intermittently on fresh runners. It surfaces inside
the "Verify plugin ABI contract" step, because that step is the first thing to
evaluate the root project's plugin block - so plugin resolution, not the ABI
comparison, is what fails:

```
Plugin [id: 'com.android.application', version: '9.5.3', apply: false] was not found in any of the following sources:
- Gradle Core Plugins (plugin is not in 'org.gradle' namespace)
- Included Builds (No included builds contain this plugin)
- Plugin Repositories (could not resolve plugin artifact 'com.android.application:com.android.application.gradle.plugin:9.5.3')
BUILD FAILED in 9s
```

No `Caused by:` line, failing inside 9s, on a commit that resolved the same
plugin minutes earlier on the same runner image. The marker POM is published
(`.../com.android.application.gradle.plugin-9.5.3.pom` returns HTTP 200). Treat
a bare not-found with no cause chain as transient and rerun; do not unpin
versions over it.

The same flake hit **dependency** resolution on `feat/compose-113`, and there the
rerun was not enough: Central's CDN answered 404 for `compose 1.13.0` and
`coil 3.7.0` twice while both `.module` and `.pom` returned 200 from a normal
client. `settings.gradle.kts` now declares `https://plugins.gradle.org/m2` as a
last dependency repository - it mirrors Maven Central, so a warm edge on either
one is enough and nothing about what gets resolved changes. Since that note was
written, `gradle/verification-metadata.xml` now pins SHA-256 checksums for the
resolved artifacts, and repository content filters restrict JitPack to
`com.github.*`/`io.github.*` coordinates and keep `plugins.gradle.org/m2` off
Android/Google groups. The same coordinates still have to pass the same compile
and test lanes, now with checksum verification.

A bisect commit is the cheap way to tell a CDN problem from a code problem: with
the compose bump reverted and the platform change kept, resolution passed and
only a real compile error (`ExposedDropdownMenu`) remained. That one run said the
mirror was needed and that the platform change was innocent.

## The minSdk ceiling

minSdk is **24** (Android 7.0), raised from 23 on `feat/minsdk-24`. The section
below is kept because it is the record of *why* the raise happened and what is
still gated on the platform rather than the floor.

Four AndroidX artifacts had declared `minSdk 24` and were rejected by the
manifest merger against API 23. All four moved to their API-24 releases in the
same change, so none of them is pinned below the cutoff any more:

| Library | Was | Now |
| --- | --- | --- |
| `androidx.biometric:biometric` | `1.4.0-alpha07` | `1.4.0` (stable) |
| `androidx.navigation:navigation-runtime-android` | `2.9.8` | `2.10.2` |
| `androidx.work:work-runtime-ktx` | `2.11.2` | `2.12.0` |
| `androidx.palette:palette-ktx` | `1.0.0` | `1.1.0` |

The biometric pin deserves a note: it was an alpha *by necessity*, because
`1.4.0` stable declared minSdk 24 and this app shipped 23. It is genuinely used
(`BiometricAuthenticator`, app and account lock), so it could not be dropped to
escape the constraint. It is now on a stable release.

Two dependencies were held on a second wall, and that wall was **not real**:

| Library | Was | Now |
| --- | --- | --- |
| `io.coil-kt.coil3*` | `3.6.3` | `3.7.0` |
| `org.jetbrains.compose*` | `1.12.2` | `1.13.0` |
| `org.jetbrains.compose.material3:material3` | `1.12.0-alpha03` | `1.13.0` (stable) |

The record is worth keeping because the mistake was instructive. #83 concluded
that the `shared` KMP android target could not express `compileSdk 37.1`,
because `compileSdkMinor` exists only on `CommonExtension`. That was true and
useless: it checked the wrong API. The KMP target exposes `compileSdk` as a
**`CompileSdkSpec` action**, and `CompileSdkSpec.release(version) { }` takes a
`CompileSdkReleaseSpec` carrying `minorApiLevel`. Both have existed since AGP
8.13.0. So every module, KMP included, says:

```kotlin
compileSdk {
    version = release(libs.versions.compileSdk.get().toInt()) {
        minorApiLevel = libs.versions.compileSdkMinor.get().toInt()
    }
}
```

The platform is `37.1` via `compileSdkMinor = "1"` in the catalog. Nothing is
ignored for version reasons any more - `dependabot.yml` keeps exactly two
entries, instancio 4+ and Kotlin 2.5+, and both fail for API reasons a newer
release does not fix.

Two migrations rode along with Compose 1.13.0, both found by CI:

- `ExposedDropdownMenu` stopped being a member of
  `ExposedDropdownMenuBoxScope` and became a top-level extension, so it needs an
  explicit import (`SettingsItems.kt`).
- Material3 1.5 removed `thumb`/`track` from the **value-based** `Slider`
  overload and kept them only on the `SliderState` one. `com.mihon.material.Slider`
  now builds a `SliderState` (`value`, `steps`, `trackRange`) and calls that
  overload, aliasing the import as `MaterialSlider` so the wrapper cannot
  resolve to itself.

What this cost: Android 6.0 (API 23) devices. That was the trade - the floor had
been blocking four AndroidX majors and an alpha pin, and AndroidX is not going to
stop raising it.

## Plugin ABI contract

`library/api/jvm/library.api` is the JVM binary surface every third-party
extension compiles against. Removing or changing a public symbol there does
not fail any build. It surfaces as `NoSuchMethodError` inside an already
installed extension, on a user's device, with nothing red anywhere. It is the
only failure class in this project that no other check can see.

`library/api/android/library.api` is the same contract for the Android target,
which is a separate target with a separate surface.

Baseline, both produced by regenerating on CI and comparing hashes:

```
library/api/jvm/library.api
  sha256  E25D8B15E218BD15CC5A20EA8A348D1C9AB1CEEB85C4B8BB37FA675D0D7696B9
  size    614,801 bytes

library/api/android/library.api
  sha256  9E652F9E904B479C029FDC8825A2C5F64839BBEC87DE91C43874E465638402DF
  size    616,041 bytes
```

Five commits between `9d0ba14ca` (2026-11-24, when the JVM dump was last
written) and `fd409bc57` touched `library/src`. Across all of them the JVM
public contract did not move: the regenerated dump was byte-identical to the
committed one.

The Android dump holds signatures, not values: the only non-inherited Android
surface is buildkonfig's generated `BuildConfig`, and its API keys appear as
`getMDL_API_KEY ()Ljava/lang/String;` with no value in the file. Regenerating
after a version bump therefore does not churn it.

To change the surface on purpose:

```
# dispatching ci.yml on the branch regenerates both dumps and uploads them
gh workflow run ci.yml --ref <branch>
# download the library-api-dump artifact, commit it verbatim
git add library/api
```

There is no local alternative: `updateKotlinAbi` is a compile task and this
project does not compile on the operator machine. The `abi-dump` job is a
separate job gated on `workflow_dispatch` so that a manual dispatch can never
race or impersonate the required `build` status context.

`checkKotlinAbi` is the current task. `checkLegacyAbi` still works but Gradle
prints "use :library:checkKotlinAbi instead" and the alias will be removed in
a future Kotlin Gradle plugin release, so CI calls the real task directly.

### Verified to fail

A check that only ever passes is untested code wearing a safety label. The gate
was mutation-tested on 2026-12-09 (probe run 48229495306), which ran the control
case first so that a check failing unconditionally could not be mistaken for a
working gate:

| Case | Tree | Expected | Actual |
| --- | --- | --- | --- |
| Control | unmutated | pass | pass |
| Sensitivity | `SubtitleHelper.fromCodeToOpenSubtitlesTag` renamed to `...MUTATED`, a public symbol no library code calls | fail | fail |

The mutated run contained zero `e: file` compiler errors, so the failure was a
contract diff rather than a broken build. The message named the symbol, its JVM
descriptor and the dump line:

```
<<<ABI has changed>>>
@@ -9168,7 +9168,7 @@
 public final class com/lagradost/cloudstream3/utils/SubtitleHelper {
-	public final fun fromCodeToOpenSubtitlesTag (Ljava/lang/String;)Ljava/lang/String;
+	public final fun fromCodeToOpenSubtitlesTagMUTATED (Ljava/lang/String;)Ljava/lang/String;
```

Anti-patterns are filtered by annotation in `library/build.gradle.kts`:
`@Prerelease` and `@InternalAPI` are excluded from the dump, so anything
tagged unstable can move without tripping the gate.

## Lint: 0 errors, 0 warnings

`NewApi = 0` was always the number that mattered: the floor is clean and there
are no hidden crash-on-old-Android call sites. The floor was API 23 when this
section was written and is 24 now (`#88`); the number did not move in either
direction when the platform did. The 309-warning backlog is now closed, and
closed in the only way that stays closed: every issue is either fixed or
accepted with the reason written next to the setting that silences it. #77 took
it 309 → 172, #78 172 → 110, and #79 closes it.

| Disposition | Count | Recorded in |
| --- | --- | --- |
| Fixed in code or resources | 24 | listed below; the last 11 in #94 |
| Informational | 27 | `app/build.gradle.kts`, `lint { informational += }` |
| Disabled | 44 | `app/build.gradle.kts`, `lint { disable += }` |
| Suppressed at the call site | 8 | inline `@Suppress` / `tools:ignore`, with the reason |

The CI table counts `severity="Warning"` only, so informational issues are still
in `lint-results-prereleaseDebug.xml` and in the HTML report - they are just not
part of the number the summary prints.

### Where it stands now

The summary prints **0 errors, 0 warnings** on the #94 run, so the heading above
is current rather than historical. The last 11 came from #89 raising `minSdk`
23 -> 24 without deleting the guards that only existed to support 23:

| Site | Kind | What was removed |
| --- | --- | --- |
| `CommonActivity` (2), `DownloadQueueService`, `FullScreenPlayer` (2), `PlayerPipHelper`, `ResultFragmentPhone` | `ObsoleteSdkInt` x7 | `SDK_INT >= N` and `SDK_INT >= 24` comparisons whose taken branch is now the only branch |
| `layout/settings_title_top.xml` | `ObsoleteSdkInt` x1 | `tools:targetApi="n"`, which only silenced lint on `@android:id/list_container` |
| `drawable-v24` in `main`, `debug`, `prerelease` | `ObsoleteSdkInt` x3 | the qualifier can never be excluded at minSdk 24, so its content moved to `drawable/` and the flat pre-N `ic_launcher_foreground` it shadowed was deleted |

A matching `SDK_INT >= M` guard in `library/WebViewResolver` was removed in the
same pass. CI never lints `:library`, so it never appeared in the count, but
`:library:compileAndroidMain` compiles it. `SetTextI18n` went in #93: the
picker's `"Google Cast • Built-in"` literal is now `cast_mode_built_in`.

Nothing was silenced to get there. Every removal deleted a branch that could not
be taken on API 24+, so no test asserted on one and the asserted test count is
unchanged (current totals are printed by the CI summary).

### Informational: 27

The report still carries `GradleDependency` (15) and `NewerVersionAvailable`
(12) at hint severity. Dependabot files those upgrades; the pins that must not
move live in `.github/dependabot.yml`. At #79 the same split read
`NewerVersionAvailable` 24 / `GradleDependency` 20 / `AndroidGradlePluginVersion`
1, and the counts vary run to run with Maven-metadata reachability - 294 and 310
warnings for identical code in #54 - which is why they were moved out of the
warning count in the first place.

### Disabled: 44

| Issue | Count | Why |
| --- | --- | --- |
| `UselessParent` | 11 | each instance is a wrapper carrying an id, a runtime `visibility`, a weight or scroll flags that the screen binds; hoisting its attributes changes the ids code resolves |
| `NestedWeights` | 9 | proportional player and track-picker layouts; replacing weights with constraint percentages is a visual change CI cannot check |
| `UseCompoundDrawables` | 8 | in every flagged pair the icon is its own click target, or is assigned in code; merging it into the `TextView` deletes the hit area |
| `Aligned16KB` | 6 | `libconscrypt_jni.so` (conscrypt-android 2.5.2) and `libgojni.so` (torrentserver) ship from upstream artifacts that are not 16 KB page aligned. Not fixable here without dropping Conscrypt or Go. Breaks on 16 KB-page devices; the `pageSizeCompat` shim is already in the manifest |
| `TooManyViews` | 5 | the five player/result screens exceed the 80-view hint; they are `<include>`-assembled and split per layout flavour |
| `MergeRootFrame` | 2 | a `<merge>` root changes the include contract: the caller's `android:id` on `<include>` lands on a different view, and `PieFetchButton` inflates its layout without a parent |
| `OldTargetApi` | 2 | `targetSdk 36` until 37 can be device-tested; the behaviour change is edge-to-edge and inset related |
| `TooDeepLayout` | 1 | same screen family as `TooManyViews` |

### Suppressed at the call site: 8

| Issue | Count | Reason |
| --- | --- | --- |
| `BatteryLife` | 2 | `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` is requested only from the explicit user dialog, and this app is not distributed through Play - the manifest permission carries the same comment |
| `SourceLockedOrientationActivity` | 1 | `PlayerView.exitFullscreen()` restores the player's own orientation; Android 16 ignores the lock on large screens rather than failing |
| `DiscouragedApi` | 1 | the cast controller keeps its `fullSensor` lock for the same reason |
| `SetJavaScriptEnabled` | 1 | the plugin WebView runs Cloudflare and login pages; file and content access are disabled |
| `InsecureBaseConfiguration` | 1 | cleartext is allowed only in the base config - extensions and IPTV playlists are routinely plain HTTP, while the 18 auth and metadata domains are pinned to TLS |
| `PictureInPictureIssue` | 1 | `setAutoEnterEnabled` / `setSourceRectHint` needs a device to validate the transition; the ignore sits on `<application>`, which is where the detector reports |
| `NestedScrolling` | 1 | `result_sync_check` is the checked status list the sync code drives with `setItemChecked`; it sits in the sync dialog's `ScrollView` because the dialog scrolls as one page |

### Fixed in this pass: 13

`UseKtx` 3 (`SharedPreferences.edit { }`, with `edit(commit = true) { }` where the
journal write must stay durable), `UseTomlInstead` 2 (`gson` and `fuzzywuzzy`
moved into the version catalog), `ApplySharedPref` 1, `AppBundleLocaleChanges`
1 (fixed in the build script: `bundle { language { enableSplit = false } }`,
because the APK ships every translation), `UselessLeaf` 1 (a `LinearLayout`
whose only child was a commented-out button), `SmallSp` 1, `RtlSymmetry` 1,
`RelativeOverlap` 1 (the account dialog footer is a horizontal `LinearLayout`
now, so long localised labels push instead of overlapping),
`ClickableViewAccessibility` 1
(`LiquidGlassNavBar` now calls `performClick()`), and `LeanbackUsesWifi` 1
(resolved in the manifest: `android.hardware.wifi` is declared
`required="false"`, so Ethernet-only TVs can install).

Earlier passes closed `ContentDescription`, `HardcodedText` + `SetTextI18n`,
`UnusedAttribute`, `PluralsCandidate` (with the policy note above `strings.xml`),
the icon and vector family (`IconLocation`, `IconDuplicates`, `UnusedResources`,
`VectorRaster`, `VectorPath`) and every private-resource
reference (`PrivateResource`, `InternalInsetResource`, `DiscouragedApi` in
`UIHelper`).

Lint still fails the build on errors only. The remaining informational issues are
the accepted backlog; nothing here hides an error.

## Release path

Verified by a dry run of `release.yml` itself (`dry_run: true`), which
assembles with the real signing environment and asserts the result rather than
assuming it:

| Variant | Artifact | Signature | Signer |
| --- | --- | --- | --- |
| stable | `cloudstream-pro-${VERSION_NAME}.apk` (currently `cloudstream-pro-4.9.17.apk`) | valid | `CN=CloudStream Local Release` |
| prerelease | `app-prerelease-release.apk` | valid | `CN=CloudStream Local Release` |

Re-verified on 2026-12-09 against the bumped action majors
(`checkout@v7`, `setup-java@v6`, `setup-gradle@v6`,
`attest-build-provenance@v4`), both variants (historical run IDs below):

| Variant | Run | Steps |
| --- | --- | --- |
| stable | 48238165428 | assemble, identity check, artifact upload; attest and publish skipped |
| prerelease | 48238161784 | same |

Both reported `signer: CN=CloudStream Local Release` and
`sha256: ed88fbb0...cb0b4`, and the verification step printed "every published
APK is signed by the expected identity".

Cert SHA-256 `ed88fbb000fd5faa56c9e0ad1e566ef88152c8f79d99c26a531e4d90b92cb0b4`
- the same keystore as the locally built stable APK, so an existing install can
update to a CI-built release. The `SIGNING_KEYSTORE_BASE64` secret holds that
keystore.

`release.yml` always verifies signing secrets and the APK signer before
attesting or publishing anything, and fails on missing secrets, an unsigned APK
or an unexpected signer. There is no `HAS_SIGNING` gate and no unsigned
fallback. The workflow validates that `v${VERSION_NAME}` matches the tag,
derives prerelease status from `alpha`/`beta`/`rc`/`pre` tag suffixes (or the
rolling `pre-release` tag), requires tag pushes to be reachable from
`origin/main`, and compares `versionCode` with the latest stable release.
`verify` runs ABI, JVM tests and stable-release lint before `build`; `build`
has read-only contents and no persisted credentials, while `publish` (protected
by the `release` environment) is the only job with `contents: write`,
`id-token: write` and `attestations: write`. Assets are uploaded and verified
before the rolling tag moves or a release is published, without `--clobber`.

One piece of dead code stays, deliberately documented: the `prerelease`
signing config in `app/build.gradle.kts` is unreachable in CI - no workflow
sets `SIGNING_KEY_ALIAS`, and it looks for a keystore in
`~/work/_temp/keystore/` while the workflow writes `$RUNNER_TEMP/release.jks`.
The prerelease flavor falls back to the `release` config and is signed with the
same key. Changing it would be churn on the one path that must not break.

To re-verify without publishing: dispatch `release.yml` with `dry_run` set
to true.

`release-dry-run.yml` was deleted once `release.yml` gained `dry_run`. It
duplicated this path and carried a **second copy of the expected cert hash** -
one more place to update on keystore rotation, where a stale value means every
existing install silently fails to update. It was also weaker: it only warned
on an identity mismatch, where `release.yml` fails the run.

### Release builds are not minified

`app/build.gradle.kts` sets `isMinifyEnabled = false` and
`isShrinkResources = false` on the `release` build type, deliberately:
CloudStream loads external `.cs3` plugins through `DexClassLoader`, and those
plugins resolve host Kotlin, coroutine and library symbols dynamically at
runtime, so R8 stripping breaks plugin loading.

The `proguardFiles(...)` entries are therefore inert. There is no R8 step for
the gate to miss - but assembling a release proves compile, packaging, signing
and alignment, not shrinking.

## Known, unfixed, and why

**`CloudflareKiller` runs a coroutine on a blocking OkHttp thread.** `intercept`
is `runBlocking(Dispatchers.IO)`, so every request that needs a Cloudflare
bypass pins one OkHttp dispatcher thread and one IO thread until the WebView
finishes, up to a 20 s timeout. Per-host solves now use a bounded TTL
single-flight (`CloudflareCachePolicy` / `CloudflareHostTracker`) rather than a
per-host `Mutex`, so waiters share one solve and no lock is held across the
WebView.

The genuine deadlock shape is conditional, not routine. `WebViewResolver` is
built with `useOkhttp = false` on this path, so no nested OkHttp request is
made. The hazard lives in the *other* callers that pass `useOkhttp = true`,
where `shouldInterceptRequest` runs `runBlocking { app.get(...) }`
(`WebViewResolver.android.kt:258-269`) and can wait for a dispatcher slot held
by a Cloudflare interception that is waiting for a WebView. Saturating the
shared OkHttp dispatcher (`RequestsHelper.kt` `sharedDispatcher`:
`maxRequests = 128`, `maxRequestsPerHost = 32`) with plugin-installed
`CloudflareKiller` interceptors is required to deadlock. There are zero
in-repo production instantiations of `CloudflareKiller`; exposure is through
plugins that construct the public app class. Fixing this is a redesign of the
synchronous-interceptor-to-WebView bridge (Option C), not a patch, and it
cannot be validated without a device. Left as is, documented rather than
half-fixed.

**`CloudflareKiller`'s constructor cookie wipe is removed.** The old `init`
called `CookieManager.getInstance().removeAllCookies(null)`; it was replaced
with a host-scoped cookie clear before a WebView solve (`clearHostCookies`)
plus bounded TTL single-flight and bounded TTL `savedCookies`. Constructing the
interceptor makes no `CookieManager` call and cannot log out other hosts.

**Gradle 10 migration: no blocker left, and no release to migrate to.**
`--warning-mode all` is on the ABI and compile steps, so the banner names its
causes instead of staying anonymous. Three warnings were on the list; their
state on `c3e10a9be`:

- `The 'val name by creating { }' property delegate syntax` - removed in Gradle
  10, and ours: `library/build.gradle.kts` was the only occurrence. Replaced
  with the documented `create(name) { }` form (`library/build.gradle.kts:84`),
  which behaves identically here because the set is created eagerly and read two
  lines later either way.
- `Configuration.setVisible(boolean)` - removed in **Gradle 11**, not 10, and
  plugin-owned. There is no `setVisible` call site in this repo to fix.
- `org.jetbrains.compose.reload.gradle.HotReloadUsageType` used as an attribute
  value type - this was the hard-fail blocker, and it is gone. It shipped inside
  Compose Multiplatform 1.12.2, and Compose moved to 1.13.0 in #89. Checked
  against the published artifact rather than assumed: `compose-gradle-plugin`
  1.13.0 (3,947,325 B) contains **zero** occurrences of `HotReloadUsageType`,
  `compose.reload` or `org.jetbrains.compose.reload`; the only reload-named class
  left is
  `org/jetbrains/compose/desktop/application/internal/ConfigureHotReloadKt`.

So the compose-side blocker that made Gradle 10 unreachable is resolved, and the
one deprecation still standing is plugin-owned and belongs to Gradle 11. What
holds the bump now is the release channel, not this repo: `9.9.4` is current
stable (`services.gradle.org/versions/current`, built 2026-12-10), the next line
`9.10.0` exists only as `9.10.0-milestone-1`, and Gradle 10 exists only as the
nightly `10.0.0-20261213002105`. No milestone, no RC, no stable - so the wrapper
stays at 9.9.4 until one exists.

When Gradle 10 does ship, the first evidence to read is the
`--warning-mode all` banner on the ABI and compile steps. It is what named all
three warnings here, and one clean banner is the cheapest proof that nothing on
the removals list still lands.

**`UpdatedMatroskaExtractor` is 3,101 lines of hand-ported Media3.** It is
justified, not redundant: it carries recursive SeekHead traversal and embedded
attachment parsing that upstream cannot express, and `MatroskaExtractor.read()`
being `public final` rules out the subclass route. The hazard is drift:
`gradle/matroska-upstream-baseline.json` records the pinned upstream identity,
`MatroskaUpstreamDriftGuardTest` fails when the media3 pin or recorded
baseline/audit/fork deltas drift, and the required `build` job runs
`.github/scripts/check_matroska_upstream.py` to verify the pinned upstream
file's SHA-256 and byte count. The guard proves pin/manifest consistency,
upstream file identity, and presence of the documented fork deltas; it cannot
prove semantic completeness of a re-port after a bump or playback behaviour,
which remains device-only. See `docs/matroska-extractor-audit.md`.

**The Node 20 action runtime was migrated.** All eleven actions moved to
their current majors in one verified PR: `checkout@v7`, `upload-artifact@v7`,
`setup-java@v6`, `setup-gradle@v6`, `labeler@v7`, `attest-build-provenance@v4`,
`dependency-review-action@v5`, `configure-pages@v6`, `upload-pages-artifact@v5`,
`deploy-pages@v5`. The Node 20 warnings are gone - 0 occurrences in run
48237225805. `github/codeql-action` is a composite action that runs its own
binary, not JavaScript on a Node runtime.

Every `uses:` entry in `.github/workflows/*.yml` is now pinned to a full commit
SHA with the major version in a trailing comment, and the required `build` job
runs a pin-check step that fails if an action is added or edited back to a
mutable tag. Dependabot updates the pinned SHAs. `codeql.yml` uses the pinned
`v4` commit for `init` and `analyze`.

The same PR also repaired `PR Labeler`, which had been in `startup_failure`
since 2026-12-02. See "Labeler trigger" above.

## Dependency integrity (BUILD-02)

- `gradle/verification-metadata.xml` records SHA-256 checksums for the resolved
  plugin and library artifacts, including the Windows and Linux classifier
  variants needed by local Windows builds and GitHub's `ubuntu-latest`
  runners.
- `dependencyLocking { lockAllConfigurations() }` in `build.gradle.kts` locks
  every resolved configuration. Lockfiles live in `app/`, `library/`,
  `shared/`, `desktopApp/`, `docs/`, `testplugin/` plus the common
  `settings-gradle.lockfile`. Because Compose/Skiko resolve platform-specific
  desktop artifacts and Gradle rejects lock entries that are not resolved on
  the current OS, each module keeps a complete `gradle.lockfile` for Windows
  and `gradle-linux.lockfile` for Linux CI; `build.gradle.kts` selects the
  matching lock file. Regenerate both after a dependency change with
  `./gradlew ... --write-locks` on each OS.
- `settings.gradle.kts` restricts `jitpack.io` to `com.github.*`/`io.github.*`
  and excludes Android/Google coordinates from the `plugins.gradle.org` mirror
  so neither can shadow Central or Google artifacts.

## Verify without compiling locally

```bash
gh workflow run ci.yml --ref <branch>
gh run watch <run-id>
gh run view <run-id> --log-failed          # names file and line
gh run download <run-id> -n cloudstream-ci-reports
gh run download <run-id> -n android-instrumentation-reports
gh run download <run-id> -n android-nightly-reports
gh workflow run android-nightly.yml --ref main
gh run list --workflow "Android Instrumentation"
gh run list --workflow "Android Nightly"
gh api repos/XKILLER2006Y/cloudstream-pro/branches/main/protection   # 404: ruleset, not protection
gh api repos/XKILLER2006Y/cloudstream-pro/rules/branches/main        # actual rules
```

Branch protection is a **ruleset**, not classic protection. `/branches/main/protection`
returns 404 and does not mean the branch is unprotected.
