# Cloud Sync (WebDAV)

Status: merged in #41 (`5d307d206`), hardened by the batch-5 sync policy/limits work.
The JVM contract is covered by 58 tests (`CloudSyncMergeTest` 15, `CloudSyncEngineTest` 14,
`CloudSyncWebDavTest` 18, `CloudSyncPolicyTest` 8, `CloudSyncLocalApplyTest` 3). Only the JVM
contract is machine-proven; a real WebDAV server, WorkManager scheduling and the settings UI need a
device. Normal `DataStore.setKey`/`removeKey`/`removeKeys` and `Editor.apply` writes acquire the same
`CloudSyncLocalWriteLock` as `CloudSyncLocalApply`, so local edits cannot interleave with a sync
re-read/commit.

## What it does

Syncs the app datastore (`rebuild_preference`) between devices through a single JSON file on a
WebDAV server. The feature is opt-in, works offline, and never blocks playback or library writes.

Synced data:

- library, bookmarks, favorites and watch state
- resume positions and watch history
- per-account home/search preferences
- player settings that live in the datastore

Deliberately not synced:

- tokens and passwords (`DataStore.isSensitivePath`)
- non-transferable settings marked by `BackupUtils.isTransferable`, including `home_cache`
- plugin repositories, local plugin paths and plugin auto-download flags
- download paths, download queues, download bookkeeping
- account list and active profile index (`data_store_helper/account*`): the list holds lock PINs and
  the active profile must not change under the user on another device
- cloud-sync configuration itself (default prefs, not the datastore)

## Document format

`cloudstream-sync.json`:

```json
{
  "schemaVersion": 1,
  "initialized": true,
  "records": {
    "0/result_watch_state_data/1234": {
      "value": { "type": "string", "value": "{\"id\":1234,...}" },
      "updatedAt": 1765400000000,
      "deviceId": "0c4a..."
    },
    "0/video_pos_dur/1234": {
      "value": null,
      "updatedAt": 1765400100000,
      "deviceId": "0c4a..."
    }
  }
}
```

- `value: null` is a tombstone (the key was deleted).
- Preference values are canonical strings so they can be compared cheaply:
  - strings: the raw stored string, unchanged
  - booleans: `true` / `false`
  - ints/longs: decimal
  - floats: raw IEEE-754 bits as decimal, so no precision is lost
  - string sets: JSON array, entries sorted
- `updatedAt` is the local wall clock at the moment the value changed.
- `deviceId` is a random UUID generated once per install and stored in app state.

## Merge rules

1. Before every network call the local datastore is compared with the last journal. Changed,
   added and removed keys become records with `now` and this device id.
2. The journal is saved **before** the network call, so a failed sync does not make an old edit look
   newer on the next retry.
3. The remote document is read, then the local store is re-snapshotted. Edits made while the request
   was in flight are part of the merge instead of being overwritten.
4. Per key the newest `updatedAt` wins. Equal timestamps fall back to the lexicographically larger
   `deviceId`, which is stable across devices.
5. On a device's first sync against an existing remote file, remote records win equal timestamps.
   This stops a stale local library from overwriting the established baseline just because cloud
   sync was enabled later on that device.
6. Before applying remote values, each key's current local value is compared with the snapshot used
   for the merge. If the user changed it in the meantime, the key is skipped and the next sync
   reconciles it normally.
7. The merged document is written with `If-Match: <ETag>` (or `If-None-Match: *` when the file did
   not exist). `409`/`412` means another device wrote first; the whole read/merge/apply cycle is
   retried up to three times.

First sync:

- remote missing: local values are uploaded with timestamp `0` and an empty device id, marking them
  as pre-existing rather than freshly edited
- remote present: it is the baseline; local-only keys are added, shared keys prefer remote on ties

## WebDAV contract

- URL may be a folder (`https://host/dav/cloudstream/`) or the JSON file itself
  (`.../cloudstream-sync.json`).
- `GET` reads the document. `404` means no file yet; `204` or a blank body is treated as empty.
- `PUT` replaces the document. Conditional headers:
  - file missing: `If-None-Match: *`
  - file exists with an ETag: `If-Match: <etag>`
  - file exists without an ETag: `If-Match: *`
- `401`/`403` is reported as an authorization failure, not a generic network error.
- Redirects are refused. A followed `PUT` can turn into a `GET` and silently drop the upload, and
  the `Authorization` header must not cross hosts.
- HTML/XML responses (login pages, error pages) are rejected. They are never parsed as an empty file
  and overwritten.
- If the stored document is unreadable, the raw bytes are copied to
  `cloudstream-sync.json.corrupt-<sha256-prefix>` and the next write repairs the main file.
- Basic auth is used when a username or password is configured. The password is encrypted with the
  Android Keystore before it is stored.

## Scheduling

- `CloudSyncScheduler.schedule(context, intervalHours)` enqueues a unique `PeriodicWorkRequest`
  with a connected-network constraint; `0` cancels it.
- The settings screen calls it when the toggle or interval changes.
- `CloudStreamApp.onCreate` re-ensures the work if sync is enabled, covering restored installs and
  cancelled work.
- The worker maps authorization failures to `failure`, transient errors to `retry` (max three
  attempts).

## UI

Settings → Updates → Cloud sync:

- enable/disable
- WebDAV URL, username and password dialog (password field masked, encrypted at rest)
- sync frequency (reuses the backup interval values: 3h to 7d)
- sync now with last-sync time, changed-key count and error state

## Document limits and validation

- `CloudSyncPolicy` validates every key against the sync allowlist and expected value type on both
  the local and remote side before merge/apply, and sanitizes documents before journaling/writing.
- Documents are capped at 8 MiB (enforced from `Content-Length` and by streaming reads with a hard
  cap), with bounded record count, key length, value length and journal entries.
- Local apply commits preferences synchronously (checked `commit()`) before the journal is written,
  and re-reads under the shared local apply lock so edits made while a sync is in flight are not
  overwritten.
- WebDAV writes are capped at the same document limit; corrupt-remote backup is size-checked before
  upload.

## Tests

Pure merge rules, policy/allowlist limits and value encoding:
`app/src/test/java/com/lagradost/cloudstream3/CloudSyncMergeTest.kt`,
`CloudSyncPolicyTest.kt`, `CloudSyncLocalApplyTest.kt`.

Engine behavior with in-memory stores: `CloudSyncEngineTest.kt` covers first sync, second-device
baseline adoption, tombstones, conflict retry, concurrent local edits, malicious remote
sanitization, authorization failures and journal persistence.

WebDAV adapter against a loopback `com.sun.net.httpserver`: `CloudSyncWebDavTest.kt` covers 404,
ETag reads, conditional writes, conflicts, auth, redirect refusal, HTML rejection, corrupt-file
backup, URL forms and Content-Length/streamed size caps.

## Limitations

- Last-writer-wins per key. Devices with badly skewed clocks can pick the older of two edits; the
  edit is not lost silently (the journal keeps it and the next sync pushes it), but convergence can
  take an extra pass.
- The sync file is plaintext JSON on the server. Tokens and passwords are filtered out; library and
  history metadata are not secret, but users should treat the server as trusted storage.
- Only WebDAV is implemented. Google Drive needs an OAuth client and token storage and is a
  separate follow-up.
- Profiles are device-local. Devices that create a different number of profiles keep their data in
  separate account-index namespaces.
