# AGENTS.md — PhotoSlim

Read this before changing anything. It records how the app works and what was learned on the real device. `README.md` is the user-facing overview and `docs/PLAN.md` holds the original Phase 1 research. If this file disagrees with the code, the code wins: fix this file.

## What the app is

PhotoSlim is a personal Android app (Kotlin, Jetpack Compose, single `:app` module) for one phone: an **iQOO Neo 10 (model I2405), Android 17 / API 37, OriginOS 7**, Qualcomm, with the HEIC encoder `c2.qti.heic.encoder`.

The stock Vivo Camera saves JPEGs in `DCIM/Camera/`. PhotoSlim automatically converts each new one into a HEIC copy in `DCIM/PhotoSlim/`, in the background.

Status (2026-12-16): all six phases are done and were accepted by the user on the phone. Later additions:
- screen-off-only conversion
- Pause
- a code-review cleanup

## Hard rules (the user's requirements; do not break them)

1. **Never modify or delete an original.** Camera files are only read.
2. **HEIC only.** Never fall back to JPEG, WebP or any other format. If encoding fails, record the failure and save nothing.
3. **No duplicates.** There is one HEIC per photo. When the camera replaces a photo, its HEIC is overwritten in place (same name, same MediaStore row), never saved again as `_1`.
4. **Keep the resolution and the metadata.** EXIF is copied as a raw block. Orientation is set to 1 because the pixels are decoded upright. GPS is kept unless the user turns it off.
5. **Quality** is 85, 90 or 95, default 90.
6. **Only photos added after auto-convert was first enabled** (`watermarkSec`) are converted. Never bulk-convert the existing library.
7. **Half-written output is never visible.** Writes go to a row with `IS_PENDING=1`, and the row is deleted on failure.
8. **Ultra HDR and motion photos are converted anyway.** The lost gain map or video is noted in History.

## Device facts learned the hard way (iQOO / Vivo)

- **Vivo JPEG trailer:** Vivo appends a proprietary trailer (several MB, containing `streaminfo`) after the primary JPEG's EOI. "Complete" therefore means the *primary image's* end marker (`JpegInspector.primaryImageEnd`), not the end of the file.
- **Quick version, then processed version:** Vivo saves a quick ~1 MB JPEG first, then overwrites the same file with the processed 4–10 MB version. This happens anywhere from 2 seconds to several minutes later, and Vivo resets the modified time to the shot time.
  - The quick version has no `streaminfo`. Some final versions don't either, depending on the camera mode.
  - The scanner holds a fresh photo without `streaminfo` for up to 60 s.
  - Each conversion records `seenSize` and `seenModifiedSec`. If either changes within 24 h, the HEIC is redone in place.
- **Thermal hold:** `vpt_thermal` holds JobScheduler/WorkManager jobs while the phone is warm, for minutes. This is why **Reliable mode** exists: an always-on `specialUse` foreground service with a ContentObserver.
- **Late boot broadcast:** `BOOT_COMPLETED` is delivered about 5 minutes after boot, through a serial queue.
- **Force-stop:** force-stopping the app cancels its jobs until it is next opened.
- **Hidden logs:** OriginOS hides third-party logcat output. Read the app's state directly (see Debugging).
- **Photo access:** Android 14+ "Select photos" (partial) access hides new captures. The app needs full `READ_MEDIA_IMAGES`.
- **GPS:** keeping GPS needs `ACCESS_MEDIA_LOCATION` plus `MediaStore.setRequireOriginal()` when reading.

## How it works (code map, under `app/src/main/java/com/photoslim/`)

Detection sources:
- content-URI trigger
- 15-min periodic reconcile
- app start
- boot or app update
- the Reliable-mode observer
- screen-off (Reliable mode)
- resume after a pause

Every source ends in `Scheduler.requestScan`, a single unique WorkManager chain, or in `Scanner.scan` directly from `WatchService`. Scans are idempotent and serialized by a mutex.

| Package | Role |
|---|---|
| `convert/` | `Converter` (one JPEG to one HEIC: space check, read, inspect, EXIF, decode with `ImageDecoder` to sRGB, encode, verify, publish), `HeicEncoder` (HeifWriter, bitmap mode, grid on), `ExifBlock` (pure-Kotlin EXIF patching: orientation, GPS strip), `JpegInspector` (primary end, trailer, HDR/motion, `streaminfo`), `OutputVerifier`, `HeicCapability` |
| `media/` | `CameraSource` (MediaStore queries: `DCIM/Camera/`, `image/jpeg` only), `OutputPublisher` (publish / replace / find), `CollisionNamer` |
| `work/` | `Scanner` (the scan loop), `ScanPolicy` (**pure decision rules, unit-tested**: PROCESS, REDO, WAIT or SKIP; the 60 s hold; backoff; the `gate` for pause and screen; the `scanFrom` window), `ConversionRunner` (DB claim, then convert under `NonCancellable`, then record), `Scheduler`, `ScanWorker`, `KickWorker`, `PauseControl` |
| `detect/` | `WatchService` (Reliable mode, notification id 1002, Pause/Resume actions), `BootReceiver`, `PauseReceiver`, `PauseTileService` (Quick Settings tile) |
| `data/` | Room `photoslim.db` v2 (`ConversionRecord` keyed by MediaStore `_ID`; auto-migration 1→2; schemas in `app/schemas/`), `Settings` (SharedPreferences `photoslim` via property delegates; **keep the key names stable**) |
| `ui/` | Compose: `MainActivity` (tabs: Dashboard, History, Settings, plus a Tools sub-screen), `MainViewModel`, one file per screen, `Common.kt` (formatting, thumbnails) |
| `check/` | `AcceptanceCheck`: compares every converted photo with its HEIC (resolution, date, make/model, GPS, location, duplicates). Run it from Settings → Tools; the report is written to `files/acceptance.txt` |
| `device/`, `util/` | Vivo battery shortcuts; permissions; `TAG`; `startOfToday()` |

