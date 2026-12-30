# Enabling ADB on a Topway T5 (no root)

Do this while parked. Changing head-unit settings over ADB can, in the worst case, leave the unit unusable. Only do it on a unit you own, and keep a way back (never remove the stock launcher).

## 1. Connect the unit to Wi-Fi

Connect the T5 to the same Wi-Fi network as your Windows PC. A phone hotspot works fine. Note the T5's IP address (Settings → About → Status, or look it up in your router).

## 2. Open Developer options

Tap **Settings → About → Build number** 7 times, or use **Car Settings → Factory settings → Developer options**.

Topway firmware locks Developer options behind a PIN. Reported codes (try in order):

| Code | Where it is reported |
| --- | --- |
| `7890` | Many Topway TS10/T9/T5 units |
| `7890` + current hour in 24h (e.g. `789015` at 15:xx) | Some Topway firmware versions |
| `345543` | T5 / K2501 / K4811 units |

If Developer options is hidden, Car Settings → Factory settings password is commonly `123456`, and Engineer Mode can be opened by dialling `*#*#83781#*#*` (not present on all firmware).

## 3. Turn on ADB over Wi-Fi

In Developer options, turn on **Wireless debugging** (or **ADB over Wi-Fi** / **USB debugging**).

Topway may ask for a second password: **`john@tw-desktop`** (all lowercase). On many Topway firmwares this switch opens classic ADB directly on TCP port **5555**, so no pairing code is needed.

If instead you get a "Pair device with pairing code" screen, use standard Android wireless debugging:

```
adb pair <T5_IP>:<pair_port> <6-digit code>
adb connect <T5_IP>:<port shown on the Wireless debugging screen>
```

If Engineer Mode has an **ADB shell** toggle (Factory settings `123456` → Engineer Mode → Debug&Log → ADB shell):

1. Enter `setprop service.adb.tcp.port 5555` and press **Start**.
2. Toggle USB debugging off and on so ADB restarts on port 5555.
3. Continue below. `setprop` from Termux without root will not work.

## 4. Connect from your PC

```powershell
.\tools\install.ps1 -Check
```

or manually:

```powershell
adb connect <T5_IP>:5555
adb devices -l
```

Accept the "Allow USB debugging?" prompt on the head unit (tick *Always allow from this computer*). `adb devices -l` must show `device`, not `unauthorized`.

Verify what you are talking to:

```powershell
adb shell getprop ro.build.version.release   # Android version
adb shell getprop ro.product.model           # Model
adb shell getprop ro.hardware                # Chipset platform
adb shell wm size                            # Screen resolution
adb shell id                                 # uid=2000(shell) is normal, not root
```

### Make ADB over Wi-Fi survive a reboot (optional)

```powershell
adb shell setprop persist.adb.tcp.port 5555
```

To undo: `adb shell setprop persist.adb.tcp.port ""`. Port 5555 has no encryption, so anyone on the same Wi-Fi can try to connect. Turn it off when you are done if you use public Wi-Fi.

## 5. Next step

Run the device report so we can identify your exact T5 apps and MCU broadcasts:

```powershell
.\tools\inspect-t5.ps1
```
