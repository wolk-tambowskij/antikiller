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

## Journal

The **Journal** tab keeps the last 300 entries: commands with exit code, output and time, and
connection events. It survives a restart. **Share** produces a text file and sends it only where you
choose. The pairing code is never written to the journal.
