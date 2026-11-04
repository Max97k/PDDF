# Prevent Unintended Dual-Pane Screen Split in Landscape on Handheld Devices

* **Author:** Max97k
* **Status:** Draft
* **Date:** 2026-11-04

--------------------------------------------------------------------------------

## Overview

PDDF is an Android utility designed to decrypt and view password-protected PDF files securely. On handheld devices such as the Google Pixel 8 Pro, holding the phone horizontally (landscape orientation) inadvertently splits the primary decryption view into an adaptive two-pane layout intended for tablets.

This design document establishes the criteria and structural requirements to ensure handheld devices retain a cohesive, single-column workflow regardless of device rotation, restricting two-pane layouts strictly to large-screen hardware such as tablets and foldables in unfolded configurations.

## The Problem

In `PDFDecryptorScreen`, layout adaptability relies solely on `WindowWidthSizeClass.Expanded`.

Under Jetpack Compose WindowSizeClass specifications:
* `WindowWidthSizeClass.Expanded` activates when available display width is 840 dp or greater.
* Modern handhelds like the Pixel 8 Pro possess physical display dimensions (e.g., 1344 x 2992 px) that evaluate to roughly 997 dp width in landscape orientation.

As a result, rotating a Pixel 8 Pro into landscape causes the layout engine to classify the device as `Expanded`. The screen then renders an adaptive dual-pane layout:
* Left Pane: File selector button and selected document list / metadata card.
* Right Pane: Password input field and action execution controls.

On handheld screens, the vertical height in landscape is constrained (often less than 420 dp). Dividing the horizontal screen space in half causes severe UI element compression, forces extensive scrolling in both panes, obscures text fields when the virtual keyboard (IME) appears, and produces a disjointed user experience.

Although release `v0.9.6` addressed two-pane fragmentation inside `PdfViewerScreen`, the primary decryption entry point (`PDFDecryptorScreen`) remained unmodified.

## Goals

* Prevent handheld mobile phones from splitting the main decryption screen into a two-pane layout when tilted or rotated into landscape orientation.
* Preserve full-width single-column interaction on mobile phones across all physical orientations.
* Retain adaptive two-pane layouts exclusively for genuine large-screen form factors (such as tablets and unfolded foldables) that have sufficient vertical and horizontal canvas size.
* Maintain consistency with Material 3 adaptive layout guidelines without introducing regression to existing file picker, password entry, or batch processing workflows.

## Non-Goals

* Restricting the orientation of the application (locking the app strictly to portrait via `AndroidManifest.xml` or `ActivityInfo.SCREEN_ORIENTATION_PORTRAIT`). Landscape orientation must remain supported.
* Redesigning the contents or visual aesthetics of the two-pane tablet layout itself.
* Modifying navigation structures or the `PdfViewerScreen` preview overlay behavior.

## Open Questions

* Should dual-pane activation on tablets depend on `WindowHeightSizeClass != WindowHeightSizeClass.Compact`, or should it evaluate specific minimum dp dimensions (e.g., width >= 840 dp and height >= 480 dp)?
* Should user settings offer an explicit toggle to force single-column mode across all devices regardless of screen size?

## Critical User Journeys (CUJs)

### CUJ 1: Decrypting a File on Pixel 8 Pro in Landscape

* **Given**: A user is running PDDF on a Pixel 8 Pro handheld device in landscape orientation.
* **When**: The user opens the app or rotates the device while viewing `PDFDecryptorScreen`.
* **Then**: The interface renders in a unified, single-column layout where document selection, metadata, password entry, and action buttons stack vertically within a scrollable container. No left/right column split occurs.

### CUJ 2: Decrypting a File on an Android Tablet

* **Given**: A user is running PDDF on a tablet device (e.g., Pixel Tablet or 10-inch tablet) in landscape orientation.
* **When**: The user opens the app and selects a PDF document.
* **Then**: The interface renders in an adaptive dual-pane layout (file selection/details on the left, password input and decrypt actions on the right), utilizing the expanded horizontal and vertical space.

## Technical Plan (Architecture)

### Architectural Overview

