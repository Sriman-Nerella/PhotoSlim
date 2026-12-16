# PhotoSlim

Personal Android utility. It converts the JPEGs saved by the stock Vivo/iQOO camera in `DCIM/Camera` into HEIC copies in `DCIM/PhotoSlim`. Originals are never modified or deleted.

The full Phase 1 findings and architecture are in [docs/PLAN.md](docs/PLAN.md).

## Status: Phase 5 (UI) done

Phases 2–5 are working on an iQOO Neo 10 (Android 17, OriginOS 7). New photos convert automatically. The app has three tabs:

- **Dashboard:** status with the on/off switch, storage saved, today/converted/pending/failed counts, the latest conversion, and items that need attention.
- **History:** filter by All, Converted, Failed or Pending; thumbnails; badges (HDR lost, Motion lost, Redone, No GPS); tap a row for details, Open HEIC, and Retry on failures.
- **Screen-off conversion** (on by default): new photos are noted while the phone is in use and converted when the screen turns off, so HEICs never appear while you are showing or browsing photos. "Convert now" on the Dashboard converts straight away.
- **Pause** for 1 h, 3 h or until resumed: from the Dashboard, the Reliable-mode notification ("Pause 3 h" / "Resume"), or the PhotoSlim Quick Settings tile. Photos taken while paused are converted afterwards.
- **Settings:** quality 85/90/95, keep GPS, Reliable mode, start after reboot, Vivo background setup, About, and a manual-convert tool.

Phase 6 (real-device acceptance) is next.

### How new photos are detected
Every source below ends in one scan (`work/Scanner.kt`). A Room history row per photo (MediaStore id) means a photo is never converted twice.

| Source | When it fires | Measured on iQOO Neo 10 |
|---|---|---|
| Reliable mode (`detect/WatchService`, specialUse FGS + ContentObserver) | ~2 s after any image change | HEIC about 10 s after the shot, even while the phone is warm |
| MediaStore content-URI trigger (WorkManager/JobScheduler) | on image change | ~15 s after the shot. **Held back while the phone is warm** (Vivo `vpt_thermal`); converted about 1.5 min after the shot once cool |
| 15-minute periodic reconcile | every 15 min | safety net; also restarts Reliable mode if it was killed |
| App start, boot, app update (`detect/BootReceiver`) | on event | Vivo delivers `BOOT_COMPLETED` **about 5 min after boot** (serial queue); the boot scan then catches anything missed |

Photos taken before auto-convert was first switched on are left alone (watermark). Our own HEIC inserts are recognised and do not trigger scans.

### Reliability safeguards
- A photo is only converted when it is at least 3 s old, its size is stable for 1.5 s, and the primary JPEG has its end marker.
- Encoding, publishing and recording the result cannot be cancelled partway (so a job stopped for thermal reasons can't leave a duplicate). A retry first adopts an already-published HEIC.
- Retryable failures back off 30 s → 2 min → 10 min, then become FAILED. IN_PROGRESS rows older than 10 min (process killed) are taken over.
- **Vivo's late processing.** Vivo saves a quick ~1 MB JPEG about 1 s after the shot. It overwrites the same file with the processed 4–10 MB version anywhere from 2 s to several minutes later, and sets the modified time back to the shot time. PhotoSlim handles this in two ways:
  - A fresh JPEG without Vivo's `streaminfo` trailer waits up to 60 s for its final version.
  - Each conversion records the source's size and modified time. If either changes within 24 h, the HEIC is redone from the new file and overwritten in place (same name and gallery entry; History shows "redone ×N").
- No HEIC encoder: scans stop and report it. Photos are never marked failed and never saved in another format.

### Debugging on Vivo
OriginOS hides third-party app logs, so read the app's state with:
```powershell
adb shell run-as com.photoslim cat shared_prefs/photoslim.xml
```
```powershell
adb shell "run-as com.photoslim sqlite3 databases/photoslim.db 'select sourceName,status,attempts,outputName from conversions order by updatedAt desc limit 10'"
```
```powershell
adb shell dumpsys jobscheduler com.photoslim
```

### Conversion pipeline (`app/src/main/java/com/photoslim/convert`)
1. Check free space: at least 3× the source size.
2. Read the original bytes with `MediaStore.setRequireOriginal`, so GPS is not redacted.
3. Run `JpegInspector`: check for the JPEG end marker, and detect Ultra HDR and motion photos.
4. `ExifBlock`: copy the raw EXIF APP1 block. Set Orientation to 1 (the pixels are decoded upright) and remove GPS if that setting is off. MakerNote and all other tags pass through byte for byte.
5. Decode with `ImageDecoder` at full resolution. Wide-gamut sources (Display P3) are converted to sRGB.
6. `HeicEncoder` encodes with `androidx.heifwriter` 1.2.0 (bitmap input, grid on) into a private temp file.
7. `OutputVerifier` checks that the Android decoder reads the file, that the dimensions are unchanged, and that the capture date is present.
8. `OutputPublisher` inserts the file into MediaStore as `DCIM/PhotoSlim/<name>.heic` with `image/heic`, using `IS_PENDING` until every byte is written. Name collisions get `_1`, `_2`, and so on.

If the HEIC encode fails, the conversion fails. It never falls back to another format.

## Build & test

```powershell
$env:JAVA_HOME="C:\Program Files\Android\Android Studio2\jbr"; .\gradlew.bat :app:testDebugUnitTest :app:assembleDebug
```

With the phone connected (USB debugging on):

```powershell
.\gradlew.bat :app:installDebug :app:connectedDebugAndroidTest
```

## Phase 2 checks on the iQOO Neo 10
1. Install, open PhotoSlim, and grant **full** photo access (not "Select photos") and media location.
2. Shoot normal, portrait, night, HDR and 50 MP photos with the Vivo Camera.
3. Convert each one at 85, 90 and 95. Before each run, delete the earlier output, or let collision naming add `_1`.
4. Pull the originals and outputs to compare at 100% zoom:
   ```powershell
   adb pull /sdcard/DCIM/Camera samples\camera
   ```
   ```powershell
   adb pull /sdcard/DCIM/PhotoSlim samples\heic
   ```
5. Compare skin, hair, foliage, night noise and colour saturation. Check the capture date, location and orientation in Google Photos and the Vivo Gallery.
6. Check the conversion log:
   ```powershell
   adb logcat -s PhotoSlim
   ```

## iQOO / Vivo background setup
The app's **Background setup** card links to each of these screens.
- Turn on **Reliable mode** in PhotoSlim (recommended: the only path not delayed when the phone is warm)
- Allow **unrestricted battery** (system dialog from the app). This lets the 15-minute check restart Reliable mode if Vivo kills it.
- Settings → Battery → Background power consumption (or "High background power usage") → PhotoSlim → **Allow**
- Settings → Apps → Autostart → PhotoSlim **on**
- Lock PhotoSlim in Recents
- Google Photos → Backup → Device folders → enable **PhotoSlim**

## Third-party code
`ExifBlock.extractFromJpeg` and the `HeicEncoder` call sequence are adapted from [MarvinDi/media-optimizer](https://github.com/MarvinDi/media-optimizer), which is licensed under Apache License 2.0. The attribution is kept in those files.
