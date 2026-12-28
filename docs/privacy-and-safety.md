# Privacy and safety

## Data

- The app connects only to `127.0.0.1`. The `INTERNET` permission is needed for that, Android has no
  narrower one.
- There is no analytics, advertising or crash reporting.
- The code search reads the files of system apps. The result stays in the app's private directory and is
  never sent anywhere.
- The journal stays on the phone until you share it. It can contain names of installed apps.
- The pairing key is stored in the app's private directory. It is excluded from cloud backup and from
  transfer to another phone.

## Permissions

| Permission | Why |
|---|---|
| `INTERNET`, `ACCESS_NETWORK_STATE` | Connecting to adbd on the phone itself, waiting for Wi-Fi |
| `POST_NOTIFICATIONS` | Entering the pairing code in a notification reply. Asked for on Android 13 and newer |
| `FOREGROUND_SERVICE` | Looking for the pairing port while you are in settings |
| `RECEIVE_BOOT_COMPLETED` | Restoring the connection after a restart, if you allowed it |
| `WRITE_SECURE_SETTINGS` | Turning wireless debugging on. The app grants it to itself over ADB, only if you allowed restoring the connection |
| `QUERY_ALL_PACKAGES` | Searching all system apps for codes and killers |

Shizuku adds its own permission for the connection between the two apps.

## Limits the app sets for itself

- Nothing on the phone is changed without a tap by the owner. The exception is restoring the
  connection, which you allow while pairing.
- The app never writes to system partitions, never uses exploits and never tries to obtain root.
- The app never dials. A secret code only appears in the number field of the dialer or on the clipboard; you
  start it there yourself. There is no `CALL_PHONE` permission, no simulated input and no accessibility
  service.
- A code marked **Dangerous**, **Changes settings** or **Not verified** is neither passed to the dialer
  nor copied without a warning that you confirm each time. The ban is in `CodeHandover`, not only in the
  interface, and a unit test covers it.
- The previous value of every changed setting is saved and can be returned.

## What an ADB key gives

A paired key gives the app the same rights as a computer with ADB. To revoke it, use Developer options
→ Revoke debugging authorizations, or delete AntiKiller from the list of paired devices on the
“Wireless debugging” screen. **Forget the pairing** in the app deletes only the app's copy of the key.