The architectural fix centers on refining how the UI evaluates display size class metrics. Jetpack Compose provides both `WindowWidthSizeClass` (Compact < 600 dp, Medium 600–839 dp, Expanded >= 840 dp) and `WindowHeightSizeClass` (Compact < 480 dp, Medium 480–899 dp, Expanded >= 900 dp).

A standard handheld device in landscape orientation presents an Expanded width (due to 20:9 or 19.5:9 aspect ratios exceeding 840 dp) but a **Compact height** (< 480 dp). A tablet or unfolded large foldable presents an Expanded width along with a **Medium or Expanded height** (>= 480 dp).

```mermaid
flowchart TD
    A["WindowSizeClass Calculation<br/>(MainActivity)"] --> B["WindowWidthSizeClass &<br/>WindowHeightSizeClass"]
    B --> C["PddfNavHost"]
    C --> D["PDFDecryptorScreen"]
    D --> E{"Width == Expanded<br/>AND<br/>Height != Compact?"}
    E -- "Yes (Tablet / Foldable)" --> F["Adaptive Dual-Pane Layout<br/>(Left: Files, Right: Actions)"]
    E -- "No (Phone Landscape or Portrait)" --> G["Single-Column Layout<br/>(Vertical Scroll Container)"]
```

### Component & Interface Modifications

1. **`MainActivity.kt`**:
   * Currently computes `val windowSizeClass = calculateWindowSizeClass(this)` and passes only `windowSizeClass.widthSizeClass` to `PddfNavHost`.
   * Updated to pass `windowHeightSizeClass = windowSizeClass.heightSizeClass` (or the complete `WindowSizeClass` instance) to `PddfNavHost`.

2. **`PddfNavHost.kt`**:
   * Extend composable signature to receive `windowHeightSizeClass: WindowHeightSizeClass = WindowHeightSizeClass.Medium`.
   * Forward `windowHeightSizeClass` to `PDFDecryptorScreen` for all destinations routing to the decryptor.

3. **`PDFDecryptorScreen.kt`**:
   * Add parameter `windowHeightSizeClass: WindowHeightSizeClass = WindowHeightSizeClass.Medium` to `PDFDecryptorScreen` composable function signature.
   * Update the layout classification expression:
     ```kotlin
     val isExpandedLayout = windowWidthSizeClass == WindowWidthSizeClass.Expanded &&
         windowHeightSizeClass != WindowHeightSizeClass.Compact
     ```
   * When `isExpandedLayout` is `false`, the screen executes the single-pane branch, avoiding dual-column splitting on all handheld devices in landscape orientation.

4. **Unit & Screenshot Tests**:
   * Update `PDFDecryptorScreenshotTest.kt` and `MultiDeviceScreenshotTest.kt` preview invocations to pass mock `WindowHeightSizeClass` values alongside width classes.

## Alternatives Considered

### Alternative A: Restricting the App to Portrait Orientation via AndroidManifest

* **Pros**: Requires a single-line manifest attribute modification (`android:screenOrientation="portrait"`) without changing Compose layout code.
* **Cons**: Deprives users of rotating the device for landscape viewing, impairs usability on vehicle mounts and physical stands, and violates Android Large Screen App Quality guidelines for tablets and foldables.
* **Reason for Rejection**: Rejected by author: Hard orientation locking degrades accessibility and prevents legitimate landscape viewing workflows.

### Alternative B: Complete Removal of the Dual-Pane Layout

* **Pros**: Eliminates branching logic in `PDFDecryptorScreen` entirely and ensures identical behavior across all screen form factors.
* **Cons**: Degrades the user experience on tablets and unfolded foldables by leaving massive empty horizontal margins on wide displays.
* **Reason for Rejection**: Rejected by author: Tablets provide sufficient vertical and horizontal real estate to justify the enhanced productivity of a side-by-side layout.

### Alternative C: Hardcoded DP Threshold Check (e.g., `screenWidthDp > 1000.dp`)

