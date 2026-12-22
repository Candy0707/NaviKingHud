# NaviKing HUD Bridge (v1.2.0)

專為 7862 車機與 Comma 裝置設計的背景橋接服務：自動跟隨導航王（`com.kingwaytek.a5i_3d.plus`）啟動並透過 **UDP Broadcast (Port 5566)** 廣播語意化 JSON 與獨立高品質圖像分片。

## 核心架構
- **背景常駐防殺 (`HudBridgeService`)**：採用 Foreground Service (`dataSync`) + `START_STICKY` + `AutoStartReceiver`（開機自啟），背景每 3 秒自動偵測導航王是否就緒並掛載；UI 關閉或被滑除後服務持續運作。
- **UDP 預設廣播 (Port 5566)**：自動偵測本機 IPv4 網卡子網廣播位址（如 `192.168.x.255`），免填單播 IP。
- **高品質圖像獨立分片同步（不塞進 JSON）**：
  - JSON 僅傳送純文字導航資料與圖像中繼資訊（無 Base64、無 `mode` / `type` 數字代號，全面採用語意字串）。
  - 圖像採高品質 JPEG (92%) 切割為 `<= 1200 bytes` 安全分片（`NKIM` 20-byte Header），透過 `seq` 與 JSON 嚴格同幀同步，避免超過 MTU 爆包。
- **內建 1Hz 模擬器**：在手機或無授權導航王環境下，可直接開啟模擬模式輸出動態導航資訊與 640x360 模擬路口圖，配合 PC 端腳本先行驗證。

## PC 端接收驗證 (`pc_tools/test_udp_recv.py`)
確保 PC 與測試手機／7862 車機在同一個區網（或手機熱點）下，執行：
```bash
# 終端機模式（零依賴，自動輸出同步圖片 latest_junction.jpg）
python pc_tools/test_udp_recv.py

# 即時視窗預覽模式（需安裝 pillow）
python pc_tools/test_udp_recv.py --gui
```

## GitHub Actions 自動打包 APK
Push 到 GitHub 後，於 **Actions** 分頁下載 `NaviKingHudBridge-debug-apk` 即可取得最新 `app-debug.apk`。
