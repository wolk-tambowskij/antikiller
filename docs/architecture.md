# Architecture

## Modules

| Module | Contents |
|---|---|
| `:adb` | Connection methods, command queue, journal, pairing key. No text for the owner |
| `:analyzer` | Finds secret codes in APK files. Plain JVM, no Android SDK |
| `:app` | Compose interface, services, strings in two languages, data files in `assets` |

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

## Finding secret codes

`PackageAnalyzer` takes one app and returns a `PackageReport`. It never runs the app: it reads the manifest
with ARSCLib and the program with dexlib2.

1. **Declared codes.** Receivers whose action or scheme matches `(?i)secret_?code`. The code is in
   `android:host`.
2. **Hidden codes.** A receiver without a host gets every code and compares it itself. `Machine`, a small
   interpreter of dex instructions, delivers an unknown code to the receiver and records what it is compared
   with. This follows reflection, lists of class names in `assets`, string hashes in `switch`, collections
   and obfuscated wrappers, because it executes them instead of matching patterns.
3. **Conditions.** Where the program branches on a system property, a `Build` field or an installed app,
   `Explorer` runs it again with the other outcome. A code that appears only then belongs to another
   firmware variant, and the condition is kept with it. If Android hides the property from the app, the
   result is “condition not verified”.
4. **Phone app codes.** In Phone apps and engineering menus `LiteralSearch` looks for strings such as `*#899#` and
   runs the methods that use them. Requests to the operator, such as `*#21#`, are skipped.
5. **What the code does.** The receiver runs once more with each found code. Opened screens, messages and
   dangerous calls are recorded.

If the interpreter cannot follow a receiver to the end, `StaticSearch` adds the numbers compared in its
classes, and the app appears in the list of apps that could not be fully analysed. An app without
`classes.dex`, as in firmware for Android 8 and 9 that keeps the program in `oat`, is listed there too. Apps
without any program, such as resource overlays, hold no codes and are skipped.

Receivers of Google apps are empty shells: the shared `onReceive` finds the real handler through dependency
injection. `WrappedReceivers` finds that handler by its type and calls it directly.

Google Play services hold more than a hundred megabytes of code, more than fits in the memory of an app. `DexClasses` loads
the `dex` files one by one and unloads the oldest. Nothing may keep a class of an unloaded file for long, because
one class keeps its whole file in memory.

One app may take at most two minutes. When the time is up, the codes found so far are kept, their risk is at
least “not verified”, and the app is listed as not fully analysed. Cancelling stops the work at once.

**Risk.** `RiskScan` looks for signs such as `MASTER_CLEAR`, `Settings.Global.put*` or writing to `/sys` in the
receiver and in the screens it opens. A sign at most one class away counts in full, two classes away means
“not verified”, further ones are ignored. If the dictionary entry was checked for this very version of the
app, its risk is used; otherwise the higher of the two.

`CodeScanner` in `:app` walks through the system apps, takes strings from Android's own `Resources`, and
saves the result. An app is analysed again when its version, the firmware, AntiKiller, or a property it asked
about changes. Files the app cannot read are copied over the connection, if there is one.

`CodeHandover` is the only way out for a code. It refuses a risky one without a `RiskConsent`, which is
created by the confirmation button, fits one code and one action, and works once.

**Running a code.** If all a code does is open one screen, there is nothing to dial. The interpreter keeps the
whole intent: address, action, data, flags and extras. `FoundCode.opens` holds it only when the code works on
this firmware, does nothing else and every value in the intent is known. `CodeScreens` then checks that the
screen is exported and needs no permission, and `CodeRunner` starts it from AntiKiller. Some screens are closed to
other apps, for example the one behind `4636` on Android 11 and newer.

Everything else goes through the Phone app. The system call that broadcasts a code,
`TelephonyManager.sendDialerSpecialCode`, is accepted only from the default Phone app, so it cannot be moved
into AntiKiller. A Phone app deliberately does not run a code received from another app: it waits in the
number field, and the call button sends it to the operator. The mark “filled by another app” is cleared when
the field becomes empty, and Google's Phone app empties the field before showing the next number it receives.
So `CodeRunner` sends two `ACTION_DIAL` intents: the code without its last character, which means nothing, and
then the whole code. Android forbids starting activities from the background, and by the second intent the
Phone app covers AntiKiller. Without a connection the short-lived `HandoverActivity` gives the ten-second
grace period Android allows; with a connection the second intent is sent by shell, which has no such limit,
and the focused window is compared before and after. Half a second between the two is needed because the Phone app
remembers the first number in a background task. The Phone app is excluded from recent apps. The shell cannot send `SECRET_CODE` broadcasts itself:
they are protected since Android 13.

