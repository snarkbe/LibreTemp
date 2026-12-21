# NFC protocol: BeUno and VivoKey Thermo implants

Both implants are an NXP NTAG 5 link driving a TI temperature sensor over I²C. LibreTemp tells
them apart, then reads them as below ([VivoKey Thermo](#vivokey-thermo) at the end).

## Telling the implants apart

LibreTemp first sends, in addressed mode (flags `0x22`, no SELECT needed):

`22 C0 04 <UID LSB first> 09 00` → READ_CONFIG block `0x09` (CID).

* Response `00 56 C0 xx xx` (CID `0xC056`, little endian) → **VivoKey Thermo**.
* Anything else → **BeUno** sequence below.

# BeUno

Recovered from `BeUno.Core.dll` (`TemperatureTool`, `BeUnoCore`) and `BeUno.Android.dll`;
implemented in `standalone/src/be/libreuno/app/ImplantReader.java` and emulated byte for byte
by `SimulatedImplant.java`.

## Hardware

* **NXP NTAG 5 link** (NTP53x2): ISO 15693 (NFC-V) tag, manufacturer code `0x04`, used as an
  energy-harvesting I²C master.
* **TI TMP117** temperature sensor on the I²C bus at address `0x48`.
  Result register `0x00`, 16-bit two's complement, **1 LSB = 1/128 °C (0.0078125 °C)**.
  Reset value `0x8000` (= "no conversion yet").

The conversion to °C is done on the phone; no server is needed to read the implant.

## Identity

* `Tag.getId()` returns the 8-byte UID LSB first (as sent on air), e.g. `55 4D 49 53 50 01 04 E0`.
* The app's **DeviceId** is the UID reversed, upper-case hex: `E004015053494D55`
  (`E0` = ISO 15693, `04` = NXP).

## Reading sequence (one-shot)

All commands after SELECT use flags `0x12` (high data rate + *selected* mode) and the NXP custom
command set (manufacturer byte `04`). Android delays used by the app: 0 ms before SELECT,
0 ms between commands, **50 ms after the setup command** (TMP117 one-shot ≈ 15.5 ms).

| # | Command (hex) | Meaning |
|---|---|---|
| 1 | `20 25 <UID LSB first, 8 bytes>` | ISO 15693 SELECT (addressed) |
| 2 | `12 D4 04 48 02 01 0C 00` | WRITE_I2C to 0x48, 3 bytes: register `0x01` (config) = `0x0C00` → MOD = one-shot |
| – | wait 50 ms | conversion |
| 3 | `12 D4 04 48 00 00` | WRITE_I2C, 1 byte: pointer → register `0x00` (temperature) |
| 4 | `12 D5 04 C8 01` | READ_I2C from 0x48 (bit 7 set = read), 2 bytes, into the tag's SRAM |
| 5 | `12 D2 04 00 00` | READ_SRAM block 0 |

Response to 5: `00 MSB LSB xx xx` (flags byte then the 4-byte block). The app takes bytes
[1],[2] when the response is longer than 4 bytes, otherwise [0],[1]:

```text
raw     = (MSB << 8) | LSB            (signed 16-bit)
celsius = raw / 128.0
```

Example: `00 12 63 00 00` → `0x1263` = 4707 → **36.77 °C**.

Rejected: `0x8000` (sensor not ready, app error 500 `TEMP_CONVERSION_ERROR`) and values outside
0–60 °C. Any response whose first byte has bit 0 set is an ISO 15693 error (second byte = code),
except for command `0xB1`.

## Other commands found in the app

| Command | Meaning |
|---|---|
| `12 C0 04 09 00` | READ_CONFIG block `0x09` → CID. `b0`: Revision = `(b0 & 0xE0) >> 5`, ProductId = `b0 & 0x1F`; `b1`: Extension = `b1 & 3`, CompanyId = `(b1 & 0x3C) >> 2` |
| `12 C0 04 A1 01` | READ_CONFIG tag configuration |
| `12 C0 04 A0 01` | READ_CONFIG status |
| `12 C0 04 3D 00` | read energy-harvesting configuration |
| `12 C1 04 3D xx xx xx xx` | write energy-harvesting configuration |
| continuous mode | steps 3–5 only (sensor already converting continuously) |

Hard-coded "latest device configuration" (version `1.0.1`, `WebApiService.GetLatestDeviceConfig`),
a script the app can write to the implant:

```text
12 D4 04 C8 02 04 80 00; 12 D4 04 C8 00 04; 12 D5 04 C8 01; 12 D2 04 00 00;
12 D4 04 C8 02 01 0C 00; 12 D4 04 C8 00 01; 12 D5 04 48 01; 12 D2 04 00 00
```

LibreTemp never writes configuration to the BeUno implant: it only performs the read sequence above.

## Tips

* The NTAG 5 link harvests its I²C power from the reader field: keep the phone still for about
  a second. LibreTemp retries the whole sequence 3 times.
* On Android use `NfcAdapter.enableReaderMode` with `FLAG_READER_NFC_V | FLAG_READER_SKIP_NDEF_CHECK`.
* Android cannot *emulate* an ISO 15693 tag (host card emulation is ISO-DEP only), hence the
  in-app simulator for testing.

# VivoKey Thermo

Recovered from VivoKey's official app `com.vivokey.thermo` 1.4 (`Ntag5`, `SensorDetector`,
`ThermoProduct`, `MainActivity.onTagDiscovered`); implemented in `ImplantReader.readThermo` and
emulated by `SimulatedImplant.THERMO`.

## Hardware and identity

* NXP NTAG 5 link (UID byte 6 = `0x04`), configured as I²C master with SRAM enabled and
  **persistent energy harvesting off**: the reader switches it on for each reading.
* CID (config block `0x09`) = `0xC056`; AFI = `0x54`; DSFID = `0x09` Thermo 112, `0x0A` Thermo 117,
  `0x0B` Thermo 119 (from GET SYSTEM INFO `0x2B`; LibreTemp does not need them).
* Sensor at I²C `0x48` (the app scans `0x48`–`0x4B`). Device ID register `0x0F`:
  `0x0117` TMP117, `0x2117` TMP119 (both **1/128 °C**); anything else → **TMP112**: 12 bits,
  left-justified, `(int16 raw >> 4) × 0.0625 °C`. Spec: ±0.5 °C (TMP112).

## Reading sequence

Every command is addressed: `22 <cmd> 04 <UID LSB first> <parameters>`, no SELECT.

| # | Command, parameters | Meaning |
|---|---|---|
| 1 | `C1` `A7 08 00 00 00` | WRITE_CONFIG session reg `0xA7` (EH): EH_TRIGGER |
| 2 | `C0` `A7 00`, repeated | READ_CONFIG `0xA7` until bit 7 (EH_LOAD_OK) of byte 0 is set (app: up to 100 polls) |
| 3 | `C1` `A7 09 00 00 00` | EH_ENABLE + trigger: the sensor is now powered |
| 4 | `C0` `AD 00` | I²C master status: wait while bit 0 (busy) is set |
| 5 | `D4` `48 00 0F` | WRITE_I2C 1 byte: pointer → `0x0F` (device ID) |
| 6 | `C0` `AD 00` | bits 1–2 = `11` → transaction acknowledged (sensor present) |
| 7 | `D5` `48 01` | READ_I2C 2 bytes into SRAM (address *without* bit 7, unlike BeUno's `C8`) |
| 8 | `D2` `00 00` | READ_SRAM block 0 → `00 ID_MSB ID_LSB xx xx` |
| 9 | `D4` `48 00 00` | pointer → `0x00` (temperature), then check status as in 6 |
| 10 | `D5` `48 01`, `D2` `00 00` | read temperature → `00 MSB LSB xx xx` |

Register `0xA7` is a volatile session register: nothing is written to the implant's EEPROM.
A sensor just powered reads `0x0000` (TMP112) or `0x8000` (TMP117) until its first conversion;
LibreTemp re-reads (step 10) up to 8 times, 40 ms apart.

## Verify API

`https://auth.vivokey.com` (*Verify API*) proves a chip is a genuine VivoKey through a
cryptographic challenge relayed to VivoKey's servers (needs an API key from VivoKey). It plays no
part in reading the temperature, so LibreTemp does not use it.
