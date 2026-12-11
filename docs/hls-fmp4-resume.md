# HLS downloads: fMP4 headers, byte ranges, and resume

This is the contract between `M3u8Helper2.hslLazy` (which reads the media
playlist and produces a download plan) and
`VideoDownloadManager.downloadHLS` (which writes that plan to disk). It covers
the parts that decide whether the resulting file opens in a player and whether
an interrupted download can continue without corrupting the file.

## Container and file extension

A media playlist is one of two layouts:

| Playlist | Segment payload | Output |
| --- | --- | --- |
| Has `#EXT-X-MAP` | fMP4 fragments (`moof`/`mdat`) | `.mp4` |
| No `#EXT-X-MAP` | MPEG-TS packets | `.ts` |

The old writer named every HLS download `.mp4`. An MPEG-TS concatenation is not
an MP4, so the extension is now derived from the layout. `HlsSegmentFormat`
carries it and `LazyHlsDownloadData.segmentFormat()` exposes it.

The fMP4 case needs the map fetched once and written before segment 0; without
`ftyp`/`moov` the fragments are undecodable. `resolveInitialization()` returns
those bytes (or `null` for MPEG-TS), and the writer refuses a fresh fMP4
download whose playlist has no map rather than producing a file no player can
open. When the map is encrypted, it uses the key of the segments that reference
it (even if the key tag follows the map) and the referencing segment's IV.

The map that is written is the one in effect at segment 0, since that is the
only position a single output file has for it. Repeating the same map tag is
fine. A playlist that switches to a different `#EXT-X-MAP` mid-stream is refused
with `UnsupportedOperationException`: the file would need two headers and the
writer can only place one.

Partials written by older builds are named `.mp4` even when they are TS. They
are **not** adopted, because their resume record has no byte length and
appending would splice at an unknown offset. They are also not deleted: the
same path may hold a completed download. They are simply left as orphans; a
new download creates the correctly named file next to them.

## `#EXT-X-BYTERANGE` media segments

Some playlists keep several segments in one resource and address them with
`#EXT-X-BYTERANGE:<length>[@<offset>]`. The parser collects a range per
segment, parallel to `allTsLinks`, and resolves a missing offset to the end of
the previous sub-range of the same URL (RFC 8216 4.4.4.2).

`resolveLink` requests the range with a `Range: bytes=start-end` header and:

- uses a `206` body as-is (trimming only if the server sent extra bytes);
- slices a `200` body itself, because many CDNs ignore `Range`;
- rejects a body whose length is not exactly the requested length.

The same rules apply to `#EXT-X-MAP`'s optional `BYTERANGE` attribute.

`segmentIdentity(index)` returns the URL alone for a whole-resource segment and
`<url>@<offset>:<length>` for a sub-range. Resume keys are hashes of that
identity, so two windows of the same resource never collide.

## `#EXT-X-GAP` segments

A gap segment is listed but has no media (RFC 8216bis 4.4.2.7). It is skipped:
nothing is written, nothing is fetched, and the writer's progress does not
stall. The playlist position it occupies still counts, so the media sequence
used as the default IV of later segments stays aligned with what the packager
encrypted — skipping does not renumber the playlist.

A playlist that consists only of gap segments is refused with
`UnsupportedOperationException`, because there is no media to write.

## Encryption and key rotation

Only whole-segment `AES-128` is supported, but keys may rotate.

- Each `#EXT-X-KEY` tag applies to the segments that follow it until the next
  key tag; `METHOD=NONE` clears it. A playlist with per-segment or per-run keys
  is downloaded with each segment decrypted by its own key.
- `KEYFORMAT="identity"` (or no `KEYFORMAT`) is the only accepted format.
  `SAMPLE-AES`, FairPlay (`com.apple.streamingkeydelivery`), and any other
  method or key format are rejected with `UnsupportedOperationException` while
  parsing. Treating them as whole-segment AES-CBC writes corrupt files.
- Key bytes are fetched lazily when a segment is resolved and cached per URL
  under a mutex, so parallel workers share one request and rotation costs one
  request per distinct key.
- Without an `IV` attribute, the IV is the segment's media sequence number
  (RFC 8216 4.3.2.4), parsed from `#EXT-X-MEDIA-SEQUENCE` (default 0).
  `getDecrypted` keeps its legacy `index + 1` default for plugin callers; the
  internal paths always pass an explicit IV.
