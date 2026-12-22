# NaviKing HUD AIDL 驗證器 (v1.1.0)

獨立隔離的 Android 測試專案，用來驗證透過 `IBinder.transact()` 直接連線導航王的 `EngineService` 並讀取 HUD 資料。

## v1.1.0 更新內容
- **動態掃描服務**：於 `AndroidManifest.xml` 加入 `<intent>` queries 宣告，連線前自動透過 `PackageManager.queryIntentServices()` 掃描 `com.kingwaytek.hud` 實際套件與服務名稱，避免因版本套件名不同導致 `bindService` 回傳 `false`。
- **一鍵複製 Log**：新增 **「複製 Log」** 按鈕，並開啟數據區與 Log 區的自由選取複製功能。

## 在 GitHub 上直接打包 APK
1. 將本專案解壓覆蓋至你的 GitHub Repository 並 Push。
2. 進入 Repository 的 **Actions** 分頁，等待 **Build Debug APK** 執行完成。
3. 下載 Artifacts 中的 `NaviKingHudVerifier-debug-apk`，安裝至 7862 車機測試。
