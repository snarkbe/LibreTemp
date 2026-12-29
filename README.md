# LibreTemp — read BeUno and VivoKey Thermo temperature implants

**LibreTemp** (formerly LibreUno) reads two NFC body-temperature implants, without any network:
**BeUno** (Dsruptive) and **VivoKey Thermo** (TMP112, and the TMP117/TMP119 variants).

The BeUno subdermal body-temperature implant (Dsruptive Subdermals AB) still works, but the
company is gone and the official app (`com.dsruptive2.BeUno`) is useless without its backend
`https://api.beuno.es/`, which no longer exists.

## Screenshots

<table>
  <tr>
    <th>App: reading and trend</th>
    <th>App: history</th>
    <th>Web UI (optional server)</th>
  </tr>
  <tr>
    <td width="24%"><img src="docs/screenshots/app-reading.png" alt="LibreTemp app: temperature dial, status and trend chart"></td>
    <td width="24%"><img src="docs/screenshots/app-history.png" alt="LibreTemp app: trend chart, action buttons and history of readings"></td>
    <td width="52%"><img src="docs/screenshots/web-ui.png" alt="LibreTemp web UI: last reading, statistics, temperature chart and personal baseline"></td>
  </tr>
</table>

Readings shown come from the built-in simulated implant.

## Quick start

1. On an Android 6+ phone with NFC, download `LibreTemp.apk` from the [latest release](../../releases/latest).
2. Open it and allow the installation from this source when Android asks.
3. Open LibreTemp and hold the top of the phone's back against the implant.

No account and no server needed. No implant at hand? Hold the dial for 3 seconds to read a simulated one.

## The app

| | **LibreTemp** |
|---|---|
| APK file | `LibreTemp.apk` from the [GitHub releases](../../releases) — **ready to install** |
| Package / name on the phone | `be.libreuno.app` / "LibreTemp" (same package as LibreUno: installs as an update, history kept) |
| Implants | BeUno, VivoKey Thermo (detected automatically) |
| Needs the server? | **No.** Optional sync to it |
| Readings stored | On the phone (+ server if sync is on) |
| Screens | Reading dial, status, trend chart, history, CSV export |
| Units | °C (default) or °F, switch beside the dial |
| Language | English, French if the phone is in French |
| Build | `standalone/build.ps1` |

## LibreTemp server (optional)

`server/libretemp_server.py`: Python standard library only, one SQLite file. It provides:

