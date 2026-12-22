## 專案說明文檔

本 Release 包含兩支採用**相同固定簽章（支援 OTA 直接覆蓋更新）**的獨立 APK：

| APK 檔案 | 用途 | 套件名稱 |
| :--- | :--- | :--- |
| **NaviKingHudBridge** | 車機端背景橋接服務：自動跟隨導航王（`a5i_3d.plus`）並透過 UDP Broadcast (Port `5566`) 廣播導航資料與高品質路口圖；內建 1Hz 模擬器。 | `com.candypilot.navikinghudverifier` |
| **NaviKingHudReceiver** | Android 端 UDP 接收測試 GUI：監聽 Port `5566`，即時同步顯示車速、速限、轉向、測速警示與高品質路口圖，方便手機／副螢幕直接驗證。 | `com.candypilot.navikinghudreceiver` |

### UDP 廣播與同步協議（Port `5566`）
* **JSON 封包（UTF-8，開頭 `{`）**：純語意字串設計（不含 `mode` / `type` 數字代號），內含 `seq`、`state`、`motion`、`route`、`fixed_camera`、`section_camera`、`ai_camera` 與 `image` 中繼資訊。
* **高品質圖像分片封包（Magic `NKIM` + 20-byte Big-Endian Header）**：圖像獨立於 JSON 之外，以 JPEG 92% 切割為 `<= 1200 bytes` 安全分片，透過 `seq` 與 JSON 嚴格同幀同步。

### OTA 自動更新
* 兩支 APK 皆內建 GitHub Release OTA 檢查機制，啟動時自動檢查最新版本，或點擊畫面上的 **「檢查更新」** 按鈕一鍵下載並覆蓋安裝。
