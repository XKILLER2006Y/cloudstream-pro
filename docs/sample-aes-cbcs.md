# SAMPLE-AES decryption (`cbcs` fMP4)

`#EXT-X-KEY:METHOD=SAMPLE-AES` encrypts media samples, not whole segments.
RFC 8216 4.3.2.4 pins fMP4 HLS to the `cbcs` scheme of ISO/IEC 23001-7 and
defers MPEG-TS to Apple's separate sample-encryption format.

## Scope

| Container | State |
| --- | --- |
| fMP4, `cbcs`, identity key | Decrypted per segment |
| MPEG-TS, `SAMPLE-AES` | Refused at parse time (see below) |
| Any DRM `KEYFORMAT` (FairPlay, Widevine, ...) | Refused at parse time |

The MPEG-TS variant is a different byte layout (NAL-unit and ADTS-frame
protection with start-code emulation prevention, plus TS re-packetization).
Writing decrypted bytes back into the same TS packets only works if EPB is
re-applied, which can change packet payload lengths, so it needs a full
re-muxer rather than the in-place path fMP4 allows. Until that exists, a TS
playlist with SAMPLE-AES fails before a file is created instead of writing
encrypted data and reporting success.

## How the fMP4 path works

1. The playlist parser accepts identity SAMPLE-AES keys and records the flag
   on the key spec. Once the container is known, a TS playlist is refused; an
   fMP4 playlist proceeds.
2. `#EXT-X-MAP` initialization sections under SAMPLE-AES are plain (RFC 8216
   4.3.2.5 only requires the IV attribute for AES-128 maps), so they are
   written verbatim and cached once per download.
3. Each fragment is decrypted in `Fmp4Cbcs`:
   - `moov/trak/mdia/minf/stbl/stsd` → `encv`/`enca` → `sinf` gives `schm`
     (must be `cbcs`) and `tenc` (per-sample IV size, constant IV, and the
     crypt/skip pattern; `tkhd` supplies the track id).
   - `moof/traf`: `tfhd` gives the base offset, `trun` gives sample sizes and
     the data offset, `senc` gives per-sample IVs and subsample maps.
   - Each protected run of `crypt` 16-byte blocks is decrypted with AES-CBC
     (no padding) using the sample IV; CBC restarts at the start of every
     protected run, and a trailing partial block stays clear. An 8-byte
     per-sample IV is zero-padded to 128 bits.
4. Decryption is length-preserving, so the fragment bytes are replaced in
   place and the existing writer, resume keys, and byte-range handling are
   unchanged.

## Refusals (all explicit, no partial files)

- `tenc` per-sample IV size other than 0, 8, or 16.
- `senc` missing while per-sample IVs are declared.
- A fragment with more than one `trun`, or sample sizes whose subsample maps
  do not add up.
- A protected track with no matching track fragment.

## Verification

`library/src/jvmTest/.../M3u8HelperTest.kt` builds synthetic `moov` and
`moof` boxes, encrypts real sample bytes with the cbcs pattern, and asserts
that `resolveLink` returns the original plaintext. Covered: per-sample IVs
with subsample maps, constant IV with no `senc`, init-section caching, and a
non-`cbcs` scheme refusal. The MPEG-TS refusal is covered by the existing
SAMPLE-AES test.
