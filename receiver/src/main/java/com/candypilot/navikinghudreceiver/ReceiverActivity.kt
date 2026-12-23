package com.candypilot.navikinghudreceiver

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.net.wifi.WifiManager
import android.os.Bundle
import android.view.Gravity
import android.view.WindowManager
import android.widget.Button
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * NaviKing HUD UDP 接收測試 GUI (ReceiverActivity)
 *
 * 模擬 Comma 裝置接收端：
 * - 上方高對比儀表區：即時顯示車速、速限、轉向圖示名稱、下個路口距離與路名、測速警示條
 * - 中央影像區：顯示與 JSON 同幀同步的高品質 JPEG 路口放大圖
 * - 下方除錯區：顯示完整語意 JSON、來源 IP、封包大小與一鍵複製 Log
 */
class ReceiverActivity : Activity(), UdpHudReceiverEngine.Listener {

    private lateinit var receiverEngine: UdpHudReceiverEngine
    private lateinit var otaUpdater: OtaUpdater
    private var multicastLock: WifiManager.MulticastLock? = null

    private lateinit var tvStatus: TextView
    private lateinit var tvSpeed: TextView
    private lateinit var tvSpeedLimit: TextView
    private lateinit var tvHeading: TextView
    private lateinit var tvRoute: TextView
    private lateinit var tvRoad: TextView
    private lateinit var tvCameraBanner: TextView
    private lateinit var ivJunction: ImageView
    private lateinit var tvJson: TextView
    private lateinit var tvLog: TextView

    private val timeFormat = SimpleDateFormat("HH:mm:ss", Locale.getDefault())
    private val logBuffer = ArrayDeque<String>(150)
    private var lastJsonText: String = ""
    private var rxCount: Int = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        otaUpdater = OtaUpdater(this) { msg -> runOnUiThread { appendLog(msg) } }
        receiverEngine = UdpHudReceiverEngine(listenPort = 5566, listener = this)

        setContentView(buildUi())
        acquireMulticastLock()

