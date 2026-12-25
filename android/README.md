# Android app (trial)

Works on its own, with no server: tasks are kept on the phone and nothing leaves it.
There is no syncing and there are no notifications yet.

- `core/`: the task rules, dates and wording, in plain Kotlin. The same as the server's, and tested
  against the same cases in `server/tests/fixtures`.
- `app/`: storage (SQLite) and screens (Jetpack Compose).

## Building

Needs JDK 21, Gradle 9.6 or later, and the Android SDK (`ANDROID_HOME`).

```
gradle :core:test
gradle :app:assembleDebug
gradle :app:assembleRelease -PsigningFile=/path/to/signing.properties
```

`signing.properties` has `storeFile`, `storePassword`, `keyAlias` and `keyPassword`. Keep it and the key
out of the repository. An update only installs over an older version if it is signed with the same
key, and has a higher `versionCode` in `app/build.gradle.kts`.