- An `IV` must be hexadecimal (an optional `0x` prefix is accepted and the
  value is left-padded to 128 bits). A malformed value fails at the key tag; it
  is never substituted with an ASCII encoding of the text, which would decrypt
  the segment to garbage with no error.

## Resume record

A partial download's position is stored in `DownloadedFileInfo.extraInfo`.
The current form is:

```
v3:<extension>:<segment>:<bytes>:<next-segment-key>
```

- `<extension>` is `ts` or `mp4`, which also tells the writer whether the
  header is already in the file.
- `<segment>` is the count of fragments already written, i.e. the index of the
  next fragment. The init segment advances it to 0 while counting its bytes.
- `<bytes>` is the exact contiguous byte length on disk, header included.
- `<next-segment-key>` is a hash of the next segment's identity: its URL with
  query and fragment stripped, plus `@<offset>:<length>` when the segment is a
  byte-range window. `-` at the end of the playlist.

The older `v2:<extension>:<segment>:<bytes>` form is still parsed so partials
written before the key was added keep working. A record with no version prefix
is rejected: it has no byte length, so there is no safe offset to append at.

The writer persists the mark after every written fragment, because the resume
validator requires the saved length to equal the file length exactly. The mark
is updated as one value (fragment count and byte offset together), so a record
can never point past bytes that were actually written.

On the next run `downloadHLS` accepts a record only when all of these hold:

1. it parses and its values are non-negative;
2. the container it names matches the format the refreshed playlist produced
   (an old `.mp4` record cannot place a resume into a `.ts` file);
3. the segment index is inside the refreshed playlist;
4. the hash of the next segment's identity still matches (for v3; v2 has no key
   and is trusted on the index alone).

If the file length differs from `<bytes>`, or the playlist reordered, the
partial is deleted and the download restarts from zero instead of appending a
different fragment at the old index.

## Known limitations

- `SAMPLE-AES` is decrypted for fMP4 (`cbcs`) streams only. MPEG-TS
  SAMPLE-AES is refused at parse time because it needs NAL/frame-level
  decryption and re-packetization that this pipeline does not implement yet.
  Non-identity `KEYFORMAT`s (DRM) are refused. See `docs/sample-aes-cbcs.md`.
- Low-latency HLS parts are not persisted: `#EXT-X-PART` entries are ignored
  when the completed segment is also listed. The player path still refuses a
  playlist with only parts; the downloader may accept an empty live edge and
  wait for the first completed segment. See `docs/hls-event-recording.md`.
- A playlist with neither `#EXT-X-ENDLIST` nor `#EXT-X-PLAYLIST-TYPE:EVENT`
  is refused by the downloader: writing one sliding snapshot and reporting
  success would silently truncate the stream.
- No local Gradle build was run for this change (project hardware policy).
  Verification is the CI pipeline plus the added unit tests.

## Verification

CI runs, in order:

```
./gradlew :library:checkKotlinAbi
./gradlew :app:testPrereleaseDebugUnitTest :library:jvmTest
./gradlew :app:lintPrereleaseDebug
./gradlew :app:assemblePrereleaseDebug
```

Tests covering this contract:

- `library/src/jvmTest/.../M3u8HelperTest.kt`: fMP4 format detection, init
  segment resolution and byte range (206 honored and 200 sliced), media byte
  ranges over both 206 and 200 responses, rotating keys (explicit IV and media
  sequence), `METHOD=NONE`, non-identity `KEYFORMAT` rejection, MPEG-TS
  `SAMPLE-AES` rejection, cbcs fMP4 decryption (per-sample IVs, constant IV,
  cache, scheme refusal), encrypted map with key-after-map, repeated-map
  acceptance, mid-stream map change rejection, gap skipping without IV drift,
  gap-only rejection, segment identity with and without a range, malformed IV
  rejection, short hex IV left-padding, low-latency part handling, and the
  EVENT feed classification/append verifier.
- `app/src/test/.../HlsResumeRecordTest.kt`: v2/v3 parsing, negative and
  malformed input, URL key normalization, resume matching and invalidation
  including a changed byte-range window, and write-mark/reset sequencing.

All new library declarations (`HlsSegmentFormat`, `ByteRange`,
`InitializationSegment`, `segmentFormat()`, `initializationSegment()`,
`segmentIdentity()`, `resolveInitialization()`) are `@InternalAPI`, which the
ABI validator excludes, so the plugin SDK dump is unchanged.
