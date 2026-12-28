# Architecture

## Modules

| Module | Contents |
|---|---|
| `:adb` | Connection methods, command queue, journal, pairing key. No text for the owner |
| `:app` | Compose interface, services, strings in two languages, data files in `assets` |
| `:analyzer` | Planned for stage 2: APK analysis on a plain JVM |

Inside `:adb` only the `platform` package uses the Android SDK. Everything else is plain Kotlin and is
tested without a phone.

## Running commands

`ShellExecutor` is the only way to run a command. The rest of the app does not know how it is
connected.

- A command is created with `ShellCommand.read` or `ShellCommand.change`. The difference decides what
  happens when the connection breaks.
- `QueuedShellExecutor` runs one command at a time, with a timeout, and writes every command to the
  journal.
- After a break a reading command is repeated once on a new connection. A changing command is never
  repeated: the exception has `outcomeUnknown = true`, and the caller must read the actual state first.
- Before a changing command an idle connection is probed with `true`, so that a dead connection is
  noticed before the command is sent, not after.
- `stream` delivers output line by line without keeping it, for `dumpsys` output of several megabytes.
- Output is collected as bytes and decoded at the end. `Kadb.shell()` is not used because it decodes
  every packet separately and breaks letters that are split between packets.
- An exit code is not proof of success. After every change the code reads the actual state.

Package names go into commands only as `PackageName`, which checks them against Android's own rule.
Other values go through `shellQuote`.

## Connection methods

`ConnectionManager` tries the methods in this order, or uses the one chosen by the owner. A method
counts as connected only after `id -u` returns `2000` or `0`.

1. `WirelessMethod`: Android 11 and newer, TLS connection to adbd on `127.0.0.1`.
2. `TcpMethod`: adbd on `127.0.0.1:5555`.
3. `ShizukuMethod`: commands run in a Shizuku user service, `ShellUserService`.
4. `RootMethod`: `su -c` for every command.

`WirelessConnector` holds the reconnection algorithm:

1. Check that the phone is paired and Wi-Fi is connected.
2. If wireless debugging is off, write `adb_wifi_enabled = 1` and read it back. If Android resets it to
   `0`, the network is not trusted yet.
3. Wait for `_adb-tls-connect._tcp` in mDNS. Only a service whose address belongs to this phone is
   accepted. A stale port is skipped.
4. Connect with the saved key.

## Pairing key

The private key is in the app's private directory and is excluded from backup and device transfer.

Kadb silently creates a new key when the key file is missing or empty, even with
`autoHealInvalidPrivateKey = false`. The phone does not know a new key, so the pairing would be lost
without any explanation. `StrictKeyStore` keeps a “paired” mark next to the key: while it is there, a
missing, empty or damaged key is an error. A new key is created only after the owner chooses **Forget
the pairing**.

## Restoring the connection after a restart

`BootReceiver` schedules `RestoreJobService`, a job that requires a Wi-Fi network. Android starts it
when Wi-Fi appears, which is usually later than the end of booting. Nothing is scheduled unless the
owner allowed it.

While the app is open, a network callback reconnects when Wi-Fi returns.

## Firmware-specific data

Everything about a particular firmware is in JSON files in `app/src/main/assets`, not in code. Texts
in these files exist in both languages, and a unit test checks that.

| File | Contents |
|---|---|
| `firmware_hints.json` | Advice for firmware that restricts the shell user |

## Launcher icon

The icon always keeps the outline of the artwork. `@mipmap/ic_launcher` is a plain transparent bitmap
per density, and there is deliberately no `<adaptive-icon>` and no `roundIcon`:

- An adaptive icon is always cut to the mask of the phone (circle, squircle and so on).
- A transparent background inside an adaptive icon does not help. `AdaptiveIconDrawable` fills its
  layer with black before drawing, on every version from Android 8 to 16, so the result would be a
  black plate in the shape of the mask.
- A bitmap has no mask, so Android has nothing to cut.

The limit of this approach: a launcher may add its own plate. Launchers built on AOSP code have put
every non-adaptive icon of a modern app on a white plate since Android 8. An app cannot turn that off,
only the launcher can. Android's own screens, such as App info, show the outline.

The Android 12+ splash screen uses the same artwork through `splash_icon.xml`, with an inset that keeps
it inside the circle visible there.

All sizes are generated from `art/icon-source.png` by `tools/make_icon.py`.
