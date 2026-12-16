# PhotoSlim: Phase 1 findings, architecture, and Phase 2–3 plan

## Context
You want the stock Vivo/iQOO camera to keep saving JPEGs in `DCIM/Camera`, and an HEIC copy of each one to appear in `DCIM/PhotoSlim` without you opening the app. Originals are never touched. The project folder `C:\Users\nsriman\Desktop\androidApps\PhotoSlim` is empty, with no git. The SDK is installed (platforms 34–37, build-tools 36/37, Android Studio JBR = JDK 25). No device was connected to adb when I checked.

This plan records Phase 1 (investigation), proposes the architecture, and describes Phases 2 and 3 in detail. Phases 4–6 are outlined only. We stop after each phase so you can validate on the phone.

Decisions you made:
- **Ultra HDR and motion photos:** convert them and flag "HDR/motion lost" in History.
- **Notification:** background jobs by default. An optional **Reliable mode** toggle runs an always-on service with a silent notification.

---

## Phase 1 findings

### Reference repos
| Repo | License | What to reuse | What to avoid |
|---|---|---|---|
| MarvinDi/media-optimizer | **Apache-2.0** (reusable; keep the notice in reused files) | The `HeifWriter` encode pattern (`ImageRepository.encodeHeif`: `INPUT_MODE_BITMAP`, `setQuality`, `setMaxImages(1)`, `addExifData(0, block…)`, `stop(timeout)`, `close`). `ExifHelper.extractJpegExifBlock` pulls the raw APP1 block out of the JPEG. The MediaStore publish pattern uses `IS_PENDING`, `RELATIVE_PATH`, `image/heic`, `DATE_TAKEN`, and deletes the row on failure. | It **silently falls back to JPEG** when the HEIF encode fails, which breaks your rule. It has no background execution (it uses a viewModelScope loop) and no OOM guard. Its hand-built TIFF writes GPS as ASCII, and it parses DATE_TAKEN in local time. |
| adegard/ImageCompressor | README says "MIT", but there is **no LICENSE file**, so treat the code as not reusable | Ideas only. It runs a dataSync FGS from a button and uses SAF. | It **deletes originals before the output is safe**, has no retry, no detection, no HEIC (WebP only), and leaves stray legacy permissions. |

Neither repo detects new photos automatically, so we build that part ourselves.

### Verified APIs and versions (Dec 2026)
- `androidx.heifwriter:heifwriter:**1.2.0**`. This is newer than the 1.1.0 in your brief; it adds `setEncoderPreference` and fixes EXIF bounds and color aspects. `addExifData` needs a block that **starts with `Exif\0\0` followed by the TIFF header**. `setGridEnabled` is on by default, which handles 50 MP frames. `build()` throws `IOException` when no codec is available.
- `androidx.exifinterface:exifinterface:**1.4.2**`. It reads HEIC; **writing HEIC via `saveAttributes` is not supported**. So EXIF must go in through `HeifWriter.addExifData`, as Media Optimizer does.
- `androidx.work:work-runtime:**2.12.0**`. The `-ktx` artifact has been empty since 2.9, so depend on `work-runtime`. `Constraints.Builder.addContentUriTrigger` wraps JobScheduler's content trigger.
- Room **2.8.5**, Kotlin **2.5.0**, AGP **9.5.x** (needs Gradle 9.6, JDK 17+), material3 1.5.0, compileSdk/targetSdk **36**, minSdk **29** (needed for scoped storage, `RELATIVE_PATH` and `IS_PENDING`; HeifWriter needs 28+). I'll pin the Compose BOM to the latest stable at project creation.

