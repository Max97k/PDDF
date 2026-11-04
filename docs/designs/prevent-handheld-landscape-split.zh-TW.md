# 防止掌上型裝置於橫向旋轉時異常分割為雙欄畫面設計文件

* **作者 (Author):** Max97k
* **狀態 (Status):** 草稿 (Draft)
* **日期 (Date):** 2026-11-04

--------------------------------------------------------------------------------

## 概述 (Overview)

PDDF 是一款用於安全解密與檢視受密碼保護 PDF 文件的 Android 應用程式。在 Google Pixel 8 Pro 等掌上型手機裝置上，當使用者將手機橫放（橫向螢幕旋轉）時，主解密畫面會意外觸發專為平板電腦設計的自適應雙欄佈局（Dual-Pane Layout）。

本設計文件確立了架構規範與結構調整要求，確保掌上型手機裝置在任何旋轉角度下皆維持一致的全寬單欄直式滾動體驗，並將雙欄分割排版嚴格限制於真正具備充裕螢幕空間的大螢幕硬體（如平板電腦與展開狀態的折疊式手機）。

## 問題現狀與根因 (The Problem)

在 `PDFDecryptorScreen` 中，目前的佈局自適應邏輯完全僅依賴 `WindowWidthSizeClass.Expanded`：

依據 Jetpack Compose WindowSizeClass 官方規範：
* `WindowWidthSizeClass.Expanded` 會在可用螢幕寬度達 840 dp 或更高時啟動。
* Pixel 8 Pro 等現代旗艦手機具備高解析度螢幕（例如 1344 x 2992 px），在橫屏狀態下，系統計算得出的螢幕寬度約為 997 dp。

因此，將 Pixel 8 Pro 橫放會導致 Compose 佈局引擎將該裝置歸類為 `Expanded`，進而強制渲染雙欄自適應介面：
* 左側欄（Left Pane）：檔案選取按鈕與已選文件清單／元數據卡片。
* 右側欄（Right Pane）：密碼輸入欄位與解密操作按鈕。

在手機螢幕上，橫屏時的垂直高度極為受限（通常小於 420 dp）。將本就狹窄的畫面水平對半切分，會造成兩側 UI 元件嚴重擠壓變形、兩邊各自需要大量上下滾動、虛擬鍵盤（IME）彈出時遮擋輸入焦點，嚴重破壞使用體驗。

儘管 `v0.9.6` 版本處理了 PDF 檢視頁（`PdfViewerScreen`）內的預覽層分欄問題，但主解密操作入口（`PDFDecryptorScreen`）的雙欄邏輯並未同步修正。

## 設計目標 (Goals)

* 防止掌上型手機裝置在橫向旋轉或傾倒時，將主解密畫面分割為左右雙欄。
* 在所有旋轉角度下，保持手機端直覺且完整的全寬單欄操作體驗。
* 僅在具備充足水平與垂直顯示空間的真正大螢幕裝置（例如平板電腦與展開之大折疊機）上啟用雙欄佈局。
* 遵循 Material 3 自適應排版指南，且不對現有的檔案挑選、密碼輸入或批次處理流程造成任何功能回歸（Regression）。

## 非目標／範圍外 (Non-Goals)

* 透過 `AndroidManifest.xml` 或 `ActivityInfo.SCREEN_ORIENTATION_PORTRAIT` 將應用程式強制鎖定為直屏。本應用程式必須持續支援橫向旋轉。
* 重新設計平板電腦雙欄排版本身的元件外觀與視覺風格。
* 修改既有的導航架構或 `PdfViewerScreen` 的全螢幕覆蓋預覽行為。

## 待確認事項 (Open Questions)

* 平板電腦的雙欄啟用條件應依賴 `WindowHeightSizeClass != WindowHeightSizeClass.Compact`，還是應加入更精確的絕對 dp 門檻（例如寬度 >= 840 dp 且高度 >= 480 dp）？
* 是否需要於設定頁面（Settings）提供使用者開關，允許手動強制在所有裝置上一律採用單欄排版？

## 關鍵使用者旅程 (Critical User Journeys, CUJs)

### CUJ 1: 在 Pixel 8 Pro 橫屏狀態下進行檔案解密

* **前置條件 (Given)**：使用者在 Pixel 8 Pro 手機上開啟 PDDF，並將手機橫向旋轉。
* **觸發行為 (When)**：使用者開啟應用程式，或在 `PDFDecryptorScreen` 畫面中旋轉手機。
* **預期結果 (Then)**：介面呈現統一的單欄式佈局，文件選取、檔案詳細資訊、密碼輸入與操作按鈕在單一可垂直滾動的容器中依序排列，絕不出現左右雙欄分割。

