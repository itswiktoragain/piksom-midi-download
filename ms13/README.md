# Piksom Mobile — ms12

Mobile Scarlet Build 12. Native Java Android player, independently versioned from desktop `ds12` and the previous mobile `ms11`.

## Crash hardening
- Native UI starts first. Large SoundFont parsing runs only after a MIDI file has loaded, off the UI thread, not during Activity creation.
- The SoundFont loader falls back safely to synthesized audio on errors and preserves playback position if the sampled engine becomes available later.
- The piano roll uses Android's default layer handling instead of forcing a separate full-screen hardware layer, reducing GPU memory pressure on mobile devices.

## Existing player features
- Open MIDI files, piano-roll and accurately aligned keys; all visualized notes contribute.
- Darkened short notes, note-colored pressed keys, 88/128 pitch ranges.
- Piksom sampled synthesizer (TimGM6mb SoundFont bundled by CI) with multi-harmonic fallback.
- Touch playback and hold-to-stop, velocity exclusion for audio, speed, volume, voice limits.
- Optional perspective view, PNG frame and WAV export.

## Current limitations
- No MP4 export or Gervill Java Sound engine on Android. The perspective view is not yet a full orbiting legacy 3D geometry renderer; that still needs separate work.
- Device-specific crash reproduction requires logcat from the affected device if emulator launch passes.

## Build
Requirements: JDK 17, Android SDK 35 and Gradle 8.9.

```bash
gradle -p ms12 --no-daemon :app:assembleDebug
```

Output: `ms12/app/build/outputs/apk/debug/app-debug.apk` (automatically signed debug APK). On the `code` branch, GitHub Actions' `build-ms12.yml` workflow produces `Piksom-ms12.apk` and archives it as a downloadable artifact.

Version names always use `m` (mobile), `s` (Scarlet), and the whole-number build count.