## Killers

| Part | Where | What it does |
|---|---|---|
| `KillerBase` | `:analyzer` | Known killers and packages that must never be disabled, from `killers/base.json` |
| `KillScan` | `:analyzer` | Follows calls from services, receivers, alarms and jobs to methods that stop other apps |
| `KillReader` | `:adb` | Who stopped whom: `dumpsys activity exit-info`, or `logcat` on Android 8–10 |
| `ProcessLimitControl` | `:adb` | Reads and resets the background process limit |
| `KillerCatalog` | `:app` | Merges all sources and keeps the basis of every finding |
| `PackageControl`, `SwitchControl`, `DisableSteps` | `:app` | Disabling and returning, step by step, with a check after each |
| `ProcessStop` | `:app` | Ends the process of a disabled app and reads whether it is gone |
| `OwnScreens` | `:app` | Finds the app's own settings screen, if it has one that other apps may open |
| `KillerCenter` | `:app` | Runs reads and changes one at a time and publishes the state |
| `KillerWatch` | `:app` | Checks after a restart and shows notifications |

**Code.** One call is not enough: an engineering app that stops a package from a button is not a killer.
`KillScan` needs both a stop call and a trigger that works without the owner. Screens are not
followed. Only system apps with the permissions to stop others are read.

**Exit log.** The source is chosen by the answer of the phone, not by the Android version. Android 11 prints one field
per line, later versions several. Numbers may be in the digits of the phone's language. Before Android 13
the log names the initiator only by its process ID, so the ID is matched with `am_proc_start` events and `ps`, and only for
events after the last start. Closing from the launcher, settings or by the app itself is not counted.
DuraSpeed appears as `system`. Two or more apps stopped 8–17 seconds after the screen turns off are attributed to
it if it is present on the phone.

**What cannot be disabled.** `PackageControl` is the only way to disable a package. It refuses packages from
the protected list, packages of level C, and apps in use: launcher, keyboards, Phone, SMS, WebView, installer,
and AntiKiller. It also needs a `DisableConsent`, which is created by the confirmation button, fits one package and one
action, and works once.

**Every change** is followed by reading the state, and only that decides the result. If the connection breaks,
the command is not repeated. The previous state is saved before the first change.

**DuraSpeed.** The steps are data in `base.json`: save the output, write settings, send commands, check.
The package is disabled only if the service reports that it is off, or if the service is absent and the owner confirms
the switch is off. Returning goes in the opposite order. The mechanism can also be switched alone: turning it on first restores
the saved values, and if the service still reports “off”, writes the `on` values from `base.json`.

**Ending a process.** `am force-stop` skips processes that Android started as persistent, and its exit code is 0 either
way. So `ProcessStop` compares process IDs before and after and needs two empty readings in a row. `am crash` is not
used: a persistent process starts again at once. On Android 16 a persistent system app starts on boot even while disabled
for the user, but not after `pm uninstall --user 0`; this was checked on an emulator. A force stop also marks the
package as stopped, and `enable` removes the mark with `cmd package unstop` where the command exists.

**Process limit.** `am` has no command for it. `ProcessLimitReset` is a small program inside the APK that the shell
starts with `app_process`. It calls `setProcessLimit(-1)`, the same as “Standard limit” in the settings. The method is
found by name through reflection: numbers of binder calls differ between firmware versions. Success is judged
by `dumpsys activity settings`. The DuraSpeed service calls the same method when its mechanism is switched; its app is not
involved.

## Exception lists

| Part | What it does |
|---|---|
| `ServiceOutline` (`:analyzer`), `ServiceCode` | An outline of a vendor service for the firmware report, made from its APK and system JARs |
| `ListBase` | Exception lists of vendor mechanisms from `killers/lists.json`: format, address, texts |
| `BatteryList`, `NameTypeSetting`, `NamesSetting`, `AppOpList`, `ServiceList` | Read, change and read again: the formats that can be written |
| `DumpList`, `XmlList` | Read a command's output or a file |
| `ServiceCall` | A program for `app_process` that passes a list of names to a method of a vendor service |
| `ListMemory`, `ListEdits` | The previous background permissions, and what the owner changed in lists that the firmware makes anew |
| `ListBackup`, `RestorePlan` | The file with the lists, and what restoring it would change |
| `NameTypeList` | The `name;type#name;type` format without losses |
| `BackgroundWork` | `appops` permission to work in the background |
| `ListCenter` | Finds the lists that exist on the phone and saves changes one at a time |
| `AppDirectory`, `ListPage` | Names and icons in the background; what the selection screen shows |

