# Direct downloads: resume identity

A direct download is one HTTP resource fetched with `Range` requests, unlike
HLS which downloads many segments. Its resume point is the file's byte length,
which is correct only when the bytes already on disk belong to the resource the
server is serving now. A partial started before a source regenerated its file,
or a CDN that swapped encodes at the same URL, used to resume at that offset and
append a different byte stream. The result opened partially or not at all.

The identity is now persisted next to the download and checked before any byte
is appended.

## Record

Stored in `DownloadedFileInfo.extraInfo`:

```
d1:<content-length|->:<validator|->
```

- `<content-length>` is the length the server reported when the download
  started, or `-` when the server did not report one.
- `<validator>` is a 64-bit FNV-1a hash of the `ETag` (the weak `W/` prefix is
  not part of the value), falling back to `Last-Modified`. `-` when the server
  sent neither.

The byte offset is deliberately not stored: the file length already is the
resume point, and a process killed between writes leaves a length that is still
safe to append at.

## Validation

Before any byte is appended, `streamLazy` HEADs the resource and computes the
current length and validator. `isDirectResumeValid` then decides:

| Stored record | Server now | Resume |
| --- | --- | --- |
| none (legacy partial) | anything | by file length, as before |
| length only | same length | allowed |
| length only | different length | restart at zero |
| validator | same validator | allowed |
| validator | different validator | restart at zero |
| validator | no validator | restart at zero |
| no validator | any validator | by length |

The last row is intentional. Losing a validator removes the only proof of
identity, and two encodes can share a byte count; a restart is the safe answer.

A mismatch sets `isResumed = false` in `LazyStreamDownloadData`; `downloadThing`
already deletes the file and reopens it at zero on that signal, so the restart
needs no new control flow.

## Boundary

The identity is checked once, at the HEAD before the download starts. A
resource that changes *during* a download is not re-validated per chunk: a
range request that comes back `200` instead of `206` makes that chunk fail, and
the download fails loudly rather than splicing. Mid-download restart would need
`If-Range` plus a coordinated reset of every worker; it is not implemented here.

## Tests

`app/src/test/.../DirectResumeRecordTest.kt` covers:

- parsing the `d1` form, missing length, missing validator, malformed values,
  and the legacy no-record case;
- every row of the table above;
- ETag preference over `Last-Modified`, weak-prefix normalization, and the
  absent-header case.

## Verification

CI runs the same gate as every other change: `:library:checkKotlinAbi`,
`:app:testPrereleaseDebugUnitTest`, `:library:jvmTest`, Android Lint, and the
prerelease assemble. No library declaration changed.
