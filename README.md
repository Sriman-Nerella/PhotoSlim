# PhotoSlim

Personal Android utility. It converts the JPEGs saved by the stock Vivo/iQOO camera in `DCIM/Camera` into HEIC copies in `DCIM/PhotoSlim`. Originals are never modified or deleted.

The full Phase 1 findings and architecture are in [docs/PLAN.md](docs/PLAN.md).

## Status: Phase 2 (conversion prototype)

The app currently opens a debug screen with these features:
- It shows the HEIC/HEVC encoder the device offers.
- It lists the latest 30 JPEGs from `DCIM/Camera`. Tap one to convert it.
- You can choose quality 85, 90 or 95, and turn "Preserve GPS" on or off.
- After each conversion it shows the size before and after, the dimensions, the encode time, the EXIF read back from the HEIC, and notes (Ultra HDR or motion data lost, colour space converted, GPS redacted).

Automatic detection is not built yet (Phase 3).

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

## iQOO / Vivo background setup (needed from Phase 3 on)
- Settings → Battery → Background power control (or "High background power usage") → PhotoSlim → **Allow**
- Settings → Apps → Autostart → PhotoSlim **on**
- Allow the battery-optimization exemption when the app asks
- Lock PhotoSlim in Recents
- Google Photos → Backup → Device folders → enable **PhotoSlim**

## Third-party code
`ExifBlock.extractFromJpeg` and the `HeicEncoder` call sequence are adapted from [MarvinDi/media-optimizer](https://github.com/MarvinDi/media-optimizer), which is licensed under Apache License 2.0. The attribution is kept in those files.