* **Pros**: Allows picking an arbitrary cutoff number just above the Pixel 8 Pro landscape width (~997 dp).
* **Cons**: Highly fragile across diverse OEM screen aspect ratios, fails to handle multi-window split-screen scenarios, and violates Material 3 WindowSizeClass standards.
* **Reason for Rejection**: Rejected by author: Arbitrary numeric thresholds break multi-window adaptability and disregard canonical Android design guidelines.

## Detailed Implementation Plan

### Implementation Steps

1. **Plumb Height Size Class from Activity Scope**:
   * Inspect `MainActivity.kt` within the `setContent` block where `calculateWindowSizeClass(this)` is invoked.
   * Forward `windowHeightSizeClass = windowSizeClass.heightSizeClass` into `PddfNavHost`.

2. **Propagate Height Size Class through Navigation Host**:
   * Add `windowHeightSizeClass: WindowHeightSizeClass = WindowHeightSizeClass.Medium` parameter to `PddfNavHost`.
   * Pass `windowHeightSizeClass` into all `composable` routes hosting `PDFDecryptorScreen`.

3. **Refine Adaptive Layout Gate in Decryptor Screen**:
   * Add `windowHeightSizeClass: WindowHeightSizeClass = WindowHeightSizeClass.Medium` parameter to `PDFDecryptorScreen`.
   * Update the `isExpandedLayout` boolean definition:
     ```text
     isExpandedLayout = (windowWidthSizeClass == WindowWidthSizeClass.Expanded) &&
                        (windowHeightSizeClass != WindowHeightSizeClass.Compact)
     ```
   * Ensure the single-pane vertical scrollable layout executes on any device where `windowHeightSizeClass == WindowHeightSizeClass.Compact`, preserving single-column flow on phones in landscape.

4. **Synchronize Test Suites**:
   * Update `PDFDecryptorScreenshotTest.kt` invocations to include `windowHeightSizeClass` parameter values matching simulated test configurations.
   * Add a specific test case modeling a handheld landscape device (`width = Expanded`, `height = Compact`) asserting that the single-pane composable structure is rendered.

5. **Release Metadata & Documentation Sync**:
   * Increment application version in `app/build.gradle.kts` (`versionCode = 24`, `versionName = "0.9.7"`).
   * Update localized release notes in `distribution/whatsnew/`.
   * Update `UPGRADE_HANDOVER.md` recording the fix and root cause resolution.

### Enumerated Files Touched

* **`app/src/main/java/com/max97k/pddf/MainActivity.kt`**:
  * *Rationale*: Supply the computed `WindowHeightSizeClass` from Activity window metrics to the navigation host.
* **`app/src/main/java/com/max97k/pddf/ui/navigation/PddfNavHost.kt`**:
  * *Rationale*: Accept and route `windowHeightSizeClass` to screen destinations.
* **`app/src/main/java/com/max97k/pddf/feature/decrypt/PDFDecryptorScreen.kt`**:
  * *Rationale*: Enforce two-dimensional size class filtering to ensure handhelds in landscape render single-column layouts.
* **`app/src/test/java/com/max97k/pddf/PDFDecryptorScreenshotTest.kt`**:
  * *Rationale*: Maintain Roborazzi screenshot test compilation and verify handheld landscape layout rendering.
* **`app/src/test/java/com/max97k/pddf/MultiDeviceScreenshotTest.kt`**:
  * *Rationale*: Verify simulated multi-device matrix tests pass without compilation or assertion failures.
* **`app/build.gradle.kts`**:
  * *Rationale*: Bump version identifiers for the patch release.
* **`distribution/whatsnew/whatsnew-zh-TW`**:
  * *Rationale*: Describe the genuine fix for Pixel 8 Pro landscape orientation in traditional Chinese.
* **`distribution/whatsnew/whatsnew-zh-CN`**:
  * *Rationale*: Describe the genuine fix for Pixel 8 Pro landscape orientation in simplified Chinese.
* **`distribution/whatsnew/whatsnew-en-US`**:
  * *Rationale*: Describe the genuine fix for Pixel 8 Pro landscape orientation in English.
* **`UPGRADE_HANDOVER.md`**:
  * *Rationale*: Log the fix details and architectural rationale in project documentation.