        receiverEngine.start()
        otaUpdater.checkForUpdates(silentIfLatest = true)
    }

    override fun onDestroy() {
        super.onDestroy()
        receiverEngine.stop()
        otaUpdater.shutdown()
        releaseMulticastLock()
    }

    private fun acquireMulticastLock() {
        try {
            val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            multicastLock = wm?.createMulticastLock("NaviKingHudReceiverLock")?.apply {
                setReferenceCounted(true)
                acquire()
            }
        } catch (e: Exception) {
            appendLog("無法取得 Wifi MulticastLock: ${e.message}")
        }
    }

    private fun releaseMulticastLock() {
        try {
            if (multicastLock?.isHeld == true) {
                multicastLock?.release()
            }
        } catch (_: Exception) {
        }
    }

    private fun buildUi(): ScrollView {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#0B0F14"))
            setPadding(24, 24, 24, 24)
        }

        val tvTitle = TextView(this).apply {
            text = "NaviKing HUD Receiver v${BuildConfig.VERSION_NAME} (UDP 5566)"
            setTextColor(Color.parseColor("#00E5FF"))
            textSize = 19f
            setTypeface(null, Typeface.BOLD)
        }
        root.addView(tvTitle)

        tvStatus = TextView(this).apply {
            text = "狀態：監聽 UDP Port 5566 等待資料..."
            setTextColor(Color.parseColor("#FFAB40"))
            textSize = 13f
            setPadding(0, 6, 0, 12)
            setTextIsSelectable(true)
        }
        root.addView(tvStatus)

        // 控制按鈕列
        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val btnRestart = Button(this).apply {
            text = "重啟監聽"
            setOnClickListener {
                receiverEngine.stop()
                receiverEngine.start()
            }
        }
        val btnOta = Button(this).apply {
            text = "檢查更新"
            setOnClickListener { otaUpdater.checkForUpdates(silentIfLatest = false) }
        }
        val btnCopy = Button(this).apply {
            text = "複製 Log"
            setOnClickListener { copyLogsToClipboard() }
        }
        btnRow.addView(btnRestart)
        btnRow.addView(btnOta)
        btnRow.addView(btnCopy)
        root.addView(HorizontalScrollView(this).apply { addView(btnRow) })

        // ==================== HUD 模擬主儀表卡片 ====================
        val hudCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#161D26"))
            setPadding(24, 20, 24, 20)
        }
        val cardParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = 14 }

        // 車速與速限列
        val speedRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        tvSpeed = TextView(this).apply {
            text = "-- km/h"
            setTextColor(Color.WHITE)
            textSize = 36f
            setTypeface(null, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        tvSpeedLimit = TextView(this).apply {
            text = "速限 --"
            setTextColor(Color.parseColor("#FF5252"))
            textSize = 22f
            setTypeface(null, Typeface.BOLD)
        }
        speedRow.addView(tvSpeed)
        speedRow.addView(tvSpeedLimit)
        hudCard.addView(speedRow)

        // 車頭方位角顯示列（對應導航王 Code 26: heading_deg / heading_dir）
        tvHeading = TextView(this).apply {
            text = "方位：--° (--)"
            setTextColor(Color.parseColor("#80D8FF"))
            textSize = 16f
            setTypeface(null, Typeface.BOLD)
            setPadding(0, 6, 0, 0)
        }
        hudCard.addView(tvHeading)

        tvRoute = TextView(this).apply {
            text = "轉向：等待導航資料..."
            setTextColor(Color.parseColor("#69F0AE"))
            textSize = 18f
            setTypeface(null, Typeface.BOLD)
            setPadding(0, 12, 0, 4)
        }
        hudCard.addView(tvRoute)

        tvRoad = TextView(this).apply {
            text = "當前道路：--"
            setTextColor(Color.parseColor("#B0BEC5"))
            textSize = 14f
        }
        hudCard.addView(tvRoad)

        tvCameraBanner = TextView(this).apply {
            text = "測速 / 科技執法：無警示"
            setTextColor(Color.parseColor("#FFD54F"))
            setBackgroundColor(Color.parseColor("#263238"))
            textSize = 14f
            setPadding(14, 10, 14, 10)
        }
        val camParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = 12 }
        hudCard.addView(tvCameraBanner, camParams)

        root.addView(hudCard, cardParams)

        // 同步高品質路口圖顯示區
        ivJunction = ImageView(this).apply {
            setBackgroundColor(Color.parseColor("#11161C"))
            scaleType = ImageView.ScaleType.FIT_CENTER
        }
        val imgParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            360
        ).apply { topMargin = 14 }
        root.addView(ivJunction, imgParams)

        // 原始 JSON 顯示區
        tvJson = TextView(this).apply {
            text = "等待同步 JSON..."
            setTextColor(Color.parseColor("#E0E0E0"))
            setBackgroundColor(Color.parseColor("#1A1F26"))
            textSize = 12f
            typeface = Typeface.MONOSPACE
            setPadding(16, 16, 16, 16)
            setTextIsSelectable(true)
        }
        val jsonParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = 14 }
        root.addView(tvJson, jsonParams)

        // Log 顯示區
        tvLog = TextView(this).apply {
            text = ""
            setTextColor(Color.parseColor("#A5D6A7"))
            setBackgroundColor(Color.parseColor("#14181D"))
            textSize = 12f
            typeface = Typeface.MONOSPACE
            setPadding(14, 14, 14, 14)
            setTextIsSelectable(true)
        }
        val logParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = 14 }
        root.addView(tvLog, logParams)

        return ScrollView(this).apply {
            setBackgroundColor(Color.parseColor("#0B0F14"))
            addView(root)
        }
    }

    override fun onFrameSynced(frame: UdpHudReceiverEngine.SyncedHudFrame) {
        rxCount += 1
        val obj = frame.json
        val motion = obj.optJSONObject("motion")
        val route = obj.optJSONObject("route")
        val fixedCam = obj.optJSONObject("fixed_camera")
        val secCam = obj.optJSONObject("section_camera")
        val aiCam = obj.optJSONObject("ai_camera")

        val speed = motion?.optInt("speed_kph", 0) ?: 0
        val limit = motion?.optInt("speed_limit_kph", 0) ?: 0
        val headingDeg = motion?.optInt("heading_deg", -1) ?: -1
        val headingDir = motion?.optString("heading_dir", "--") ?: "--"
        val roadName = motion?.optString("road_name", "") ?: ""
        val cityName = motion?.optString("city_name", "") ?: ""

        val routeText = if (route != null) {
            val icon = route.optString("turn_icon", "")
            val dist = route.optInt("near_cross_dist_m", 0)
            val nextRoad = route.optString("next_road_name", "")
            val remain = route.optInt("remain_dist_m", 0)
            "[$icon] ${dist}m → $nextRoad  (總剩餘 ${remain}m)"
        } else {
            "轉向：未導航"
        }

        val cameraText = buildList {
            if (fixedCam != null) {
                val camLimit = fixedCam.optInt("limit_kph", 0)
                val limitStr = if (camLimit > 0) "限速 ${camLimit} | " else ""
                add("固定測速: ${fixedCam.optString("camera")} (${limitStr}距離 ${fixedCam.optInt("dist_m")}m)")
            }
            if (secCam != null) {
                add(
                    "區間測速: 限${secCam.optInt("limit_kph")} / 均${secCam.optInt("average_speed_kph")} " +
                        "(距終點 ${secCam.optDouble("remain_to_end_m").toInt()}m)"
                )
            }
            if (aiCam != null) {
                add("科技執法: ${aiCam.optString("camera")} (${aiCam.optDouble("dist_m").toInt()}m)")
            }
        }.joinToString(" | ").ifEmpty { "測速 / 科技執法：無警示" }

        val prettyJson = obj.toString(2)
        lastJsonText = prettyJson

        runOnUiThread {
            tvStatus.text =
                "已同步 SEQ #${frame.seq} | 來源=${frame.senderIp} | 累計=${rxCount}幀 | " +
                    "圖像=${frame.imageBytes} B (${frame.chunkCount}片)"
            tvStatus.setTextColor(Color.parseColor("#69F0AE"))

            tvSpeed.text = "$speed km/h"
            tvSpeedLimit.text = if (limit > 0) "速限 $limit" else "速限 --"
            tvHeading.text = if (headingDeg >= 0) "方位：${headingDeg}° ($headingDir)" else "方位：--° (--)"
            tvRoute.text = routeText
            tvRoad.text = "當前道路：${listOf(cityName, roadName).filter { it.isNotBlank() }.joinToString(" ")}"
            tvCameraBanner.text = cameraText

            if (frame.bitmap != null) {
                ivJunction.setImageBitmap(frame.bitmap)
            } else {
                ivJunction.setImageDrawable(null)
            }
            tvJson.text = prettyJson
        }
    }

    override fun onLog(message: String) {
        runOnUiThread { appendLog(message) }
    }

    private fun appendLog(msg: String) {
        val line = "[${timeFormat.format(Date())}] $msg"
        if (logBuffer.size >= 150) logBuffer.removeFirst()
        logBuffer.addLast(line)
        tvLog.text = logBuffer.joinToString("\n")
    }

    private fun copyLogsToClipboard() {
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        val content = buildString {
            appendLine(tvStatus.text)
            appendLine()
            appendLine("=== Receiver Log ===")
            appendLine(logBuffer.joinToString("\n"))
            appendLine()
            appendLine("=== 最新同步 JSON ===")
            appendLine(lastJsonText)
        }
        clipboard.setPrimaryClip(ClipData.newPlainText("NaviKingHudReceiverLog", content))
        Toast.makeText(this, "已複製 Log 與 JSON 至剪貼簿", Toast.LENGTH_SHORT).show()
    }
}
