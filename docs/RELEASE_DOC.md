## 專案說明文檔

本 Release 包含兩支採用**相同固定簽章（支援 OTA 直接覆蓋更新）**的獨立 APK：

| APK 檔案 | 用途 | 套件名稱 |
| :--- | :--- | :--- |
| **NaviKingHudBridge** | 車機端背景橋接服務：預設自動跟隨導航王（`a5i_3d.plus`）以 **10Hz (100ms)** 主動輪詢並透過 UDP Broadcast (Port `5566`) 廣播導航資料與高品質路口圖；內建模擬器預設關閉。 | `com.candypilot.navikinghudverifier` |
| **NaviKingHudReceiver** | Android 端 UDP 接收測試 GUI：監聽 Port `5566`，即時同步顯示車速、道路速限、車頭方位角（`heading_deg` / `heading_dir`）、轉向、測速照相速限與高品質路口圖。 | `com.candypilot.navikinghudreceiver` |

### UDP 廣播與同步協議（Port `5566`）
* **JSON 封包（UTF-8，開頭 `{`）**：純語意字串設計（不含 `mode` / `type` 數字代號），內含 `seq`、`state`、`motion`（含 `speed_kph`、`speed_limit_kph`、`heading_deg`、`heading_dir`、`road_name`、`city_name`）、`route`、`fixed_camera`（含 `limit_kph`）、`section_camera`、`ai_camera` 與 `image` 中繼資訊。
* **高品質圖像分片封包（Magic `NKIM` + 20-byte Big-Endian Header）**：圖像獨立於 JSON 之外，以 JPEG 92% 切割為 `<= 1200 bytes` 安全分片，透過 `seq` 與 JSON 嚴格同幀同步。

### OTA 自動更新
* 兩支 APK 皆內建 GitHub Release OTA 檢查機制，下載後於安裝前強制驗證 `packageName` 與 `versionCode` 一致性，確保原地覆蓋更新。
