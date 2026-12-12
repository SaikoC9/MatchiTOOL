# Build

## Requirements

- JDK 17, Android SDK 34, Android Studio (or the Gradle wrapper)
- Gradle 8.14.8 (wrapper), Android Gradle Plugin 8.7.3, Kotlin 2.0.21
- Node.js, only when you edit `app/src/main/web-src/`

## Commands

```sh
./gradlew :app:assembleDebug     # app/build/outputs/apk/debug/app-debug.apk
./gradlew :app:assembleRelease   # app/build/outputs/apk/release/app-release.apk
```

Or open the folder in Android Studio and press Run.

The release APK is shrunk with R8 (`app/proguard-rules.pro`). If it misbehaves, set `isMinifyEnabled` and `isShrinkResources` to false in `app/build.gradle.kts`.

## Web page

The console page is `app/src/main/assets/web/index.html`. Its big scripts live in `app/src/main/web-src/` and are copied in by:

```sh
node scripts/build-web.js
```

Edit `web-src/`, then run it. See [`WEB_SOURCE.md`](WEB_SOURCE.md).

## Version

Set it only in `version.properties`, run `node scripts/build-web.js`, and add a `CHANGELOG.md` entry.

## CI

`build.yml` builds the debug and release APK on every push. `release.yml` publishes the APK ([`OTA_RELEASES.md`](OTA_RELEASES.md)).

## Bundled binaries

See [`BUILD_BINARIES.md`](BUILD_BINARIES.md) and [`BINARIES.md`](BINARIES.md).
