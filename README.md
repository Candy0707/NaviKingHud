# NaviKing HUD Suite (Bridge + Receiver + OTA)

專為 7862 車機與 Comma 裝置設計的導航王 HUD 橋接與測試套件，包含：
1. **`:app` (`NaviKingHudBridge`)**：背景常駐防殺服務，自動跟隨導航王並透過 UDP Broadcast (Port `5566`) 發送純語意 JSON 與獨立高品質 `NKIM` 圖像分片，內建 1Hz 模擬器。
2. **`:receiver` (`NaviKingHudReceiver`)**：獨立 Android UDP 接收測試 GUI，即時驗證同幀同步與高品質路口圖顯示。
3. **`pc_tools/test_udp_recv.py`**：PC 端 Python 接收驗證腳本（支援終端機與 `--gui` 預覽）。

## 自動發佈 Release 與版本遞增
Push 至 `main` / `master` 分支後，`.github/workflows/release-apk.yml` 會自動：
1. 比對上一個 Tag 與目前 `HEAD` 的 commit 差異，若有新 commit 自動遞增 Patch 版本號（如 `1.2.0` → `1.2.1`）與 `versionCode`。
2. 根據異動 commit 與檔案差異自動產出更動說明，並結合 `docs/RELEASE_DOC.md` 作為 Release 內文。
3. 使用專案內固定的 `signing/dev-release.jks` 簽署兩支 Release APK 並自動發佈至 GitHub Releases，供 App 內建 OTA 直接覆蓋更新。
