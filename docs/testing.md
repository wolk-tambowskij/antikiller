# Testing

## Unit tests

`./gradlew testDebugUnitTest :analyzer:test`, no phone needed.

- `KadbShellTest` runs the real ADB client against `FakeAdbd`, a small server that speaks the ADB
  protocol over TCP. It covers exit codes, split letters, megabytes of output, breaks, timeouts, the
  order of commands and key confirmation. `FakeAdbd` does not support TLS or pairing.
- `WirelessConnectorTest` covers the reconnection algorithm with a simulated phone.
- `StrictKeyStoreTest` checks that a lost or damaged key is never replaced silently.
- `PairingCoordinatorTest`, `AdbPairingTest` cover entering the code and its errors.
- `PersistentBindingTest` covers granting the permission and the key lifetime.
- `HiddenCodesTest` builds small APKs from smali and checks how codes, conditions, targets and risks are
  found in them. `DictionaryTest` checks the code dictionary, dialing formats and the final risk.
  `ReceiverTableTest` parses real `dumpsys package` output.
- `ReferenceApkTest` compares the analysis of APKs from the reference phone with tables made by hand, see
  “Test APKs” below.
- `CodeHandoverTest` checks that a risky code cannot leave the app without a fresh consent.
- `KillScanTest` builds small APKs that stop apps in different ways and checks that buttons and engineering
  screens are not taken for killers. `KillerBaseTest` checks the list of known killers.
- `ExitInfoTest`, `KillLogTest`, `SystemStateTest` parse the exit log, `logcat`, services, and the process limit in the
  formats of different Android versions.
- `DisableTest` covers bans, consents, the order of steps for DuraSpeed, a lost connection and refusals of the
  firmware with a simulated phone. `CatalogTest` covers merging the sources and the conclusions after a restart.
- `ListsTest` covers the `name;type` format without losses, damaged and empty values, unknown packages, the built-in list,
  battery exceptions, the background permission, and what the selection screen shows. `PrivacyTest` checks what is
  hidden in the firmware report.
- `VendorListsTest` covers the DuraSpeed list with a simulated service: an open method, a closed one, additions that land in
  the system list, a refusal and a lost connection. It also covers app operations, lists with commas, the memory of
  changes, and the file with lists.
- `ServiceOutlineTest` checks the outline of a vendor service that goes into the firmware report.
- `RussianTextsTest` checks that every Russian text addresses the owner in the same informal way.
- `ShellBasicsTest` checks quoting with a real `sh`, package names, and the journal.

## Emulators

`ci/emulator-tests.sh <directory with APKs> <directory for reports>` works with a running emulator. The directory holds
`app.apk` and `app-tests.apk`. On GitHub they are the release build, the same file that is published.

- `LaunchTest`: the app starts, tabs switch, the state survives recreation.
- `CodeScreensTest`: a code opens a screen of another app directly, with all its extras, and only with consent.
  Screens closed to other apps are not offered. The screens are declared in the manifest of the test app.
- `OwnScreensTest`: which settings screen of another app is chosen, and that closed or missing ones are not offered.
- `CodesTest`: codes are found in the system image, `*#06#` reaches the Phone app, and `4636` gets there only
  after the warning is confirmed, because Android keeps its screen closed. The AOSP Phone app keeps the code in
  the number field, the Google one runs it.
- `TcpConnectionTest`: the app connects to the emulator's adbd at `127.0.0.1:5555`, runs commands, and opens on
  the codes tab only while connected. An
  emulator's adbd does not listen on TCP by itself, so the script opens the port with `adb reverse`.
- `ListsTest`: a battery exception is added and removed through the screen, and the background permission returns to its
  previous value; the `pri_morning_kill_white` setting is written without losing unknown entries and is deleted; the switch
  for unused apps is changed; an operation is read by its number; lists are saved to a file and restored; the
  firmware report has no apps installed by the owner; the outline of a real system service is read (skipped where
  Android keeps the code of its services outside the JAR, as on Android 8).
- `KillersTest`: a hidden limit of 18 processes is set and reset with the button; a harmless system app is
  disabled, removed for the user and returned; the process of a disabled app is shown on its card; a real process
  is ended, and one that stays is reported as such; apps the phone needs cannot be disabled; a real force stop is
  found in the log; an app and a limit that come back are reported in notifications, and the button there
  resets the limit; the search finishes and finds no killers in the stock image.
- `WirelessPairingTest`: Android 11 and newer. Pairing with a code from the settings screen, then Wi-Fi
  off and on, then a connection without a code. It taps through settings screens and depends on the
  emulator image, so its failure is a warning, not a failed build.

An emulator does not show how a manufacturer's firmware behaves.

## Phone

The Autostart and HyperOS lists need a Xiaomi phone. Only the owner of the reference phone, RugOne Xever 7 Pro with
Android 16, can check:

- pairing by replying in the notification;
- reconnecting after a restart without a code;
- firmware restrictions of the shell user;
- the list of codes and its descriptions;
- real killers: whether DuraSpeed obeys the commands, whether the process of a disabled Screen Off Killer ends, and
  whether disabled apps stay off after a restart;
- whether Screen Off Killer obeys its exception list written by AntiKiller;
- whether DuraSpeed stops the apps added to its list;
- whether the process limit is reset on its firmware and whether it comes back;
- whether the phone's own Phone app runs a code. The AOSP one in the Android 8 emulator does not: it runs a
  code only when it is typed or pasted.

Confirmed there: connecting, codes, disabling killers, editing the lists of Screen Off Killer and DuraSpeed, saving the lists
to a file and restoring them.

## Test APKs

APKs from the reference phone go to `testdata/`. The directory is in `.gitignore`: these are other
people's files and must not be published. Tests that need them are skipped with a message when the
files are missing.
