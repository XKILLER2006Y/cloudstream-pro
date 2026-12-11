# Recording EVENT and live-edge HLS playlists

A media playlist is not necessarily the whole stream. Before this change the
downloader parsed one snapshot, wrote its listed segments, and reported
success, even when the playlist was still growing (an event) or sliding (a
live window). The result was a file that looked complete and was silently
truncated.

The parser and the recorder now agree on three feed shapes, decided from tags
the parser reports:

| Snapshot | Classification | Recorder behavior |
| --- | --- | --- |
| `#EXT-X-ENDLIST` present | `FINAL` | Download once, finish |
| `#EXT-X-PLAYLIST-TYPE:VOD` | `FINAL` | Download once, finish (RFC 8216 4.3.3.4: a VOD playlist cannot change) |
| `#EXT-X-PLAYLIST-TYPE:EVENT` | `APPEND_ONLY` | Poll, append new segments, finish when `#EXT-X-ENDLIST` appears |
| anything else | `LIVE` | Refused with an explicit error |

## Why pure live is refused

A sliding window removes segments from the front as it advances. Recording it
requires a policy for the first segments that may already be gone and for how
a recording ends; without one, a one-shot snapshot is indistinguishable from a
successful full download. The downloader refuses instead of producing a file
that claims to be complete. Event streams (the common "watch later" case) do
not slide, so they can be recorded safely.

## Refresh loop

- The recorder polls `#EXT-X-TARGETDURATION` seconds after each fetch, clamped
  to 1-30 seconds. A playlist without the tag falls back to 6 seconds.
- Each refreshed snapshot is verified to be an append-only extension of the
  previous one: same container format, same `#EXT-X-MAP`, no lost segments,
  and every previously listed segment still at its old position with the same
  identity (URL plus byte range).
- A violation means the server rewrote history. The recording fails with the
  partial file kept and a resume point, because appending the new snapshot
  would splice two versions of the stream.
- Appended segments extend the resume-key list, so the persisted record keeps
  naming the segment after the last written one.
- Ten consecutive refresh failures (about a minute of outage) fail the
  recording. A shorter blip is retried on the next poll.

## Live edge with no completed segment

A low-latency playlist can list `#EXT-X-PART` entries before any full segment
exists. For the recorder (`hslLazyForRecording`), the parser returns an empty
but waitable snapshot that already carries the `#EXT-X-MAP` header, so an fMP4
file starts with the initialization section instead of the first fragment. The
player path (`hslLazy`) keeps refusing part-only playlists, because it has
nothing to render. Both share one parser; only the recorder entry point opts
into the empty edge.

## Resume behavior

An EVENT playlist only appends, so a segment's index is stable for the life
of the recording. The v3 resume record (container, segment index, byte
length, hash of the next segment's identity) stays valid across refreshes.
The player-facing contract is unchanged; see `docs/hls-fmp4-resume.md`.

## Stop behavior

Stopping an unfinished event (or losing the file) keeps the existing download
semantics: the partial is deleted. Finalize-on-stop for a recording in
progress is not implemented yet. A completed event ends by itself when the
server appends `#EXT-X-ENDLIST`, and is kept like any finished download.

## Not implemented yet

- Persisting low-latency parts that have not yet been folded into a full
  segment (`#EXT-X-PART` before `#EXTINF`).
- Recording a sliding live window (needs a start/stop policy).
- `SAMPLE-AES` (sample-level encryption; refused, not decrypted).

## Verification

Library tests cover the classification, poll delay bounds, the waitable empty
edge with its map, and the append verifier (growth accepted; rewritten
segment, lost segment, and changed map rejected). The recorder itself needs an
Android `Context` and is verified by CI compilation plus manual testing.
