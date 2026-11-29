# Piksom Mobile — ms11
Native Java Android app for Scarlet Build 11. This is an original mobile player UI and MIDI engine; it does not wrap the desktop JAR in a browser.

## Features
- Open Standard MIDI Files (.mid, .midi) with the Android system file picker.
- Falling-note piano roll, accurately positioned white and black keys, track colors, darkened short notes, and held-key colors.
- Optional perspective ("3D") view with yaw / pitch / depth controls.
- Piksom sample-based sound engine using a bundled General MIDI SoundFont on CI builds, with a polyphonic synthesized fallback.
- Velocity exclusion applies to audio but all notes stay visualized; playback speed, volume, falling time, pitch ranges, polyphony, seek, touch-friendly controls.
- Press-and-hold Pause: one-second grace period, ring progress and square icon from second 1, auto stop/rewind at three seconds.
- Light and dark palettes, PNG frame export, WAV audio export.
- **Not yet at feature parity with desktop:** full audio-synced MP4 export, the Java Gervill engine (not available as an Android API), and proven Tau performance. The UI retains visual notes instead of skipping them.

## Build
Run Gradle on a machine with Android SDK 35 and JDK 17:
```sh
cd ms11
gradle :app:assembleDebug
```
The debug APK is `app/build/outputs/apk/debug/app-debug.apk`. It is automatically signed with Android's debug key and can be installed after enabling installs from the chosen source.

GitHub Actions' `build-ms11.yml` also builds the APK. Version folders are never overwritten. The download-page branch is not modified.
