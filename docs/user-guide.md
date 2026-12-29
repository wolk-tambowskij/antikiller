# User guide

## Requirements

- Android 8.0 or newer.
- Android 11 or newer for wireless debugging, the main way to connect. Any Wi-Fi network will do,
  internet access is not needed.
- On Android 8–10: a computer or a second phone with ADB for one command after every restart,
  Shizuku, or root.

## Installing and updating

1. Open the [Releases](https://github.com/wolk-tambowskij/antikiller/releases) page on the phone.
2. Download the `AntiKiller-….apk` file of the latest version and open it. Android will ask to allow installing
   from your browser.

Every build is signed with the same key, so a new version installs over the old one and the pairing
is kept. Uninstalling the app deletes the pairing key, and the code will have to be entered again.

## Pairing over Wi-Fi

The code is entered once.

1. On the **Connection** tab complete the four steps: Developer options, Wi-Fi, “Wireless debugging”,
   notifications. In the system dialog tick **Always allow on this network**.
2. Decide what the app may do by itself. Both switches can be changed later:
   - **Restore the connection.** After a restart and when Wi-Fi returns, the app turns wireless
     debugging on and connects. For this it grants itself `WRITE_SECURE_SETTINGS`.
   - **Do not forget paired keys.** Android deletes a key that has not been used for 7 days. The
     switch sets `adb_allowed_connection_time` to `0`. This affects every paired device, not only this
     app. Turning the switch off returns the previous value.
3. Tap **Start pairing**. In settings tap the words “Wireless debugging” and choose **Pair device with
   pairing code**.
4. Leave the window with the code open. Pull down the notification shade and type the six digits in the
   reply to the AntiKiller notification.

If replying in the notification does not work, open settings and AntiKiller side by side in split
screen and type the code in the app. Android 14 and newer stops the waiting after about three minutes;
start again if that happens.

A successful connection shows `id -u = 2000`.

## After a restart

| Android | What happens |
|---|---|
| 13 and newer | The app reconnects by itself as soon as Wi-Fi is available |
| 11 and 12 | The app tries the same. If the phone refuses, turn “Wireless debugging” on by hand; the code is not needed |
| 8–10 | The debugging port closes. Run `adb tcpip 5555` again or use Shizuku or root |

Android remembers trusted networks per access point, not per network name. In a new place, or when a
router has several access points, it asks again.

## Other ways to connect

By default the app takes the first available method. You can choose one by hand under **Connection
method**.

- **ADB over TCP.** Connect the phone by cable to a computer or another phone with ADB, run
  `adb tcpip 5555`, then tap **Connect**. Tick **Always allow from this computer**.
- **Shizuku.** Start Shizuku and allow AntiKiller to use it.
- **Root.** Used only if the phone already has `su`. The app never tries to obtain root.

## When something fails

| Message | What to do |
|---|---|
| Wi-Fi is not connected | Connect to any Wi-Fi network |
| Android turned wireless debugging off right away | The access point is not trusted yet. Tap **Connect** and tick **Always allow on this network** |
| The phone no longer accepts this app's key | The pairing was revoked or expired. Pair again |
| The pairing key is missing or damaged | Tap **Forget the pairing**, then pair again |
| The phone did not report its port | Turn “Wireless debugging” off and on |
| The firmware restricts shell | Follow the advice on the card. It has not been checked on real phones |

## Secret codes

Open the **Codes** tab and tap **Find codes**. The app reads the files of system apps and changes nothing.
The first search can take a few minutes; later ones only look at apps that have changed. You can leave the
tab or stop the search, and apps already checked are kept.

The search works without a connection. With one it is more accurate: Android hides some system properties
from apps, and the shell user can read more of them. Codes that depend on a hidden property are marked
**Condition not verified**.

Once a connection is set up, the app opens on this tab.

Tap a code to see its full description and the buttons.

- **Run** opens the screen behind the code at once, without dialing anything. This is possible when the code
  only opens a screen that other apps may open too. Other codes start a service, change a setting, open a closed
  screen or belong to the Phone app itself. AntiKiller passes them to the Phone app, which runs them after a
  second or two. Do not tap the
  call button there: it sends the code to your operator.
- **Copy** puts the code on the clipboard. Paste it into the empty number field of the Phone app.

Passing a code works with the Phone app by Google. If the code stays in the number field, your Phone app does
not run codes received from other apps: clear the field and use **Copy**. A Phone app started this way is not
shown among recent apps.

Some codes work without opening a screen, and some do nothing on a particular phone. AntiKiller
shows the result under the buttons: the screen it opened itself or, for a code passed to the Phone app and with
a connection, which screen appeared or that none did.

**Source** names the app and the class that checks the code. For a code with an unknown purpose this is
often the best hint: `DisableChargeHostHandle` speaks for itself.

| Risk | Meaning |
|---|---|
| View only | Shows information and changes nothing |
| Not verified | It is not fully known what the code does |
| Changes settings | Writes settings, system properties or radio parameters, or reboots |
| Dangerous | Can erase data, or one of the buttons it opens can |

For everything except **View only** a warning appears first. The main button cancels; the other one works
only after you tick **I understand the consequences**, and only once.

Descriptions come from a dictionary checked by hand. Codes missing from it get an automatic description,
which is marked as such. If the purpose cannot be worked out, the app says so instead of guessing.

**Codes of other firmware variants** shows codes that exist in the program but do nothing on this phone.
Apps that could not be analysed are listed at the end with the reason.

## Killers

The **Killers** tab lists apps that stop other apps without your involvement. The search only reads. Each
entry says what it is based on:

- **the list of known killers** that comes with AntiKiller;
- **the app's code**: it stops other apps after the screen turns off, on an alarm, or when sleep mode changes;
- **the exit log** of Android: who stopped whom, how many times and when the last time was. The log is short,
  so AntiKiller reads it on every start with a connection and keeps the last 30 days.

Without a connection only the first two are visible, and nothing can be changed.

| Group | Meaning |
|---|---|
| Known killers | Described in the list, with what is lost without them |
| Suspicions | Found only by code or by the log. What will stop working is unknown, so disable one at a time |
| Must not be disabled | System parts, the launcher, keyboard, Phone and SMS apps in use, and apps known to break the phone. There is no button for them |

**Disable** first shows what will be lost. The app stays on the phone, and **Enable again** brings it back.
Then restart the phone: AntiKiller offers it. After the restart a notification asks you to check the result.
If you allowed restoring the connection, the check runs by itself.

Next to the state, every card shows whether the app has a process now. The details keep three facts apart:

- **Process: running** means Android has started the app. Some system apps are started even while disabled, and the
  card and the top of the tab then say so.
- **Service: working** and stops since the phone started mean the app is still doing its job.
- **Mechanism in the system** appears for apps such as DuraSpeed, whose work is done elsewhere.

**End process** is active while a disabled app still has a process. It does the same as “Force stop” in Android settings and
then reads the processes again. Android starts some system apps on every boot even while they are disabled, and does not
let anyone stop such a process: the dialog then says so and offers to remove the app for the user.

**App settings** opens the app's own settings, for example DuraSpeed in the phone settings. The button is inactive if the
app has no settings of its own, as with Screen Off Killer, or while the app is disabled or removed. The card says which.

**Remove for the user** is offered for any disabled app. It is worth doing when a disabled app keeps a process or still
works; otherwise it is optional, and the dialog says which case this is. The file stays in the system partition, and
**Enable again** returns the app.

**DuraSpeed** works inside the system, and its app is only a screen with a switch. AntiKiller turns the
mechanism off first and disables the app only when the phone confirms it. If the commands do not help, it asks you to
open DuraSpeed, turn the switch off and come back.

The **DuraSpeed mechanism** switch on the same card turns only the mechanism on and off and leaves the app as it is. The
command is `settings put system setting.duraspeed.enabled 0` or `1`, and the same for the `global` table; then
AntiKiller asks the service whether it obeyed. If you turned the mechanism off here and it works again later, the top of
the tab and a notification after a restart tell you.

**Background process limit.** Some firmware sets a limit the settings do not show: they say “Standard limit”
for any value above 4. The card shows the real value, and **Reset the limit** returns the factory one. If the limit
comes back after a restart, a notification with the same button appears. AntiKiller never resets it by itself.
DuraSpeed sets such a limit too: on a RugOne Xever 7 Pro it is 128 while the DuraSpeed mechanism is on, even with its app
disabled, and returns to 1024 when the mechanism is turned off.

A firmware update can bring disabled apps back. AntiKiller compares the state on every start and tells you: the
result is at the top of the tab. If you enabled such an app yourself, press **Keep enabled** and the reminder
goes away. Everything you disabled stays in the list, even when the log no longer mentions it.

## Exception lists

The **Exception lists** card on the Killers tab opens the lists of apps that the phone should not stop. A connection
is needed.

| List | Where it exists | What you can do |
|---|---|---|
| Battery saving exceptions | Every phone | Change. Entries set by the firmware are shown but cannot be cleared |
| Do not pause when unused | Android 11 and newer | Change. The same as the “Manage app if unused” switch in the app info |
| Screen Off Killer exceptions | Phones with Screen Off Killer | Change, or return the built-in list |
| List from the firmware for Screen Off Killer | If the firmware has the file | View |
| DuraSpeed exceptions | Phones with DuraSpeed | Change while the DuraSpeed mechanism is on. The selection lasts until a restart, see below |
| DuraSpeed: system parts | The same phones | View: the firmware sets this list |
| Autostart (Xiaomi) | Phones with the MIUI or HyperOS Security app | Change |
| Do not freeze in the background (HyperOS) | If the firmware has this setting | Change. The firmware may make the list anew |

Writing the Xiaomi and HyperOS lists follows public descriptions and has not been checked on real phones yet. The other lists
have been changed on a RugOne Xever 7 Pro. AntiKiller always reads the list back, so it will not call a refused change saved.

All of them open the same screen: search, **User apps** and **System** tabs, apps already in the list first. Tap an app to
select it. Nothing changes until you press **Save** and confirm: the window names what is added and what is
removed. Then AntiKiller reads the list back and tells you whether the phone accepted it.

- **Not on the phone** shows names that are in the list but not installed. They stay unless you clear them.
- Theme overlays and other packages without a program are not offered: they have nothing to run.
- **Battery saving exceptions** also allow the app to work in the background, the same as “Unrestricted” in Android
  settings. The previous permission returns when you remove the app from the list. Android respects this list, vendor killers
  not always: Screen Off Killer looks at it only 15 minutes after the screen turns off.
- **Screen Off Killer exceptions** replace its built-in list entirely, so on the first opening the built-in apps are
  already selected. No restart is needed. If no app is left, the built-in list takes effect again. While Screen Off
  Killer is disabled, the list has no effect.
- **Do not pause when unused** is about apps you have not opened for a long time, usually about three months: Android stops
  them and takes their permissions away. It does not affect what is stopped after the screen turns off. Apps made for
  Android 10 and older are selected from the start: Android does not pause them unless told to.
- **DuraSpeed exceptions** are kept by DuraSpeed only in memory. After a restart, or after a change on its own screen,
  DuraSpeed sends its own list and the selection made here is gone. AntiKiller remembers it: the card and the list show what
  was reset, and **Bring back** writes it again. After a restart a notification with the same button appears if the
  connection is restored automatically; otherwise the notification asks you to open the app. **Leave as it is** forgets the
  changes. AntiKiller does not bring anything back by itself. The DuraSpeed screen does not show what was selected here. On
  some firmware the service may accept only additions; then AntiKiller says that the app was not removed.

If the firmware has its own screen for autostart or background work and it can be opened from another app, the card has a
button for it. For Samsung, Oppo, Vivo, Huawei and others this is the only way: no command for their lists is known.

### Saving the lists to a file

**Save to a file** writes the selection from every list you can change to a file, in the place you choose. Built-in lists and
the marks of the firmware are not included. The file contains package names of your apps.

**Restore from a file** first shows what will change in each list. By default apps are only added; **Clear the extra
selection** makes the lists the same as in the file. Apps that are not installed and lists that the phone does not have are
named and skipped. The result is shown for each list separately. The file works on another phone too.

## Firmware report

**Journal → Firmware report → Share the report** makes a text file for teaching AntiKiller an unknown phone: the model and
version, codes and killers found, system apps and screens with similar names, and the phone's answers to reading
commands. Run both searches and connect first, otherwise those parts are empty. Without a connection the app asks before
making the report. If the phone has DuraSpeed, the report also
lists what its service can do, read from its code: names of classes and methods, texts in them, and what they call.

The apps you installed are replaced with a mark, lists you made are shown only as numbers, and addresses and long numbers are
hidden. The file goes only where you send it; you can open it in any text viewer first.

## Journal

The **Journal** tab keeps the last 300 entries: commands with exit code, output and time, and
connection events. It survives a restart. **Share** produces a text file and sends it only where you
choose. The pairing code is never written to the journal.
