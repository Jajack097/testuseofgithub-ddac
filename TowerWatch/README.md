# Tower Watch

A small Android app that turns a spare phone into an early-warning alarm for
**fake cell towers / SMS blasters**. It watches what the phone's modem reports
and sounds an alarm when it sees the signs of an attack:

| Check | What triggers it | Why it matters |
|---|---|---|
| **2G downgrade** | The phone's network type becomes GSM/GPRS/EDGE (2G) | SMS blasters force phones onto 2G, which has weak security |
| **Wrong network** | The phone is on a network code that is not the SIM's (e.g. a CelcomDigi SIM on `502-12` Maxis) | Blasters pretend to be a real operator |
| **SMS burst** | 3 or more SMS within 3 minutes | Blasters send spam to every phone in range at once |
| *Strong 2G cell nearby* (log only) | A GSM cell louder than −65 dBm that the phone is not using | Useful evidence for a report |

The alarms only apply while a **working SIM is registered** on the network. Without
a SIM, or with one the network rejects (expired or deactivated), the phone only
listens to nearby towers for emergency calls, often on a real 2G tower, which is
normal. In that state the app logs what it sees but does not sound alarms. A fake
tower accepts the phone, so the phone still counts as registered when one catches it.

### Experimental: unfamiliar tower alert (works without a SIM)

Real towers keep the same identity every time: operator code, area code and cell
ID. Tower Watch remembers every tower the phone uses. A fake tower shows up as
one it has **never seen**, usually with an **area code** the operator does not
use nearby, since a new area code is what makes phones register with it.

Once you have stayed in one place for **5 minutes** (location within about
250 m), the app vibrates if the phone switches to a never-seen **2G** tower in a
never-seen area code for 15 seconds or more. SMS blasters are 2G, because 2G
lets a tower skip proving it is genuine. A never-seen tower in a known area code,
or a new 4G/5G tower, is only logged as a `NOTE` line (no
vibration, and not copied to `alerts.txt`). While you travel, new towers are normal
and are just remembered. Alerts start after a **full day** of learning, so your
home and daily routine are known first. A tower that alerted comes back as
"suspicious" if it is seen again; tap **This is normal** on the notification to
trust it. **Forget known towers** starts over.

This works with or without a SIM, but it needs Location to tell whether you are
staying still, and it cannot catch a fake tower that copies a tower already
known. Tower Watch asks the modem for a fresh scan every 10 seconds, also with
the screen off, and asks for a fresh location (GPS as a fallback) whenever the
last one is more than 2 minutes old.

### Log

Every tower change is logged with the phone's location (and `[new tower]` or
`[new tower, new area code]` when it is new), and a **"Still
watching"** line with the battery level is written every 30 minutes, so the log
shows that monitoring kept running with the screen off.

Each alert is written to an event log with the time, the network code, the
cell ID and the phone's location, ready to share with MCMC or your operator.

The app's own log keeps about the last 2,000 lines (at most 512 KB). **Share
log** sends the newest 1,000 lines as text; **Export full log** sends the whole
log as a `.txt` file.

### Log archive

Every log line is also saved to the phone's shared storage, in
`Documents/TowerWatch/` (open it with **My Files** › Documents):

| File | Contents |
|---|---|
| `towerwatch-2026-12.txt` | Every line from that month; a new file each month |
| `alerts.txt` | Only the ALERT and WARN lines, handy as evidence for a report |

These files are never trimmed, **Clear log** does not touch them, and they stay
if Tower Watch is uninstalled. A month takes roughly 1–3 MB. The first time the
archive is used, the existing log is copied into it. If the app is uninstalled
and installed again, it can no longer add to its old files, so it starts new
ones next to them (for example `towerwatch-2026-12 (1).txt`). Turn it off with
**Keep the monthly archive**.

## Limits

Normal Android apps cannot see the raw signalling between phone and tower, so
Tower Watch spots the **symptoms** of an SMS blaster, not proof of one. It can
miss a sophisticated fake tower, and a real 2G network can set off the 2G alarm.
For real detection, use dedicated hardware such as EFF's Rayhunter.

## Install on the phone

1. Download `TowerWatch.apk` onto the phone.
2. Open it. When Android asks, allow your browser or file manager to
   **install unknown apps**, then tap **Install**. Play Protect may warn that
   the app is unknown; choose **Install anyway**.
3. Open **Tower Watch** and tap **Start monitoring**. Allow **Location**
   (choose "While using the app"), **Phone** and, optionally, **SMS**.

## Set up for best results

- **Turn Location on.** Android hides cell tower details while Location is off.
- **Tap "Allow running in background"** and allow it. On Samsung, also open
  Settings › Apps › Tower Watch › Battery and choose **Unrestricted**.
- **Keep the phone charging.** The app keeps the CPU awake while monitoring.
- **Use a working SIM** from your normal operator. A prepaid SIM with no credit
  is fine as long as the network still accepts it. The **Service** line on the
  main screen must say **in service**; if it says "no service" or "emergency
  calls only", the SIM has been rejected and alarms stay paused.
- **After a restart or an app update**, Android does not let the app restart
  its monitoring by itself. A "Tower Watch is paused" notification appears; tap
  it to resume.
- Leave **Expected networks** empty to use the SIM's operator automatically.
  CelcomDigi SIMs accept `502-13`, `502-16` and `502-19`.
- Tap **Test alarm** once to check the sound and notification work.

## Build from source

Requires JDK 17+ and the Android SDK (platform 34, build-tools 34).

```sh
echo "sdk.dir=/path/to/android-sdk" > local.properties
./gradlew assembleDebug
# APK: app/build/outputs/apk/debug/app-debug.apk
```