### CUJ 2: 在 Android 平板電腦上進行檔案解密

* **前置條件 (Given)**：使用者在平板電腦（如 Pixel Tablet 或 10 吋以上平板）上開啟 PDDF 橫向檢視。
* **觸發行為 (When)**：使用者開啟應用程式並選取 PDF 文件。
* **預期結果 (Then)**：介面啟用自適應雙欄佈局（左欄顯示檔案選取與資訊、右欄顯示密碼輸入與解密按鈕），充分運用充裕的螢幕顯示空間。

## 技術方案與架構 (Technical Plan)

### 架構概述

本技術方案的核心在於精確化 UI 顯示尺寸等級（Size Class）的判定邏輯。Jetpack Compose 提供了寬度（`WindowWidthSizeClass`）與高度（`WindowHeightSizeClass`）兩個維度的測量：
* **寬度等級**：Compact (< 600 dp)、Medium (600–839 dp)、Expanded (>= 840 dp)。
* **高度等級**：Compact (< 480 dp)、Medium (480–899 dp)、Expanded (>= 900 dp)。

標準掌上型手機橫屏時，因長寬比達 20:9 或 19.5:9，寬度超過 840 dp（判定為 Expanded），但**高度必然小於 480 dp（判定為 Compact）**。而平板電腦在橫屏時，寬度達到 Expanded 的同時，**高度必然為 Medium 或 Expanded（>= 480 dp）**。

```mermaid
flowchart TD
    A["WindowSizeClass 計算<br/>(MainActivity)"] --> B["WindowWidthSizeClass 與<br/>WindowHeightSizeClass"]
    B --> C["PddfNavHost"]
    C --> D["PDFDecryptorScreen"]
    D --> E{"寬度 == Expanded<br/>且<br/>高度 != Compact?"}
    E -- "是 (平板電腦 / 展開折疊機)" --> F["自適應雙欄佈局<br/>(左欄: 檔案資訊，右欄: 操作按鈕)"]
    E -- "否 (手機橫屏或直屏)" --> G["單欄垂直滾動佈局<br/>(Single-Column Layout)"]
```

### 組件與介面修改

1. **`MainActivity.kt`**：
   * 目前僅呼叫 `val windowSizeClass = calculateWindowSizeClass(this)` 並將 `windowSizeClass.widthSizeClass` 傳遞至 `PddfNavHost`。
   * 修改為同時將 `windowHeightSizeClass = windowSizeClass.heightSizeClass` 傳入 `PddfNavHost`。

2. **`PddfNavHost.kt`**：
   * 擴充 Composable 函式簽章，接收 `windowHeightSizeClass: WindowHeightSizeClass = WindowHeightSizeClass.Medium`。
   * 將 `windowHeightSizeClass` 轉發至所有導向 `PDFDecryptorScreen` 的路由節點。

3. **`PDFDecryptorScreen.kt`**：
   * 在 `PDFDecryptorScreen` Composable 參數中新增 `windowHeightSizeClass: WindowHeightSizeClass = WindowHeightSizeClass.Medium`。
   * 更新雙欄佈局判定表達式：
     ```kotlin
     val isExpandedLayout = windowWidthSizeClass == WindowWidthSizeClass.Expanded &&
         windowHeightSizeClass != WindowHeightSizeClass.Compact
     ```
   * 當 `isExpandedLayout` 為 `false` 時，強制走單欄佈局分支，徹底消除手機橫屏時的畫面割裂。

4. **單元測試與截圖測試**：
   * 同步更新 `PDFDecryptorScreenshotTest.kt` 與 `MultiDeviceScreenshotTest.kt`，在模擬各裝置尺寸時提供對應的 `WindowHeightSizeClass`。

## 已評估之替代方案 (Alternatives Considered)

### 替代方案 A：在 AndroidManifest 中強制將 Activity 鎖定為直屏

* **優點**：僅需在 AndroidManifest 增加單行宣告（`android:screenOrientation="portrait"`），完全不需修改 Compose 程式碼。
* **缺點**：剝奪使用者合法橫向檢視文件的自由，在車載支架或桌面立架上無法正常使用，且違反 Google Play 大螢幕應用程式品質標準。
* **否決原因**：作者否決：強制鎖屏有損無障礙體驗與正常橫屏檢視需求。