### Platform limitations to design around
1. **HDR and motion data is lost.** HeifWriter encodes an SDR bitmap. Ultra HDR gain maps and the motion-photo video are dropped. We detect these (XMP `GContainer`/`hdrgm`, `MotionPhoto`, or the `Bitmap.hasGainmap()` API 34+) and flag them.
2. **Color space.** HeifWriter's bitmap path goes through GL. A Display-P3 JPEG may lose its ICC profile and look less saturated. Phase 2 measures this. If it happens, we look at `setEncoderPreference` or converting to sRGB first.
3. **GPS redaction.** Without `ACCESS_MEDIA_LOCATION` plus `MediaStore.setRequireOriginal(uri)`, the stream we read has GPS stripped.
4. **Partial photo access.** On Android 14+, "Select photos" access hides new captures, so the app requires **full** `READ_MEDIA_IMAGES` and shows a warning when access is partial.
5. **Foreground service limits.** On target 35+, `dataSync` FGS is limited to 6 h per day and cannot start from `BOOT_COMPLETED`. Reliable mode therefore uses FGS type **`specialUse`**: no timeout, which is fine for a sideloaded personal app. Conversion workers use `mediaProcessing` (API 35+) or `dataSync` below that.
6. **Vivo/iQOO OriginOS.** Background power control and Autostart must be allowed manually (see below). Content-trigger jobs may be delayed when the app is restricted, which is why Reliable mode exists.
7. **No HEVC encoder.** If the encoder is missing, the dashboard reports "HEIC unsupported" and conversions fail with a reason. We never fall back to another format.

---

## Architecture

Single `:app` module. Packages give modularity without multi-module overhead.

```
com.photoslim
 ├─ convert/   HeicEncoder, ExifBlock (extract + patch), JpegInspector (EOI, HDR/motion flags), OutputVerifier
 ├─ media/     CameraSource (MediaStore query of DCIM/Camera JPEGs), OutputPublisher (pending insert → copy → publish), CollisionNamer
 ├─ detect/    TriggerScheduler (content-URI work), CameraObserver (ContentObserver, Reliable mode), WatchService (specialUse FGS), BootReceiver
 ├─ work/      ScanWorker (single funnel), ConvertWorker, PeriodicReconcile
 ├─ data/      Room: ConversionEntity (sourceMediaId UNIQUE, name, sizes, status, flags, error, timestamps), SettingsStore (DataStore)
 ├─ device/    CapabilityCheck (HEIC encoder present), BatteryGuidance (Vivo intents and fallbacks)
 └─ ui/        Dashboard, Settings, History (Compose, one Activity)
```

**One funnel prevents duplicates.** Every detection source does one thing: enqueue unique work `"scan"` with `ExistingWorkPolicy.APPEND_OR_REPLACE`. The sources are the content trigger, Reliable-mode observer, 15-min periodic reconcile, app start, and boot. `ScanWorker` then:
1. Queries MediaStore for `RELATIVE_PATH LIKE 'DCIM/Camera/%'`, `MIME_TYPE='image/jpeg'`, `IS_PENDING=0`. Only JPEGs from Camera are read, so our HEICs are never re-scanned.
2. Skips any `_ID` already in Room with status DONE or IN_PROGRESS. The `(sourceMediaId, size, dateModified)` key also catches an edited source.
3. Checks the file is complete: `DATE_ADDED` older than 3 s, size stable across two reads 1.5 s apart, the JPEG ends with the `FFD9` EOI marker, and `BitmapFactory` decodes its bounds. Failures stay PENDING and are retried on the next scan, not marked failed.
4. Inserts a Room row (IN_PROGRESS) and converts the files sequentially, one at a time to bound memory, as an expedited job with ForegroundInfo.
5. Re-arms the content-URI trigger work, which is one-shot.

