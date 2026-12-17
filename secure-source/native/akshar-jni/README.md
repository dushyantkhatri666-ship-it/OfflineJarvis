# AksharSTT Android JNI bridge

This bridge uses Cactus Needle 3's official Android ARM64 static library to run the AksharSTT Lite v4 `.cact` model on-device.

- Upstream Android archive: Cactus-Compute/needle3, pinned revision `f84005f8992caf37f17b0d64a4b5b31a84ce0d2a`.
- The archive SHA-256 is checked by `build.sh`.
- JNI bridge is adapted from the Apache-2.0 WM Keyboard Whistle integration.
- The Akshar model itself is downloaded separately at first use; it is not bundled in the APK.
- ARM64 only. Devices without ARM64 use the existing Vosk fallback.

Build with Android NDK r27 or newer:
```sh
ANDROID_NDK_HOME=/path/to/android-ndk secure-source/native/akshar-jni/build.sh
```