### 替代方案 B：徹底移除雙欄自適應佈局

* **優點**：完全消滅 `PDFDecryptorScreen` 的雙欄分支邏輯，確保所有裝置呈現完全一致的排版。
* **缺點**：在大螢幕平板與展開的折疊機上，單欄排版會導致兩側留白過大、視覺鬆散，降低平板使用效率。
* **否決原因**：作者否決：平板電腦具備充足的顯示空間，保留雙欄佈局可提供較佳的工作效率。

### 替代方案 C：採用寫死的 dp 寬度門檻（如 `screenWidthDp > 1000.dp`）

* **優點**：能直接設定一個高於 Pixel 8 Pro 橫屏寬度（~997 dp）的固定臨界值。
* **缺點**：極易因各大 OEM 廠商的特殊螢幕長寬比而失效，在多重視窗（Multi-window）分割時無法正確響應，且背離 Material 3 規範。
* **否決原因**：作者否決：硬編碼數值缺乏擴展性，且無法處理分螢幕多工情境。

## 詳細實作計畫 (Detailed Implementation Plan)

### 實作步驟

1. **從 Activity 作用域傳遞高度等級**：
   * 在 `MainActivity.kt` 的 `setContent` 區塊中，將 `calculateWindowSizeClass(this).heightSizeClass` 傳入 `PddfNavHost`。
2. **透過導航主機傳遞參數**：
   * 在 `PddfNavHost.kt` 中擴充 `windowHeightSizeClass` 參數，並傳遞至 `PDFDecryptorScreen`。
3. **修正解密畫面的自適應排版閘門**：
   * 在 `PDFDecryptorScreen.kt` 中調整 `isExpandedLayout`：
     ```text
     isExpandedLayout = (windowWidthSizeClass == WindowWidthSizeClass.Expanded) &&
                        (windowHeightSizeClass != WindowHeightSizeClass.Compact)
     ```
   * 確保任何高度為 `Compact` 的裝置在橫向時均執行單欄佈局。
4. **同步測試套件**：
   * 更新 `PDFDecryptorScreenshotTest.kt` 與 `MultiDeviceScreenshotTest.kt`，新增手機橫屏（寬度 Expanded、高度 Compact）維持單欄的測試用例。
5. **發布版本號與文檔同步**：
   * 在 `app/build.gradle.kts` 中遞增版本號（`versionCode = 24`, `versionName = "0.9.7"`）。
   * 更新 `distribution/whatsnew/` 繁中、簡中與英文版本更新日誌。
   * 更新 `UPGRADE_HANDOVER.md` 記錄根因與修復措施。

### 變更檔案清單

* **`app/src/main/java/com/max97k/pddf/MainActivity.kt`**：
  * *變更原因*：將視窗測量所得之 `WindowHeightSizeClass` 傳遞至導航層。
* **`app/src/main/java/com/max97k/pddf/ui/navigation/PddfNavHost.kt`**：
  * *變更原因*：接收並轉發 `windowHeightSizeClass` 至畫面元件。
* **`app/src/main/java/com/max97k/pddf/feature/decrypt/PDFDecryptorScreen.kt`**：
  * *變更原因*：導入二維 Size Class 複合條件判定，防止手機橫屏被切為左右雙欄。
* **`app/src/test/java/com/max97k/pddf/PDFDecryptorScreenshotTest.kt`**：
  * *變更原因*：維持 Roborazzi 截圖測試編譯正確性，並驗證橫屏單欄狀態。
* **`app/src/test/java/com/max97k/pddf/MultiDeviceScreenshotTest.kt`**：
  * *變更原因*：驗證多裝置尺寸矩陣測試順利通過。
* **`app/build.gradle.kts`**：
  * *變更原因*：將修復版本號遞增至 `v0.9.7`（versionCode `24`）。
* **`distribution/whatsnew/whatsnew-zh-TW`**：
  * *變更原因*：於繁體中文版本日誌記載真正解決 Pixel 8 Pro 橫屏雙欄分割之修復內容。
* **`distribution/whatsnew/whatsnew-zh-CN`**：
  * *變更原因*：更新簡體中文版本日誌。
* **`distribution/whatsnew/whatsnew-en-US`**：
  * *變更原因*：更新英文版本日誌。
* **`UPGRADE_HANDOVER.md`**：
  * *變更原因*：於專案交接與升級記錄中記載本次修復之技術細節。
