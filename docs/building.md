# Building

## Requirements

JDK 17 or newer and the Android SDK with platform 36. Gradle is downloaded by the wrapper.

```
./gradlew testDebugUnitTest :analyzer:test lintDebug assembleDebug
```

`assembleRelease` makes the build that is published. It differs from the debug one in a single thing: it cannot be debugged.
The code is not shrunk or renamed. `-PtestBuildType=release` makes the instrumented tests run against it.

Without the variables below the APK is signed with the local debug key. It does not install over the
builds from GitHub Actions.

## Signing key

| Variable | Meaning |
|---|---|
| `ANTIKILLER_KEYSTORE_FILE` | Path to the keystore |
| `ANTIKILLER_KEYSTORE_PASSWORD` | Password of the keystore and of the key |
| `ANTIKILLER_KEY_ALIAS` | Key alias, `antikiller` by default |
| `ANTIKILLER_VERSION_CODE` | Version code, 1 to 100 for local builds |

In GitHub Actions the key comes from two repository secrets:

| Secret | Value |
|---|---|
| `ANTIKILLER_KEYSTORE_BASE64` | The PKCS#12 keystore encoded in Base64 |
| `ANTIKILLER_KEYSTORE_PASSWORD` | Its password |

Keep a copy of the keystore outside GitHub: secrets cannot be read back. If the key is lost, new
builds will not install over the old ones, and reinstalling deletes the pairing key.

A new key is created like this:

```
keytool -genkeypair -storetype PKCS12 -keystore antikiller.p12 -alias antikiller \
  -keyalg RSA -keysize 4096 -validity 36500 -dname "CN=AntiKiller"
base64 -w0 antikiller.p12
```

## GitHub Actions

The **Сборка** workflow (`.github/workflows/build.yml`) starts only by hand: Actions → Сборка → Run
workflow. Pushes do not start it.

1. **Тесты и APK**: unit tests, lint, the release APK, and `ci/check-apk.sh`. The version code is 100 plus the
   run number, so numbers up to 100 are free for local builds. Without the signing secrets the job stops.
2. **Android API …**: the same APK on emulators with Android 8, 10, 11, 13 and 16. Gradle does not run
   there. The checkbox in the start form turns this part off.
3. **Черновик выпуска**: only with the **Подготовить выпуск** checkbox and only if all emulators passed. It creates a draft on the
   Releases page with the APK and the text from `.github/release-notes.md`. Nobody but the owner sees a draft; to publish
   it, open it and press **Publish release**.

`ci/check-apk.sh` checks the signature, that the APK cannot be debugged, the 16 KB alignment of native libraries, and that no foreign
APK or key got into the build. The app has no native code of its own; the only library,
`libandroidx.graphics.path.so`, comes with Jetpack Compose.

## Dependencies

Versions are in `gradle/libs.versions.toml`, checksums in `gradle/verification-metadata.xml`. After
changing a version, update the checksums:

```
./gradlew --write-verification-metadata sha256 help testDebugUnitTest :analyzer:test lintDebug :app:assembleDebug :app:assembleRelease :app:assembleReleaseAndroidTest -PtestBuildType=release --rerun-tasks --no-build-cache
```

The last two options matter: without them Gradle skips finished tasks and misses their dependencies.
Gradle also leaves out some parent POMs, and then a build with an empty cache fails, which is exactly
what GitHub Actions does. `tools/complete_checksums.py` adds them; the commands are at the top of the
script. The file covers building on Linux; macOS and Windows need the checksum of their own `aapt2`.

JitPack is allowed for a single library, `com.github.Flyfish233:spake2-java`. Kadb needs it for
pairing, and it is not published on Maven Central.