Key behaviours:
- **Statuses:** a record is `PENDING`, `IN_PROGRESS`, `DONE` or `FAILED`.
  - Retryable failures back off 30 s, then 2 min, then 10 min, and become `FAILED` after 3 attempts.
  - An `IN_PROGRESS` record older than 10 min is taken over.
- **Recovery after a crash:** a retry that finds an already-published HEIC adopts it, so a crash can't create a duplicate.
- **Screen-off only** (default on): conversions wait until the screen is off and stop between photos when it turns on. "Convert now" (scan reason `manual`) ignores both the pause and the screen rule.
- **Scan window:** scans start at `max(watermarkSec, scanFromSec)`. `scanFromSec` only moves forward, to the oldest unfinished photo or 24 h back, whichever is earlier. This keeps scans small as the library grows.
- **History badges** are found by looking for words in the conversion notes ("HDR", "Motion photo", "GPS removed"). If you change a note's wording in `Converter`, update `HistoryScreen.badges()`.

## Build and test (Windows dev machine)

- **JDK:** Android Studio's JBR. `$env:JAVA_HOME="C:\Program Files\Android\Android Studio2\jbr"`
- **Toolchain:** Gradle wrapper 9.6.0, AGP 9.5.3 with built-in Kotlin, KSP, Room 2.8, WorkManager 2.12, `androidx.heifwriter` 1.2.0, Compose BOM 2026.04.01. Versions are in `gradle/libs.versions.toml`.
- **SDK levels:** compileSdk and targetSdk 36, minSdk 29.
- **Gradle memory:** the heap may use up to 6 GB (`gradle.properties`); the user approved this.
- **Commands:**
  - Unit tests (JVM, 34 tests, all must pass): `.\gradlew.bat :app:testDebugUnitTest`
  - Install on the connected phone: `.\gradlew.bat :app:installDebug`
  - Device test: `:app:connectedDebugAndroidTest`. **Warning: it uninstalls the app afterwards, which wipes its history and settings.** Run it only if the user agrees, then reinstall with `installDebug`.
- **adb:** it is at `$LOCALAPPDATA/Android/Sdk/platform-tools/adb.exe`.
  - In Git Bash, `export MSYS_NO_PATHCONV=1` first, or device paths get mangled.
  - PowerShell breaks `adb shell` quoting, so use Bash for adb.
- **Encoding:** PowerShell 5's `Set-Content -Encoding utf8` writes a BOM. Don't use it on source files.

## Debugging on the phone (no logcat on OriginOS)

```bash
export MSYS_NO_PATHCONV=1; ADB="$LOCALAPPDATA/Android/Sdk/platform-tools/adb.exe"
"$ADB" shell run-as com.photoslim cat shared_prefs/photoslim.xml          # settings, last scan summary, waiting count
"$ADB" shell "run-as com.photoslim sqlite3 databases/photoslim.db \"select sourceName,status,attempts,revisions,error from conversions order by sourceDateAddedSec desc limit 20\""
"$ADB" shell run-as com.photoslim cat files/acceptance.txt                # last acceptance check
"$ADB" shell dumpsys jobscheduler | grep -A3 com.photoslim                  # job state, thermal restrictions
"$ADB" shell dumpsys activity services com.photoslim                        # is WatchService running
```

## Working with this user

- **Phases:** work in phases and validate each on the real phone before moving on. Commit and push after each phase or fix: `origin` is `https://github.com/Sriman-Nerella/PhotoSlim.git`, branch `main`, and the repo is SHA-1.
- **Changes on the phone:** accepting system dialogs and changing phone settings is the user's job. Don't tap through them.
- **Screenshots:** don't take screenshots while the user may be using the phone; they can capture private apps. Prefer reading the app's state over adb.
- **Device paths:** test photos may be deleted by the user at any time. A missing file is not a bug in PhotoSlim.
- **Scope:** keep changes scoped. The user prefers to stop and validate rather than add features speculatively.