* the **API** LibreTemp syncs to (compatible with the original implant app's defunct backend: [docs/BACKEND_API.md](docs/BACKEND_API.md));
* a **web UI** at `/`: sign in, last reading, average/min/max, temperature chart (24 h → all),
  personal baseline per time of day, implant name/location, reading table with delete, CSV export;
  °C or °F (switch next to the language button, remembered by the browser);
  **live**: a reading synced by the app shows up within 15 s, no reload needed;
* `/health` for monitoring.

### Database

SQLite file `/data/libretemp.db` (back it up with your appdata). Tables: `users` (e-mail,
PBKDF2 password hash), `tokens` (access/refresh tokens), `devices` (implants), `temperatures`
(readings, full JSON), `errors` (reading errors sent by the app), `resets` (password-reset codes),
`installations` (push registrations, unused).

### How a user account is created

Either way calls `POST core/Authentication/Register`:

1. **Web UI**: type e-mail + password, then *Create an account with these details*.
2. **Command line** on the server: `python libretemp_server.py adduser EMAIL PASSWORD`
   (works even when registration is disabled).

LibreTemp does not create accounts: it signs in with an existing one (*Server* button).

With `LIBRETEMP_AUTO_VERIFY=true` (default) the account is confirmed at once. With `false`, the
verification code is printed in the server log (there is no mail server). Set `LIBRETEMP_ALLOW_REGISTRATION=false` once your account(s) exist, so
nobody else can register on your public server. Change a password with
`python libretemp_server.py passwd EMAIL NEWPASSWORD`.

### Install it

Quickest way, on any machine with Docker (web UI on port 8780, data in `server/data`):

```sh
git clone https://github.com/snarkbe/LibreTemp.git
cd LibreTemp/server
mkdir -p data && sudo chown 99:100 data   # the container runs as nobody:users
docker compose up -d
```

Step-by-step guides (Unraid, HTTPS with Nginx Proxy Manager, publishing the image):
[server/README.md](server/README.md).

### Settings

| Variable | Default | Meaning |
|---|---|---|
| `LIBRETEMP_DB` | `/data/libretemp.db` | SQLite file |
| `LIBRETEMP_PORT` | `8080` | listening port |
| `LIBRETEMP_WEB` | `true` | serve the web UI at `/` |
| `LIBRETEMP_ALLOW_REGISTRATION` | `true` | set `false` once your account exists |
| `LIBRETEMP_AUTO_VERIFY` | `true` | confirm e-mails without a verification code |
| `LIBRETEMP_API_KEY` | the app's key | empty = do not check the `BeUno-Api-Key` header (name kept for API compatibility) |
| `LIBRETEMP_ESTIMATE_OFFSET` | `0` | `EstimatedValue = RawValue + offset` |
| `LIBRETEMP_ACCESS_TOKEN_HOURS` / `LIBRETEMP_REFRESH_TOKEN_DAYS` | `24` / `365` | token lifetimes |

> **Security:** registration is **open** by default. As soon as your account exists, set
> `LIBRETEMP_ALLOW_REGISTRATION=false` and recreate the container; otherwise anyone who can reach
> the server can create an account on it.

Other commands: `docker exec -it libretemp-server python libretemp_server.py export EMAIL > readings.csv`.

### Original BeUno app (legacy)

Not needed any more: LibreTemp replaces it. The Morphe bundle `BeUno patches 1.0.0.mpp` (releases)
(sources: [morphe/beuno-patches](morphe/beuno-patches/README.md)) is kept: it points Dsruptive's
original app at this server, should you ever want it back.

## LibreTemp details

* Hold the top of the phone's back against the implant: the implant type is detected (BeUno or
  VivoKey Thermo, shown with its sensor), then temperature, status (very low / low /
  normal / high, the original app's thresholds), history, trend chart.
* **°C / °F**: tap the switch beside the dial. Only the display (and the offset you type) changes:
  readings are stored, synced and exported to CSV in °C, in the app and in the web UI.
* **Offset**: added to the sensor value (the original server's estimate formula is unknown).
* **Delete a reading**: long-press it in the history. If it was synced, it is deleted on the server too.
* **Export CSV**: share the full history.
* **Server**: URL + e-mail + password of your server; readings are then uploaded in the background
  and the implant registered automatically. Nothing is sent while no server is set; the password
  is not stored, only the tokens.
* **Read again**: Android reports the implant only once while the phone stays on it. Tap the dial
  to read it again, or move the phone away and back.
* **Hold the dial for 3 seconds**, then pick *BeUno* or *VivoKey Thermo*: reads a *simulated*
  implant (full NFC protocol against an emulated chip).
  Simulated readings are flagged everywhere: *SIMULATED* badge in LibreTemp and the web UI,
  `Simulated` field on the server, `simulated` column in every CSV export.
* Build: `standalone/build.ps1` (Android SDK via `ANDROID_HOME` or `-Sdk`, and a JDK). It creates
  `standalone/libretemp.jks` on first run. The key is not in the repository: an APK you build
  is signed with your own key and must replace (not update) the released one.

## Testing without an implant

* LibreTemp: hold the dial for 3 seconds. Virtual implants: BeUno `E004015053494D55`,
  VivoKey Thermo `E004015053494D54`.
* `python server/smoke_test.py http://127.0.0.1:8080/` replays the API calls.
* `python server/simulate_implant.py URL EMAIL PASSWORD [--days 14] [--now]` registers a virtual
  implant (`E004015053494D55`) and uploads a realistic history (day/night curve).

## What was found

* The app is Xamarin.Forms (.NET IL assemblies inside the APK), decompiled statically.
* The implant is an **NXP NTAG 5 link** (ISO 15693) driving a **TI TMP117** sensor; the phone
  computes the temperature itself (`raw / 128 °C`): [docs/NFC_PROTOCOL.md](docs/NFC_PROTOCOL.md).
* The **VivoKey Thermo** uses the same NTAG 5 link with a TMP112 (`raw >> 4` / 16 °C), powered by
  energy harvesting switched on at run time; recovered from the official app `com.vivokey.thermo`
  1.4 (same document). VivoKey's *Verify API* only proves a chip is genuine: not needed to read it.

## Limitations

* The original server's `EstimatedValue` algorithm is unknown (offset only).
* No push notifications, news or Google/Facebook/Apple login on the self-hosted server.

## Layout

```text
standalone/                LibreTemp: Java sources, resources, build.ps1 (no Gradle)
server/                    libretemp_server.py, web/ (web UI), README.md (install guides), Dockerfile, docker-compose.yml, unraid/, tests, simulator
morphe/                    beuno-patches/ (Morphe patches for the original app, legacy), harness/ (local test runner)
docs/                      BACKEND_API.md, NFC_PROTOCOL.md, screenshots/
```

## Legal

* LibreTemp is an independent project, **not affiliated with Dsruptive Subdermals or VivoKey**.
  BeUno and VivoKey are trademarks of their owners; they are named only to say which implants
  LibreTemp reads.
* No code, image or file from the BeUno or VivoKey apps is included. The NFC and API
  documentation was obtained by analysing those apps for interoperability.
* **Not a medical device.** Readings are for information only; do not use them for diagnosis or
  treatment.
* License: [MIT](LICENSE), except `morphe/beuno-patches` (GPL-3.0, derived from the Morphe
  template) and the fonts (SIL Open Font License 1.1, `OFL.txt` next to them).
