# Android app (trial)

Works on its own, with no server: tasks are kept on the phone and nothing leaves it.
There is no syncing yet.

- `core/`: the task rules, dates and wording, in plain Kotlin. The same as the server's, and tested
  against the same cases in `server/tests/fixtures`.
- `app/`: storage (SQLite), notifications and screens (Jetpack Compose).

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

## Notifications

`core/.../Reminders.kt` says when they come, with the rules for each kind of task at the top. There are two
groups: nudges, and today's list, which stays from the morning until everything is done and comes back if
it is swiped away. They use Android's exact alarms, through the `USE_EXACT_ALARM` permission. Google Play
limits that to certain kinds of app, so check its policy before publishing there.
