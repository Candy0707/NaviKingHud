# NaviKing HUD AIDL 驗證器

獨立隔離的 Android 測試專案，用來驗證透過 `IBinder.transact()` 直接連線導航王（`com.kingwaytek.a5i_3d.plus`）的 `EngineService` 並讀取 HUD 資料。

## 在 GitHub 上直接打包 APK
1. 將本專案解壓並上傳（Push）到你的 GitHub Repository。
2. 進入 Repository 的 **Actions** 分頁，等待 **Build Debug APK** 自動執行完成（也可手動點 **Run workflow**）。
3. 執行完成後，在頁面下方的 **Artifacts** 下載 `NaviKingHudVerifier-debug-apk`，解壓即可取得 `app-debug.apk` 安裝至 7862 車機測試。

## 驗證重點
- 確認導航王已開啟後，在驗證器點擊 **連線 (Bind)**。
- 觀察 **Tick** 計數是否每秒自動跳動（代表 `EngineUpdatePreSecond` 回呼成功）。
- 開始導航或模擬導航，確認 `RouteData`（`turnResName`、`nearCrossDist`、`nextRoadName`）、固定測速、區間測速與科技執法數值是否正常更新。
