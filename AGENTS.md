# PDDF (Android, Windows/PowerShell)

SDK min 36 / target 37. Use `.\gradlew.bat`, never `./gradlew` or POSIX commands. Stay inside the repo root.

## Architecture
- MVVM + UDF: ViewModel exposes one immutable `StateFlow<UiState>`; collect with `collectAsStateWithLifecycle()`; events go up via lambdas. UI → ViewModel → Repository → Room/SAF/Network.
- Never host `FragmentContainerView` inside a Compose `Dialog` (separate Window → `No view found for id`). Use an in-window overlay (`Box(Modifier.fillMaxSize().zIndex(100f))` + `BackHandler`).
- App theme must inherit `Theme.Material3.DayNight.NoActionBar` (`PdfViewerFragment` crashes with `InflateException` otherwise).

## Compose
- `modifier: Modifier = Modifier` is the first optional param. Pass state + lambdas to leaves, not ViewModels. Lazy lists need `key = {}`.
- No hardcoded strings: `stringResource()`, update both `values/strings.xml` and `values-zh-rTW/strings.xml`.
- A11y: decorative icons `contentDescription = null`; list actions get specific labels ("Delete ${item.name}"); toggles update their description.

## I/O
- ContentResolver, SAF and PDFBox run on `Dispatchers.IO`, never in composition.
- Wrap streams / `ParcelFileDescriptor` / `PDDocument` in `.use {}`.
- SAF overwrite: `openOutputStream(uri, "wt")`. Plain `"w"` leaves old trailing bytes and corrupts the PDF.

## Done = all pass
```powershell
$env:JAVA_HOME = "C:\Program Files\Android\Android Studio\jbr"; .\gradlew.bat :app:testDebugUnitTest :app:jacocoTestReport
```
For changes to UI flows, SAF, Fragment embedding, cache wipe or PDF rendering, JVM tests are not enough (they miss Dialog window, theme and SAF truncation bugs). Also run on emulator/device, require exit 0 and no logcat crashes, and embed the screenshots it produces in `walkthrough.md`:
```powershell
powershell.exe -ExecutionPolicy Bypass -File .\scripts\verify_pdf_viewer.ps1 -DeviceId emulator-5554 -ScreenshotDir "<brainDir>\e2e_screenshots"
```
