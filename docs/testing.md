# Testing

## Unit tests

`./gradlew testDebugUnitTest`, no phone needed.

- `KadbShellTest` runs the real ADB client against `FakeAdbd`, a small server that speaks the ADB
  protocol over TCP. It covers exit codes, split letters, megabytes of output, breaks, timeouts, the
  order of commands and key confirmation. `FakeAdbd` does not support TLS or pairing.
- `WirelessConnectorTest` covers the reconnection algorithm with a simulated phone.
- `StrictKeyStoreTest` checks that a lost or damaged key is never replaced silently.
- `PairingCoordinatorTest`, `AdbPairingTest` cover entering the code and its errors.
- `PersistentBindingTest` covers granting the permission and the key lifetime.
- `ShellBasicsTest` checks quoting with a real `sh`, package names, and the journal.

## Emulators

`ci/emulator-tests.sh <directory with APKs> <directory for reports>` works with a running emulator.

- `LaunchTest`: the app starts, tabs switch, the state survives recreation.
- `TcpConnectionTest`: the app connects to the emulator's adbd at `127.0.0.1:5555` and runs commands. An
  emulator's adbd does not listen on TCP by itself, so the script opens the port with `adb reverse`.
- `WirelessPairingTest`: Android 11 and newer. Pairing with a code from the settings screen, then Wi-Fi
  off and on, then a connection without a code. It taps through settings screens and depends on the
  emulator image, so its failure is a warning, not a failed build.

An emulator does not show how a manufacturer's firmware behaves.

## Phone

Only the owner of the reference phone, RugOne Xever 7 Pro with Android 16, can check:

- pairing by replying in the notification;
- reconnecting after a restart without a code;
- firmware restrictions of the shell user.

## Test APKs

APKs from the reference phone go to `testdata/`. The directory is in `.gitignore`: these are other
people's files and must not be published. Tests that need them are skipped with a message when the
files are missing.
