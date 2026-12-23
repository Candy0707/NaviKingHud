package com.candypilot.navikinghudverifier

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.view.Gravity
import android.view.WindowManager
import android.widget.Button
import android.widget.CheckBox
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

/**
 * NaviKing HUD Bridge 控制與驗證畫面
 * 內建 GitHub Release OTA 自動更新檢查。
 */
class MainActivity : Activity(), HudBridgeService.UiObserver {

    private lateinit var tvStatus: TextView
    private lateinit var tvNetStats: TextView
    private lateinit var tvJsonPreview: TextView
    private lateinit var tvLog: TextView
    private lateinit var ivJunction: ImageView
    private lateinit var cbSimulator: CheckBox
    private lateinit var cbSendImage: CheckBox
    private lateinit var otaUpdater: OtaUpdater

    private var suppressCheckEvents = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        otaUpdater = OtaUpdater(this) { msg -> HudBridgeService.appendLog(msg) }
        setContentView(buildUi())
        requestNotificationPermissionIfNeeded()

        // 打開控制台時自動確保背景服務已啟動，並靜默檢查 OTA 更新
        HudBridgeService.startService(applicationContext, reason = "activity_open")
        otaUpdater.checkForUpdates(silentIfLatest = true)
    }

    override fun onStart() {
        super.onStart()
        HudBridgeService.addObserver(this)
    }

    override fun onStop() {
        super.onStop()
        HudBridgeService.removeObserver(this)
    }

    override fun onDestroy() {
        super.onDestroy()
        otaUpdater.shutdown()
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1001)
            }
        }
    }

    private fun requestIgnoreBatteryOptimization() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val pm = getSystemService(PowerManager::class.java)
            if (pm != null && !pm.isIgnoringBatteryOptimizations(packageName)) {
                try {
                    val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                        data = Uri.parse("package:$packageName")
                    }
                    startActivity(intent)
                } catch (e: Exception) {
                    Toast.makeText(this, "無法開啟電池白名單設定: ${e.message}", Toast.LENGTH_SHORT).show()
                }
            } else {
                Toast.makeText(this, "已在電池最佳化白名單中", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun buildUi(): ScrollView {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#121212"))
            setPadding(24, 24, 24, 24)
        }

        val tvTitle = TextView(this).apply {
            text = "NaviKing HUD Bridge v${BuildConfig.VERSION_NAME} (UDP 5566)"
            setTextColor(Color.parseColor("#00E5FF"))
            textSize = 20f
            setTypeface(null, Typeface.BOLD)
        }
        root.addView(tvTitle)

        tvStatus = TextView(this).apply {
            text = "狀態：初始化中..."
            setTextColor(Color.parseColor("#FFAB40"))
            textSize = 15f
            setPadding(0, 8, 0, 4)
            setTextIsSelectable(true)
        }
        root.addView(tvStatus)

        tvNetStats = TextView(this).apply {
            text = "UDP 廣播統計：尚未發送"
            setTextColor(Color.parseColor("#80D8FF"))
            textSize = 13f
            setPadding(0, 0, 0, 14)
            setTextIsSelectable(true)
        }
        root.addView(tvNetStats)

        // 控制按鈕列
        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val btnStart = Button(this).apply {
            text = "啟動服務"
            setOnClickListener { HudBridgeService.startService(applicationContext, reason = "btn_start") }
        }
        val btnStop = Button(this).apply {
            text = "停止服務"
            setOnClickListener { HudBridgeService.stopService(applicationContext) }
        }
        val btnScan = Button(this).apply {
            text = "掃描導航王"
            setOnClickListener { HudBridgeService.triggerScan(applicationContext) }
        }
        val btnKeepAlive = Button(this).apply {
            text = "防殺白名單"
            setOnClickListener { requestIgnoreBatteryOptimization() }
        }
        val btnOta = Button(this).apply {
            text = "檢查更新"
            setOnClickListener { otaUpdater.checkForUpdates(silentIfLatest = false) }
        }
        val btnCopyLog = Button(this).apply {
            text = "複製 Log"
            setOnClickListener { copyAllLogsToClipboard() }
        }

        btnRow.addView(btnStart)
        btnRow.addView(btnStop)
        btnRow.addView(btnScan)
        btnRow.addView(btnKeepAlive)
        btnRow.addView(btnOta)
        btnRow.addView(btnCopyLog)

        root.addView(HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = true
            addView(btnRow)
        })

        // 開關列
        val switchRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 10, 0, 8)
        }

        cbSimulator = CheckBox(this).apply {
            text = "內建模擬模式 (10Hz)"
            setTextColor(Color.WHITE)
            setOnCheckedChangeListener { _, isChecked ->
                if (!suppressCheckEvents) {
                    HudBridgeService.updateConfig(applicationContext, isChecked, cbSendImage.isChecked)
                }
            }
        }
        cbSendImage = CheckBox(this).apply {
            text = "獨立傳送高品質圖像 (NKIM 分片)"
            setTextColor(Color.WHITE)
            setOnCheckedChangeListener { _, isChecked ->
                if (!suppressCheckEvents) {
                    HudBridgeService.updateConfig(applicationContext, cbSimulator.isChecked, isChecked)
                }
            }
        }

        switchRow.addView(cbSimulator)
        switchRow.addView(cbSendImage)
        root.addView(HorizontalScrollView(this).apply { addView(switchRow) })

        // 路口圖預覽區
        ivJunction = ImageView(this).apply {
            setBackgroundColor(Color.parseColor("#1A1A1A"))
            scaleType = ImageView.ScaleType.FIT_CENTER
        }
        val imgParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            320
        ).apply { topMargin = 8 }
        root.addView(ivJunction, imgParams)

        // JSON 預覽區
        tvJsonPreview = TextView(this).apply {
            text = "等待 UDP JSON 廣播資料..."
            setTextColor(Color.parseColor("#E0E0E0"))
            setBackgroundColor(Color.parseColor("#1E1E1E"))
            textSize = 13f
            typeface = Typeface.MONOSPACE
            setPadding(18, 18, 18, 18)
            setTextIsSelectable(true)
        }
        val jsonParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = 14 }
        root.addView(tvJsonPreview, jsonParams)

        // 即時 Log 區
        tvLog = TextView(this).apply {
            text = ""
            setTextColor(Color.parseColor("#A5D6A7"))
            setBackgroundColor(Color.parseColor("#181818"))
            textSize = 12f
            typeface = Typeface.MONOSPACE
            setPadding(16, 16, 16, 16)
            setTextIsSelectable(true)
        }
        val logParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = 14 }
        root.addView(tvLog, logParams)

        return ScrollView(this).apply {
            setBackgroundColor(Color.parseColor("#121212"))
            addView(root)
        }
    }

    private fun copyAllLogsToClipboard() {
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        if (clipboard == null) {
            Toast.makeText(this, "無法取得系統剪貼簿服務", Toast.LENGTH_SHORT).show()
            return
        }
        val content = buildString {
            appendLine(tvStatus.text)
            appendLine(tvNetStats.text)
            appendLine()
            appendLine("=== 診斷 Log ===")
            appendLine(HudBridgeService.getAllLogs())
            appendLine()
            appendLine("=== 最新 JSON ===")
            appendLine(HudBridgeService.latestJsonPreview)
        }
        clipboard.setPrimaryClip(ClipData.newPlainText("NaviKingHudBridgeLog", content))
        Toast.makeText(this, "已複製完整 Log 與 JSON 至剪貼簿", Toast.LENGTH_SHORT).show()
    }

    override fun onServiceStateUpdated(state: HudBridgeService.BridgeRuntimeState) {
        runOnUiThread {
            tvStatus.text = "狀態：${state.statusText}"
            tvStatus.setTextColor(
                if (state.serviceRunning) Color.parseColor("#69F0AE") else Color.parseColor("#FF5252")
            )
            tvNetStats.text =
                "廣播目標: ${state.lastBroadcastTargets} : ${UdpHudBroadcaster.DEFAULT_PORT} | " +
                    "累計封包: ${state.txCount} | JSON: ${state.lastJsonBytes} B | " +
                    "圖像: ${state.lastImageBytes} B (${state.lastImageChunks} 片)"

            suppressCheckEvents = true
            cbSimulator.isChecked = state.simulatorEnabled
            cbSendImage.isChecked = state.sendImageEnabled
            suppressCheckEvents = false
        }
    }

    override fun onSnapshotUpdated(snapshot: HudSnapshot, seq: Int, jsonPreview: String) {
        runOnUiThread {
            tvJsonPreview.text = "=== 最新廣播 JSON (seq=$seq) ===\n$jsonPreview"
            val bmp = snapshot.junctionBitmap
            if (bmp != null && !bmp.isRecycled) {
                ivJunction.setImageBitmap(bmp)
            } else {
                ivJunction.setImageDrawable(null)
            }
        }
    }

    override fun onLogAppended(allLogs: String) {
        runOnUiThread {
            tvLog.text = allLogs
        }
    }
}
