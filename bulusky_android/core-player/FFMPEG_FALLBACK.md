# FFmpeg fallback — audit, plumbing, and self-build gates

Status: **preparation only. No FFmpeg decoder is bundled, claimed, or
faked.** Do not describe Bulusky Android as having FFmpeg decoding
until every gate in §5 passes on a real device.

## 1. Audit of core-player as staged

| Item | Finding |
|---|---|
| Dependencies (`core-player/build.gradle.kts`) | Media3 1.5.0: `media3-exoplayer`, `-common`, `-exoplayer-hls`, `-exoplayer-dash`, `-exoplayer-rtsp`, `-ui`, `-datasource-okhttp`; OkHttp 4.12.0. **No `media3-exoplayer-ffmpeg` / `media3-decoder-ffmpeg`, no native `.so` in the staged tree.** |
| Renderers factory | `Media3PlayerAdapter.renderersFactory()` uses `DefaultRenderersFactory` with `setEnableDecoderFallback(true)` and extension-renderer mode ON (PREFER when soft-preferred). `DefaultRenderersFactory` loads extension renderers reflectively, so a future FFmpeg extension on the classpath is picked up without factory rewiring. |
| Soft fallback today | Platform codecs only: the `MediaCodecSelector` reorders `c2.android.*` / `omx.google.*` (and any platform codec whose name contains `ffmpeg`) first in soft mode. Smart decode mode retries once per URL in soft mode on a decoder error and remembers it per channel after successful start. |
| Preference storage | `bulusky_decode` SharedPreferences (`pref_decode_mode` = smart/hardware/software; `pref_hw_decoder` in `bulusky_compat`). No renderer-level preference existed before this batch. |

## 2. Plumbing added in this batch (no decoder)

`src/main/kotlin/com/bulusky/tv/player/RendererPreference.kt`:

- `RendererPreference`: `AUTO` (default, identical to previous
  behaviour), `HARDWARE` (extension renderers OFF), `SOFTWARE_PLATFORM`
  (extension PREFER + platform software codecs first),
  `FFMPEG_EXTENSION` (extension PREFER).
- Stored as `pref_renderer` in the existing `bulusky_decode` prefs;
  old installs have no key and get `AUTO`. No settings UI is added in
  this batch, so nothing user-visible promises FFmpeg.
- `RendererPreferenceStore.isFfmpegExtensionPresent()` probes the
  classpath reflectively for
  `androidx.media3.decoder.ffmpeg.FfmpegAudioRenderer` — the same
  reflective route `DefaultRenderersFactory` uses. When the extension
  is absent (current state), `FFMPEG_EXTENSION` falls back to the
  AUTO extension mode and `Media3PlayerAdapter.setRendererPreference()`
  returns `false` (preference persisted, not active). Nothing reports
  a missing decoder as enabled.

### Hard limitation to keep honest

Upstream Media3's FFmpeg extension provides **audio decoding only**
(`FfmpegAudioRenderer`); there is no upstream FFmpeg *video* renderer.
Video soft-decode fallback therefore remains platform
`c2.android`/`omx.google` ordering (and, separately, the planned
libmpv route on desktop). Any future "FFmpeg video" claim requires a
different, separately audited component — do not relabel the audio
extension as video support. Likewise, decoding E-AC-3/DTS in software
is not Dolby Atmos passthrough; track labels must keep coming from
real stream metadata only.

## 3. Self-build requirements (when this is actually built)

Build FFmpeg ourselves from pinned upstream source. **Never** reuse
old/third-party prebuilt `.so` files (including any 32-bit binaries
from reference apps), and never take a GPL-configured package.

- License configuration: LGPL only —
  `--disable-gpl --disable-nonfree`, no GPL components
  (no libx264/libx265, no `--enable-gpl` dependencies). Ship the
  LGPL-2.1+ license text, FFmpeg copyright notices, the exact
  configure line, and a source offer / corresponding-source archive
  for the shipped binaries; keep the libraries dynamically linked and
  replaceable (relinkability) as LGPL requires. Add the attribution
  to the in-app About / 数据来源与鸣谢 page in the same release.
- Minimal decoder set, explicitly enabled (disable everything else):
  audio decoders actually needed for NAS/live fallback, e.g.
  `aac, mp3, ac3, eac3, dca, flac, vorbis, opus, pcm_*` — final list
  decided from real failing samples, not copied wholesale. Check
  patent/licensing exposure per codec before enabling; enabling a
  decoder is a licensing decision, not just a build flag.
- No encoders, no muxers, no filters beyond what the Media3
  extension needs, no network protocols (Media3 data sources own
  I/O; FFmpeg must not become a second network stack that bypasses
  credential/origin rules).
- ABIs must match the app splits: `armeabi-v7a`, `arm64-v8a`, `x86`,
  `x86_64`; 16 KB page-size alignment for arm64; pinned NDK and
  FFmpeg versions recorded in the build script; reproducible script
  committed in-repo (not a one-off local build), with the resulting
  `.so` sizes reported per ABI before merging (APK size gate).
- Integrate through the Media3 `decoder-ffmpeg` module built against
  those self-built libraries; do not vendor a forked renderer
  without re-auditing its license and diff.

## 4. Behaviour once bundled

- `AUTO` stays the default: extension participates (ON), hardware
  first; decoder-error smart retry escalates to soft/PREFER once per
  URL as today.
- Track selection must keep listing every real audio/subtitle track;
  the FFmpeg renderer only changes which decoder can open a track,
  never hides or merges tracks.
- NAS scan/cache/poster paths are untouched by renderer choice;
  playback failure must never clear library cache or mount records.

## 5. Acceptance gates before claiming support

1. License pack in repo + in-app attribution; configure line proves
   `--disable-gpl --disable-nonfree`; no GPL `.so` in any APK.
2. Per-ABI APK size delta reported; 16 KB alignment verified.
3. Real-device playback of samples that fail today (e.g. AC-3 /
   E-AC-3 / DTS audio in MKV from a mounted NAS): before = no audio /
   decoder error, after = audible, with seek and track switching.
4. No regression: hardware decode still first in AUTO, live HLS/TS
   unaffected, dropped-frame/bitrate stats still real.
5. `isFfmpegExtensionPresent()` returns true in the shipped build;
   settings copy (if a UI toggle is added later) only then may name
   FFmpeg.

Until then: **FFmpeg fallback = preference plumbing + this document,
nothing more.**
