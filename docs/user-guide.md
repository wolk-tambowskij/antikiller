# User guide

## Requirements

- Android 8.0 or newer.
- Android 11 or newer for wireless debugging, the main way to connect. Any Wi-Fi network will do,
  internet access is not needed.
- On Android 8–10: a computer or a second phone with ADB for one command after every restart,
  Shizuku, or root.

## Installing and updating

1. Open the latest successful run of the **Сборка** workflow on the Actions page of the repository.
   You must be signed in to GitHub.
2. Download the `AntiKiller-….apk` artifact and open it. Android will ask to allow installing from
   your browser.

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

## Journal

The **Journal** tab keeps the last 300 entries: commands with exit code, output and time, and
connection events. It survives a restart. **Share** produces a text file and sends it only where you
choose. The pairing code is never written to the journal.