A save sends what was added and what was removed, not the whole list. The list is read right before writing, so a change
made by someone else in the meantime survives. The result is judged by reading, and a changing command is never repeated.

**`pri_morning_kill_white`.** Screen Off Killer splits the value by `#` and `;` without checks. An entry without a type, or an
empty one at the start or in the middle, stops the parsing, and the whole list is ignored. `NameTypeList` reports such a
list as unreadable and repairs it on saving. Entries about processes and unknown types stay as they are. A list
with at least one package replaces both the built-in list and the packages from `/system/etc/pre_morning_kill_list.xml`,
so both are the starting point of the first save. This was read in the code of the reference APK.

**Battery.** `dumpsys deviceidle whitelist` answers with exit code 0 even for an unknown package. `RUN_ANY_IN_BACKGROUND` does
not exist on Android 8, so the operation is chosen by the answer of `cmd appops get`. Android 8 also does not
keep a record equal to the default mode, so a missing record after `allow` means it is allowed, and its `settings delete` does
not accept `--user`.

**DuraSpeed.** The code of the reference phone shows three ways. `dumpsys duraspeed config` prints `AppWhitelist` and
`PlatformWhitelist`. `IDuraSpeedService.setAppWhitelist(List)` replaces the first one, after a check of the caller's uid that
the shell may or may not pass. `dumpsys duraspeed addwhitelist` only adds. Transaction numbers differ between versions, so
they are never guessed: `ServiceCall` loads `IDuraSpeedService$Stub` from the DuraSpeed APK of the same phone and calls the method
by name. The new list contains everything that was in the old one. If the added apps do not appear, the command is
used; the list is read after each step. The service keeps the list in memory, and the DuraSpeed app sends its own copy
after boot and after every change on its screen. So `ListMemory` keeps the owner's changes, and `PhoneList.lost` is what has
disappeared. The changes are written there before the phone is touched. `KillerWatch` reports a loss after a restart, unless
the mechanism is off; only a button writes the list again.

**App operations.** `AUTO_REVOKE_PERMISSIONS_IF_UNUSED` is set for the uid: `ignore` means the app is not paused, `allow` means it is. Without a
mode, apps with a target SDK up to 29 are not paused, as in Android settings. Autostart of MIUI and HyperOS is operation 10008,
and 10053 repeats it for their screen where it exists. Vendor operations have no names, so `PhoneModes` reads them through
`AppOpsManager.checkOpNoThrow(int, int, String)` by reflection, which works from Android 11; on older versions, or if the method is closed,
`cmd appops query-op` answers instead. On HyperOS, `MILLET_NO_RESTRICT_APP` in the
`system` table holds names separated by commas. If the setting is missing, it is not created: nothing shows that the
firmware would read it. These facts come from public descriptions, not from a phone.

**File with lists.** JSON with the version in the `antikillerLists` field, a title and package names for each list. Names are checked on
reading, since the file could come from anywhere. Restoring goes through the same save as the selection screen, one list at a time.

**Autostart screens** in `lists.json` come from public lists and are not verified. A button appears only if the
screen exists on the phone, is exported and needs no permission.

**Firmware report.** `FirmwareReport` only reads. Settings are filtered with `grep` on the phone, so unrelated ones do not get
even into the journal. `Privacy` then hides apps installed by the owner, addresses and long numbers in the whole text.

## Firmware-specific data

Everything about a particular firmware is in JSON files in `app/src/main/assets`, not in code. Texts
in these files exist in both languages, and a unit test checks that.

| File | Contents |
|---|---|
| `firmware_hints.json` | Advice for firmware that restricts the shell user |
| `codes/dictionary.json` | Names, descriptions, risks and warnings for known codes. The key is package and code; `*` means any phone. `versionCode` is the version of the app the entry was checked for |
| `killers/base.json` | Known killers: what they do, level, what is lost, how to turn off a mechanism that lives apart from its app, names used in the log. Also the list of packages that must not be disabled |
| `killers/lists.json` | Exception lists of vendor mechanisms: format, address, built-in contents. Also autostart screens of different manufacturers |
| `codes/formats.json` | How to dial a code, by the action of its receiver. `isConfirmed: false` marks a format that was not checked on a phone |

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
