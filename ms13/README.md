# Piksom Mobile ms13 — Scarlet Build 13

Native Android application written in Java. The source belongs to this immutable per-version folder on the `code` branch; `ms11` and `ms12` are retained.

## Main fixes
- Black MIDI input is streamed to a temporary file and memory-mapped instead of copied into the app's Java heap.
- All parsed notes and timing data are stored in memory-mapped 32-byte disk records, merged by track chronologically, and indexed without per-note Java objects.
- Low-heap regression: 700,000 notes parsed and sorted with only 96 MB Java heap.
- Renderer uses a difference-array pixel compositor; every visible note contributes its entire duration and color, even under heavy overlap.
- Piano-roll lanes and white/black key geometry are separated to eliminate overlapping pitch columns.
- Mobile display supports pinch-to-zoom, horizontal panning, full-range view and a redesigned transport.
- 3D view has orbiting camera geometry, separated piano/notes, and back-to-front drawing. The renderer still composites overlaps before projecting them instead of omitting MIDI notes.
- Synth schedules extreme simultaneous events according to the user's maximum polyphony limit, instead of allocating millions of transient audio voices. This does **not** affect visualized notes.
- Error/log output, SoundFont fallback, note-color inheritance, and MIDI velocity exclusion retained.

## Build
Requires JDK 17, Android SDK 35, Gradle 8.9.
```bash
gradle -p ms13 --no-daemon :app:assembleDebug
```
Output: `ms13/app/build/outputs/apk/debug/app-debug.apk` (debug signed).
GitHub Action: `.github/workflows/build-ms13.yml` generates `Piksom-ms13.apk`.

## Notes
The source is not derived from original Build 14. Hardware accelerated 3D/OpenGL and desktop-equivalent MP4/Gervill export remain separate requirements. Actual Tau performance still requires testing with Tau's MIDI file; synthetic benchmarks are not the same.
