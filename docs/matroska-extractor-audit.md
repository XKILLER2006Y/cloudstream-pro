# Matroska extractor audit

`UpdatedMatroskaExtractor.kt` is 3,094 lines that occupy the
`androidx.media3.extractor.mkv` package and shadow Media3's own
`MatroskaExtractor`. This records why it exists, what it holds that upstream
does not, and what it costs - so the next person to look at it does not have to
re-derive any of it.

## Verdict

**Keep.** It carries a container-parsing feature upstream cannot express without
a full copy. The alternative - subclassing - is closed off by Media3's own
visibility choices, not by anything in this repo.

## What the fork exists for

It was added in `d7355c477` (2025-03-11, "Added ID_SEEK_HEAD parsing for MKV
container", #1604) and extended in `d92fbd3f9` (2025-03-27, "MKV Handle any
recursive query"). The remaining reason is **not** the one the old comment in
`LibAssHelper.kt` named.

Formerly it was described as "end-of-file SeekHead/Cues HTTP seeking". That
specific capability has since **arrived upstream**: `MatroskaExtractor.java`
1.9.3 parses `ID_SEEK_HEAD`, records `cuesContentPosition` from a Seek entry
whose target is `ID_CUES`, and seeks to it before the first cluster
(lines 807-810, 859-865 of the 1.9.3 source).

What upstream never does is **follow SeekHead chains**, which is what the fork
adds and why it still matters.

## Deltas against upstream 1.9.3

Measured against
`libraries/extractor/src/main/java/androidx/media3/extractor/mkv/MatroskaExtractor.java`
at tag `1.9.3`.

| Delta | Upstream 1.9.3 | Fork |
|---|---|---|
| Recursive SeekHead traversal | absent: `pendingSeekHeads`, `visitedSeekHeads`, `seekForSeekContent` all **0 hits** | `visitedSeekHeads: HashSet<Long>` + `pendingSeekHeads: ArrayList<Long>`; on `ID_SEGMENT` end with pending heads, seeks again instead of declaring `Unseekable` |
| End-of-segment decision | sends `Unseekable(durationUs)` as soon as a cluster starts without a known Cues position | defers `Unseekable` while unvisited SeekHeads remain |
| Attachments for libass fonts | `ID_ATTACHMENTS` is not in `getElementType` - ignored | parses `ID_ATTACHMENTS` / `ID_ATTACHED_FILE` / `ID_FILE_NAME` / `ID_FILE_MIME_TYPE` / `ID_FILE_DATA`, feeding embedded fonts to `AssHandler` |
| `AssHandler` hooks | no equivalent | three call sites (dialogue, video size, fonts) |

Upstream also has `FLAG_DISABLE_SEEK_FOR_CUES` and `FLAG_EMIT_RAW_SUBTITLE_DATA`;
those are not fork-specific.

## Why a subclass cannot do this

`io.github.peerless2012.ass.media.extractor.AssMatroskaExtractor` (shipped by
the `ass-media` 0.5.1 dependency already in the build) **does** extend upstream
`MatroskaExtractor` and handles `AssHandler` - but only that. It overrides six
element callbacks and reflects into private fields.

It cannot add the SeekHead traversal, and neither can anything else:

- `MatroskaExtractor.read(ExtractorInput, PositionHolder)` is **`public final`**
  (line 621). The extraction loop cannot be intercepted by a subclass.
- `seekForCues`, `cuesContentPosition`, `seekForCuesEnabled` and
  `maybeSeekForCues` are **private**. The seek decision cannot be reached or
  replaced.

The traversal has to run *inside* the loop, between `reader.read()` calls, with
access to that state. Copying the class is the only mechanism Media3 leaves open.

## Drift

The port was last rebased onto upstream in `ea4ef5c2f` (2026-02-17, "Update
media3 to 1.9.2"). Between 1.9.2 and 1.9.3,
`MatroskaExtractor.java` is **byte-identical** - SHA256
`92aa854939398659...`, 124,423 characters at both tags. So the port is
currently **zero commits behind**.

The cost is the next bump. `gradle/libs.versions.toml` pins `media3 = "1.9.3"`.
When that moves, `MatroskaExtractor.java` must be diffed against the port and
any upstream change in the parsing loop, codec table, or element handling
carried across. Nothing automated catches a miss - this is the one file where a
clean compile and 901 passing tests prove nothing about correctness.

### Re-port procedure on a media3 bump

1. Fetch `MatroskaExtractor.java` at the new tag:
   `gh api 'repos/androidx/media/contents/libraries/extractor/src/main/java/androidx/media3/extractor/mkv/MatroskaExtractor.java?ref=<tag>' --jq .content`
2. Diff it against the previous tag. If unchanged, the port needs no work.
3. If changed, apply each hunk to `UpdatedMatroskaExtractor.kt` while keeping
   the four deltas above intact.
4. Verify on a device: MKV with Cues at end-of-file over HTTP, seeking forward
   and back; MKV with embedded ASS and attached fonts.

## Not verified here

Subtitle rendering and seek behaviour are **not** covered by CI. `app:test*`
and `library:jvmTest` run on the JVM and never construct this extractor against
real media. Any change to this file needs playback testing on a device.

## Disposition of the duplicate-path branch

`LibAssHelper.wrapExtractorsFactory` keeps two branches: `UpdatedMatroskaExtractor`
(rebuild the fork) and `MatroskaExtractor` (rebuild as `AssMatroskaExtractor`).
Both are live and correct. The second covers extractor instances that are not
the fork; it is not a fallback for a broken fork, and it cannot replace the
first.