**Conversion steps** (`ConvertWorker` / `HeicEncoder`):
1. Check free space with `StatFs`: at least 3× the source size, or fail with "insufficient storage".
2. Open the source with `setRequireOriginal`, then read the raw EXIF APP1 block (adapted from Media Optimizer's `extractJpegExifBlock`, Apache-2.0 header kept).
3. Decode with `ImageDecoder` at full resolution with `ALLOCATOR_SOFTWARE` and no resize; it applies EXIF rotation, so the pixels come out upright. Odd dimensions are left as they are; HeifWriter handles them with grid tiles. Phase 2 verifies this rather than scaling as Media Optimizer does.
4. Patch the EXIF block in place: Orientation is set to 1, since the pixels are already upright. If "Preserve GPS" is off, zero out the GPS IFD and its pointer. Everything else, including MakerNote, passes through unchanged.
5. Encode with HeifWriter (quality 85/90/95, grid on) to a temp file in `cacheDir`, then call `stop(timeout)`.
6. Verify the output: `ImageDecoder` decodes it, its dimensions equal the source's displayed dimensions, `ExifInterface` reads `DateTimeOriginal` back, and its size is greater than 0.
7. Publish: insert into MediaStore with `DCIM/PhotoSlim/`, `<base>.heic` (using `_1`, `_2`… on collision, checked by MediaStore query), `image/heic`, `DATE_TAKEN` from the source, and `IS_PENDING=1`. Copy the temp file in, then set `IS_PENDING=0`. On any failure, delete the pending row and the temp file.
8. Mark the Room row DONE with sizes and flags (HDR lost, motion lost). Errors are recorded with a message, and WorkManager retries with backoff (3 attempts, then FAILED).

**Process death.** A row left IN_PROGRESS for more than 10 min is reset to PENDING by the next scan. Nothing is visible until `IS_PENDING=0`, so partial output never shows up in the gallery.

**Permissions:** `READ_MEDIA_IMAGES`, `ACCESS_MEDIA_LOCATION`, `POST_NOTIFICATIONS`, `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_SPECIAL_USE`, `FOREGROUND_SERVICE_MEDIA_PROCESSING`, `FOREGROUND_SERVICE_DATA_SYNC`, `RECEIVE_BOOT_COMPLETED`, `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`. **No** `MANAGE_EXTERNAL_STORAGE`, and no hidden APIs.

**Device setup for iQOO Neo 10** (shown in-app under Settings → Battery guidance, and written into README):
- Settings → Battery → Background power control (or High background power usage) → PhotoSlim → **Allow**
- Settings → Apps → Autostart → PhotoSlim **on**
- Battery-optimization exemption through the system dialog
- Lock the app in recents (drag down or tap the lock)
- Grant full photo access, not "Select photos"
- In Google Photos → Backup → device folders, enable **PhotoSlim**. Optionally disable Camera backup later; that is your choice, and the app never does it.

---

## Phase-by-phase execution

### Phase 2: conversion prototype (first build after approval)
Scaffold the project: Gradle wrapper, version catalog, Compose, and package `com.photoslim`. Then implement `convert/` and `media/OutputPublisher` only, with a debug screen that has **"Pick a JPEG → Convert"** (photo picker) and **"Convert latest Camera photo"**. It shows source and output size, dimensions, encode time, HEIC encoder name, EXIF tags read back, and the HDR/motion flags.
- Unit tests (JVM): the EXIF block extract/patch (orientation, GPS strip, header validity), the collision namer, and JPEG EOI detection.
- Instrumented test: encode a bundled sample JPEG, decode the HEIC, and assert dimensions and EXIF.
- On the phone: convert normal, portrait, night, HDR and 50 MP shots at 85, 90 and 95. Pull both files with `adb pull` and compare at 100% zoom on PC. Check color (P3), skin, hair and foliage, plus the GPS and date shown in Google Photos and Gallery.

### Phase 3: automatic detection
Add `ScanWorker`, Room, the content-URI trigger, periodic reconcile, the app-start scan, and the dedupe/stability rules above. Test: take 10 photos in quick succession and in burst, then confirm exactly 10 HEICs and no duplicates. Kill the app (`adb shell am kill`) mid-batch and confirm it recovers.

### Phase 4: reliability
Add Reliable mode (`specialUse` FGS + ContentObserver), the BootReceiver, the battery guidance screen, and the HEIC capability check. Test with the screen off for 30 min, after a reboot, and after swiping the app from recents.

### Phase 5: UI
Build the Dashboard (status, detected/converted/failed counts, original vs HEIC bytes, saved space), Settings (DataStore), and History (Room paging list).

### Phase 6: real-device acceptance
Take a photo with Vivo Camera, lock the phone, and check that the HEIC appears in `DCIM/PhotoSlim` and in Google Photos with no interaction. Also run repeated captures over a day.

## Verification (per phase)
- `gradlew :app:testDebugUnitTest` and `:app:connectedDebugAndroidTest` with the iQOO connected over USB debugging
- `adb shell content query --uri content://media/external/images/media --projection _display_name:relative_path:mime_type:_size --where "relative_path='DCIM/PhotoSlim/'"` confirms MIME and path
- `adb logcat -s PhotoSlim` for the failure log, and `adb shell dumpsys jobscheduler | findstr photoslim` for trigger jobs
- Side-by-side visual comparison of pulled JPEG and HEIC files on PC

**Needed from you for Phase 2:** connect the iQOO Neo 10 with USB debugging enabled (no device was detected).
