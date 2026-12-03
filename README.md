# xViz — music visualizer for Android

NCS-style circle visualizer with a C++ / OpenGL ES 3 engine, Jetpack Compose UI, MP4 export.

## Build (no local setup)
1. Create a GitHub repo and upload everything in this folder (keep `.github/` and `app/xviz.jks`).
2. Open the **Actions** tab → "Build xViz APK" runs on every push → download the `xViz-apk` artifact → install `xViz.apk`.

## Features
- 6 styles: ring wave, ring bars, ring filled, ring dots, line bars, line wave
- 70+ parameters: radius, amplitude, thickness, bars, mirror, direction, spin, position, scale, bass pulse, base ring,
  sensitivity / smoothing / frequency range / noise floor / contrast / treble boost / sync offset,
  3-colour gradients (solid, 2/3 colour, by amplitude, rainbow), glow (2-level bloom), particles,
  background image (blur, dim, bass zoom/shake), logo (circle crop, border, bass pulse), text, vignette, chromatic aberration, beat flash/shake
- Presets: built-in, save your own, copy/paste as JSON
- Export MP4 (H.264 + AAC) at 720p/1080p/1440p, 30/60 fps, up to 30 Mbps, 16:9 / 9:16 / 1:1 / 4:3 → Movies/xViz

## Layout
- `app/src/main/cpp/engine.cpp` — FFT, analysis, rendering (own radix-2 FFT, no libraries)
- `tools/genparams.py` — single source of truth for parameters; regenerates `params.h` and `Params.kt`
  (to add a setting: add one `p(...)` line, run the script, use `P_<KEY>` in C++)
- `Exporter.kt` — GL → MediaCodec surface → MediaMuxer pipeline
