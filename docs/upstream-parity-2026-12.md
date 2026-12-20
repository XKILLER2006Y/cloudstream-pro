# Upstream parity triage (December 2026)

- Local baseline: `main` at `5113ff685`
- Upstream: `upstream/master` at `4e4ab0848` (23 commits ahead of local `main`)
- Method: `git cherry -v main upstream/master` returns 17 commits that are not patch-equivalent. Each was compared against the fork's own implementation before deciding whether to port it.

## Outcome

No upstream code commit required a direct port. Twelve are already covered by independent implementations in this tree, one (`a28e6468f`, download toasts) is partially covered, one (`3f7efa299`, CloudflareKiller deadlock) targets a code path this fork does not use, and three Weblate translation commits are left to a dedicated translation sync because the locale files have diverged.

The remaining six upstream merge commits (`cb3574c64`, `ae77c9425`, `7164b7c01`, `2c42f83dd`, `fc04b207f`, `b84504077`) are Weblate or upstream-sync merges and carry no separate code change.

## Commit-by-commit

| Upstream commit | Change | Disposition | Evidence in this tree |
| --- | --- | --- | --- |
| `4e4ab0848` | Auto-skip intro/outro (#2618) | Covered | `AutoSkipController`, `AutoSkipControllerTest`, player wiring in `GeneratorPlayer` |
| `3f7efa299` | CloudflareKiller deadlock (#3384) | Not applicable as written | Fork `CloudflareKiller.proceed()` already calls `chain.proceed` and has no `Requests.await()` call. The remaining `runBlocking`/`WebViewResolver` hazard is documented in `docs/verification-baseline.md` under "Known, unfixed, and why" |
| `a4882bc6a` | Subtitle search crash on non-numeric sync id (#3383) | Covered | `GeneratorPlayer` subtitle searches use `toIntOrNull()` for TMDb, MAL and AniList ids |
| `e101b3e45` | LiveHelper memory leak (#3376) | Covered | `CS3IPlayer.releasePlayer` calls `LiveHelper.unregisterPlayer(exo)` |
| `90b6d99b5` | Malformed `cloudstreamplayer:` link crash (#3374) | Covered | `PlayerDeepLink` rejects links without a non-blank authority; `PlayerDeepLinkTest`; `MainActivity` routes through it |
| `e8331f5d0` | Memory leaks in activity result and home adapter (#3361) | Covered | `CommonActivity` holds the activity through a `WeakReference` and clears the launcher; `HomeFragment` keeps the adapter local |
| `13cff1123` | Missing NSFW provider setting (#3359) | Covered | `SettingsProvidersScreen` exposes the `enableNsfwOnProviders` switch |
| `7b83aba1e` | Tunneled playback (#3356) | Covered | `CS3IPlayer.setTunnelingEnabled`, `PlayerGestureHelper`, `tunneled_playback_*` preference and strings |
| `b49197991` | Software decoding options (#3333) | Covered | Smart Auto decoder escalation in `SmartDecoderPolicy`, `SmartDecoderPolicyTest` and `CS3IPlayer` |
| `b36bc9a42` | Nova player (#3332) | Covered | `NovaPlayer` action and the `org.courville.nova` `<queries>` entry |
| `2dcc25c39` | Kodi (#3328) | Covered | `KodiPackage` action and the `org.xbmc.kodi` `<queries>` entry |
| `a28e6468f` | Download failure toasts (#3261) | Partially covered | `error_file_*_toast` strings and failure toasts exist in `DownloadManager`; the sealed `DownloadStatus` refactor was not ported because the fork's downloader has diverged (DASH and resume paths) |
| `998dda982` | `episodeIndex` increment bug (#3342) | Covered | `PlayerGeneratorViewModel.loadLinksPrev` decrements the index and `loadLinksNext` increments it |
| `818009c97` | Binary compatibility dump (#3330) | Covered | `library/api/jvm/library.api` already contains `splitUrlParameters`, `Antarcticadocs`, `FirestreamSite`, `Handfacesnap` and `Hexload` |
| `f60904cd7` | Weblate (Swedish) | Not ported | Locale files have diverged; a test cherry-pick conflicts in `values-b+am`, `values-b+hr` and `values-b+pt` |
| `802fa9579` | Weblate (Korean) | Not ported | Same translation-sync reason |
| `5d139abf9` | Weblate (Ukrainian) | Not ported | Same translation-sync reason |

## Re-check

Run the parity query again after any upstream sync:

```bash
git fetch upstream
git cherry -v main upstream/master
```
