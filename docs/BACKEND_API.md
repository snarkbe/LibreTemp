# Original BeUno app backend API (reverse-engineered), as implemented by the LibreTemp server

Everything the BeUno Android app (`com.dsruptive2.BeUno` 1.0.0.20250331, versionCode 75,
Xamarin.Forms) sends to and expects from its backend. Recovered by static analysis of the
.NET assemblies in the APK (`BeUno.dll`, `BeUno.Core.dll`, `BeUno.Android.dll`); verified
end-to-end by running the original app against `server/libretemp_server.py`.

The original backend `https://api.beuno.es/` is gone (`api.beuno.es` → NXDOMAIN; `beuno.es`
is still registered, so the domain cannot be taken over). Dsruptive Subdermals AB went bankrupt.

## 1. Where the URL lives

| Assembly | Location | Value |
|---|---|---|
| `BeUno.Core.dll` | `BeUno.Core.Cloud.CloudService.GetUri()` builds it with a `StringBuilder`: `"https://"` + `"api"` + `".beuno.es/"` | used by every `core/...` call |
| `BeUno.dll` | `BeUno.Config..cctor` → `Config.BackendServiceEndpoint` | `https://api.beuno.es/`, used by `WebApiService` (version check, news, notifications, some device/temperature calls) |

`patcher/patch_apk.py` rewrites both (see the patcher's docstring for the exact technique).

## 2. Transport

* HTTPS (plain HTTP also works: the app has no network security config forbidding it).
* JSON with Newtonsoft.Json defaults: **PascalCase** property names, enums as **integers**,
  dates as ISO 8601 (`2026-12-19T10:15:30.123Z`; offsets accepted), `null` for missing values.
* Timeout 10 000 ms (30 000 ms for `VersionTracking/CheckForClientUpdates`).
* Paths are case-insensitive in practice (the app mixes `core/Devices` and `core/devices`).

### Headers sent on every request

| Header | Value |
|---|---|
| `BeUno-Api-Key` | `86c995e5e0f54e72a0b35562d231e327` (constant `Config.ApiKey`) |
| `AppId` | `dc0ca7f5-7ce9-4b8e-8cd5-895155d5c472` |
| `Client` | `Android` |
| `ClientVersion` | app version, e.g. `1.0.0.20250331` |
| `ClientOS` | Android version |
| `Accept` | `application/json` |
| `Authorization` | `Bearer <access token>` once logged in |

Other constants found: App Center iOS key `fe3c430c-3b00-452d-a710-0336d4986fb2` (telemetry,
unreachable today, harmless).

## 3. Authentication

1. `POST core/Authentication/Login` with `{Email, Password}` → `LoginResponseModel`.
2. The app stores `Token` (access) and `RefreshToken` in Xamarin.Essentials `SecureStorage`
   and sends `Authorization: Bearer <Token>`.
3. On 401 it calls `GET core/Authentication/refresh/{userId}` with header
   `RefreshToken: <refresh token>` → `TokensInfo`; on failure it logs out.
4. Google / Facebook / Apple sign-in go through `external-auth` endpoints, which validate
   provider tokens server-side. **Not supported by the self-hosted server** (needs the original
   OAuth client secrets); use e-mail + password.

`GET core/apps/{AppId}` is a "license check" called at start-up: any 2xx means OK.

## 4. Endpoints

`{id}` = device id (implant UID, 16 hex chars, MSB first, e.g. `E004015053494D55`) or GUID.

### Authentication — `core/Authentication/...`

| Method | Path | Body | Response |
|---|---|---|---|
| POST | `Register` | `RegisterModel` | `UserInfoResponseModel`; **409** if e-mail exists |
| POST | `Login` | `LoginModel` | `LoginResponseModel`; 401 bad credentials |
| POST | `verify` | `AccountVerificationModel` | 200 |
| GET | `verify/regenerate/{userId}` | – | 200 (new code sent by mail) |
| GET | `refresh/{userId}` | header `RefreshToken` | `TokensInfo` |
| POST | `request-password-reset` | `RequestPasswordResetModel` | 200 |
| POST | `reset-password/verify` | `VerifyPasswordResetModel` | `ResetPasswordToken` |
| POST | `reset-password` | `ResetPasswordModel` | 200 |
| POST | `external-auth` | `ExternalLoginModel` | `LoginResponseModel` |
| POST | `external-auth/request-link` | `RequestLinkExternalLoginModel` | 200 |
| POST | `external-auth/link` | `LinkExternalLoginModel` | `LoginResponseModel` |
| POST | `external-auth/link-apple` | (iOS) | `LoginResponseModel` |

### Users

| Method | Path | Response |
|---|---|---|
| GET | `core/Users` | `UserInfoResponseModel` |
| DELETE | `core/Users` | 200 (account deletion) |

### Devices (implants)

| Method | Path | Body | Response |
|---|---|---|---|
| GET | `core/Devices` | – | `[Device]` |
| GET | `core/Devices/{id}` | – | `Device`; 404 |
| POST | `core/Devices/` | `Device` | `Device`; **409** already registered |
| PUT | `core/Devices/{id}` | `Device` | `Device` (update) |
| PUT | `core/Devices/{id}` | none | "delete" in BeUno.Core (`DeleteDeviceAsync` uses PUT) |
| DELETE | `core/devices/{id}` | – | 200 (BeUno.dll) |

The app refuses to read an implant that is not in the user's device list:
*"This is not one of your registered devices."*

### Temperatures

| Method | Path | Body | Response |
|---|---|---|---|
| GET | `core/Temperatures` | – | `[Temperature]` |
| GET | `core/Temperatures/{guid}` | – | `Temperature` |
| GET | `core/Temperatures/last` | – | `Temperature` |
| GET | `core/Temperatures/device/{id}` | – | `[Temperature]` |
| GET | `core/Temperatures/device/{id}/last` | – | `Temperature` |
| GET | `core/Temperatures/periods/{DayPeriods}` | – | `{ "<period name>": [Temperature] }` |
| GET | `core/Temperatures/device/{id}/{DayPeriods}` | – | same dictionary |
| GET | `core/Temperatures/baseline/{id}` | – | `[PeriodInfo]` |
| GET | `core/Temperatures/baseline/{id}/{DayPeriods}` | – | `PeriodInfo` |
| POST | `core/Temperatures` | `Temperature` | `PostTemperatureResult` |
| POST | `core/Temperatures/sync` | `[Temperature]` | `SyncTemperaturesResult` |
| PUT | `core/Temperatures/{guid}` | `Temperature` | 200 |
| DELETE | `core/Temperatures/{guid}` | – | 200 |
| DELETE | `Temperatures/{guid}` | – | 200 (BeUno.dll forgets the `core/` prefix: app bug, serve both) |

**EstimatedValue**: the app posts `EstimatedValue = -2147483648.0` (sentinel) and the server
computes the estimate (presumably core temperature from the subcutaneous reading). The original
algorithm is unknown; the self-hosted server uses `RawValue + LIBRETEMP_ESTIMATE_OFFSET`.

### Reading errors

| Method | Path | Body | Response |
|---|---|---|---|
| POST | `core/Errors` | `ReadingError` | 200 |
| POST | `core/Errors/sync` | `[ReadingError]` | `SyncErrorsResult` |

### App services (`BackendServiceEndpoint`, BeUno.dll)

| Method | Path | Response |
|---|---|---|
| GET | `VersionTracking/CheckForClientUpdates` | `ClientVersionTrackingInfo` |
| GET | `news-and-tips/Posts`, `Posts/{id}`, `Categories`, `posts/with-categories`, `categories/{id}/posts`, `posts/{id}/categories` | `[Post]`, `[Category]`, ... |
| PUT | `notifications/installations` | `DeviceInstallation` → 200 |
| GET | `notifications/installations/{id}` | `bool` |
| DELETE | `notifications/installations/{id}` | 200 |

Not a network call: `WebApiService.GetLatestDeviceConfig()` is hard-coded
(`LatestVersion = "1.0.1"` plus an implant configuration command script). The settings page
runs `System.Version.Parse(Device.ConfigVersion)`, so **a device whose `ConfigVersion` is null
or not `x.y[.z]` crashes the app**; the self-hosted server normalises it to `1.0.1`.

### HTTP status codes the app handles

200, 204, 401 (refresh then logout), 404, 409 (register: e-mail or device already exists).

## 5. Models

```text
LoginModel                 { Email, Password }
LoginResponseModel         { UserInfo: UserInfoResponseModel, ConsentRevoked: bool, Token,
                             ExpirationDate?, RefreshToken, RefreshTokenExpirationDate? }
RegisterModel              { Email, Password, ConfirmPassword }
ExternalLoginModel         { Provider, ProviderKey, Token }
RequestLinkExternalLoginModel { Provider, ProviderKey, Email, Token }
LinkExternalLoginModel     { Provider, ProviderKey, Email, VerificationCode: int, Token }
AccountVerificationModel   { UserId, Code: int }
UserInfoResponseModel      { UserId, UserName, Email, EmailConfirmed: bool, RegistrationDate, UserRoles: [string] }
RequestPasswordResetModel  { Email }
VerifyPasswordResetModel   { Email, VerificationCode: int }
ResetPasswordModel         { Email, ResetToken, NewPassword, ConfirmPassword }
ResetPasswordToken         { ResetToken }
TokensInfo                 { AccessTokenExpiration?, RefreshTokenExpiration, AccessToken, RefreshToken }

Device                     { Id, TagType: int, Location: int, Name, ConfigVersion, MaxCapacity: int,
                             StartDate, EndDate?, UserId, AnimalId }
Temperature                { Id: guid, RawValue: double, EstimatedValue: double, Latitude?, Longitude?,
                             OutdoorTemperature?, Date, TimeZoneId, MoodTags: int, ActivityTags: int,
                             LocationTags: int, Notes, DeviceId,
                             Simulated: bool }   # LibreTemp server only: virtual-implant reading
PostTemperatureResult      { Temperature, PeriodInfo }
PeriodInfo                 { DayPeriod: int, CurrentRecords: int, MinRecords: int, Progress: float,
                             AverageTemperature, LowerBound, UpperBound }
SyncTemperaturesResult     { TemperaturesSynced: [Temperature], Errors: {int: string} }
ReadingError               { Id, Code: int, Message, Date, SensorType: int, DeviceId }
SyncErrorsResult           { ErrorsSynced: [ReadingError], Errors: {int: string} }

ClientVersionTrackingInfo  { LatestVersion, UpdateAvailable: bool, IsDeprecated: bool }
Category                   { Id, Name, Position, IsVisible }
Post                       { Id, Title, Description, HtmlDescription, Date, ImageURL, IsVisible, Position }
DeviceInstallation         { InstallationId, Platform, PushChannel, Tags: [string] }
```

### Enums

| Enum | Values |
|---|---|
| `TagType` | ISO_15693 = 0, ISO_14443 = 1 |
| `Location` | CUSTOM = 0, ARM = 1, CHEST = 2, ABDOMEN = 3 |
| `SensorType` | NONE = 0, TEMPERATURE = 1 |
| `DayPeriods` (flags) | None = 0, Morning = 1, Day = 2, Afternoon = 4, Evening = 8, Night = 16, All = 31 |
| `TemperatureStatus` | LOW = 0, AVERAGE = 1, HIGH = 2 |
| Mood / Activity / Location tags | bit flags 1 … 2048 (see `work/dump/core.models.clean.txt`) |

Day periods (local time): 06–09 Morning, 09–12 Day, 12–18 Afternoon, 18–22 Evening, otherwise
Night. A period's baseline needs `MinRecords` = 3 readings.

Status thresholds used by the app on `RawValue`: < 35 very low, < 36.5 low, < 37.8 normal,
< 42.5 high, otherwise out of range. A valid reading is 0–60 °C.

Error codes (`ReadingError.Code`): 0, 1, 2, 100–102, 200–207, 300–309, 400–404, 500
(500 = `TEMP_CONVERSION_ERROR`, sensor returned 0x8000).

## 6. Typical session (as replayed by `server/smoke_test.py`)

```text
GET  core/apps/{AppId}                         license check
PUT  notifications/installations               push registration (ignored)
POST core/Authentication/Login                 -> Token, RefreshToken
GET  core/Devices                              registered implants
GET  core/Temperatures                         history
GET  core/Temperatures/baseline/{deviceId}     personalisation progress
... scan ...
POST core/Temperatures                         -> PostTemperatureResult (estimate + period)
POST core/Temperatures/sync                    readings taken offline
```
