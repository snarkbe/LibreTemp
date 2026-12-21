# BeUno patches for Morphe

[Morphe](https://github.com/MorpheApp/morphe-patcher) patches for the original BeUno app
(`com.dsruptive2.BeUno`, version `1.0.0.20250331`). Bundle: `BeUno patches 1.0.0.mpp` (GitHub release).

| Patch | Default | Option | What it does |
|---|---|---|---|
| **Self-hosted backend** | on | `serverUrl` (required), e.g. `https://beuno.example.com/` | Replaces `https://api.beuno.es/` in `BeUno.Core.dll` (`CloudService.GetUri`) and `BeUno.dll` (`Config..cctor`) |
| **Change package name** | on | `packageName`, default `be.libreuno.selfhost` | Renames the package and the content provider authorities |
| **Disable debug mode** | on | — | Sets `android:debuggable` to false (removes the 16 KB page-size warning) |

The app is Xamarin: its logic is in .NET assemblies, not in dex, so there are no fingerprints.
*Self-hosted backend* edits the #US string heap of the two assemblies in place and re-points `ldstr`
tokens (see `backend/UserStrings.kt`). It checks every string and IL sequence it changes and fails
with "unknown app build" on another version.

## Build

```bash
./gradlew buildAndroid --offline     # with a filled Gradle cache
```

Without the cache: set `GITHUB_TOKEN` (`read:packages`) and drop `--offline`. Output:
`patches/build/libs/patches-<version>.mpp`; `./gradlew generatePatchesList` updates `patches-list.json`.
Version: `version` in `gradle.properties`.

## Test

```bash
cd ../harness
./gradlew run --offline --args="<mpp> <input.apk> <output.apk> serverUrl=https://beuno.example.com/"
```

The harness prints OK/FAIL per patch and writes an unsigned APK (Morphe Manager signs it).

## License

GPL-3.0 (this folder is derived from the Morphe patches template): see `LICENSE` and `NOTICE`.
