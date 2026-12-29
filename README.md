<img src="app/src/main/res/drawable-nodpi/emblem.webp" alt="AntiKiller" width="128">

# AntiKiller

[Русская версия](README.ru.md)

AntiKiller is an Android app for phones whose firmware kills background apps. It works on the phone
itself, without a computer and without root: the app connects to the phone's own wireless debugging
and runs commands as the `shell` user.

The APK is on the [Releases](https://github.com/wolk-tambowskij/antikiller/releases) page. The real phone in the table is a
RugOne Xever 7 Pro with Android 16.

| Part | What it does | Status |
|---|---|---|
| Connection | Wireless debugging with a one-time code, ADB over TCP, Shizuku, root; command journal | Ready, checked on a real phone |
| Secret codes | Finds dialer codes such as `*#*#1234#*#*` in system apps, explains them, opens their screens or runs them through the Phone app | Ready, checked on a real phone |
| Killers | Finds and reversibly disables firmware components that kill background apps, resets the hidden process limit | Ready, checked on a real phone |
| Exception lists | Edits battery and vendor exception lists, saves them to a file and restores them, produces a firmware report | Ready, checked on a real phone, except for the Xiaomi lists |

- Android 8.0 and newer, any manufacturer. Interface in English and Russian.
- No analytics, no ads, no servers. The app talks only to `127.0.0.1`.
- Nothing is changed without a tap by the owner. The only exception is restoring the connection, and
  only if you allowed it while pairing.

## Documentation

- [User guide](docs/user-guide.md): installing, pairing, what to do when something fails
- [Architecture](docs/architecture.md): modules, connection methods, command queue, pairing key
- [Building](docs/building.md): local build, GitHub Actions, signing key
- [Testing](docs/testing.md): what is checked automatically and what needs a phone
- [Privacy and safety](docs/privacy-and-safety.md): permissions, data, limits the app sets for itself

## Third-party code

Secret codes are found with [smali/dexlib2](https://github.com/google/smali) and
[ARSCLib](https://github.com/REAndroid/ARSCLib).

The mDNS search and the idea of typing the pairing code in a notification reply come from
[Shizuku](https://github.com/RikkaApps/Shizuku), Apache License 2.0. See [NOTICE](NOTICE) and
[licenses](licenses).
