package com.candypilot.navikinghudverifier

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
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
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * 導航王 HUD 驗證主畫面
 * 採高對比深色介面，適合在 7862 車機上直接檢視所有 AIDL 回傳欄位與診斷 Log。
 *
 * v2 修正：
 * - 新增「掃描服務」與「複製 Log」按鈕（一鍵寫入剪貼簿並跳出 Toast 提示）。
 * - 數據區與 Log 區皆開啟 setTextIsSelectable(true)，支援長按自由選取複製。
 * - 按鈕列改用 HorizontalScrollView 包覆，避免窄螢幕車機按鈕被裁切。
 */
class MainActivity : Activity(), NaviKingHudClient.Listener {

    private lateinit var hudClient: NaviKingHudClient
    private val ioExecutor = Executors.newSingleThreadExecutor()
    private val timeFormat = SimpleDateFormat("HH:mm:ss", Locale.getDefault())

    private lateinit var tvStatus: TextView
    private lateinit var tvData: TextView
    private lateinit var tvLog: TextView
    private lateinit var ivJunction: ImageView
    private lateinit var cbFetchBitmap: CheckBox

    // 加大 Log 緩衝上限至 200 行，確保完整保留診斷掃描結果
    private val logBuffer = ArrayDeque<String>(200)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 保持螢幕恆亮，方便車上實測觀察
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        hudClient = NaviKingHudClient(this, this)
        setContentView(buildUi())

        appendLog("驗證器 v1.1.0 已啟動，請先開啟導航王後點擊「連線」或「掃描服務」")
    }

    override fun onDestroy() {
        super.onDestroy()
        hudClient.unbind()
        ioExecutor.shutdownNow()
    }

    /**
     * 以純程式碼建立深色驗證介面，免除 XML 資源相容性問題
     */
    private fun buildUi(): ScrollView {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#121212"))
            setPadding(24, 24, 24, 24)
        }

        // 標題與狀態列
        val tvTitle = TextView(this).apply {
            text = "NaviKing HUD AIDL 驗證器 v1.1.0"
            setTextColor(Color.parseColor("#00E5FF"))
            textSize = 20f
            setTypeface(null, Typeface.BOLD)
        }
        root.addView(tvTitle)

        tvStatus = TextView(this).apply {
            text = "狀態：尚未連線"
            setTextColor(Color.parseColor("#FFAB40"))
            textSize = 15f
            setPadding(0, 8, 0, 16)
            setTextIsSelectable(true)
        }
        root.addView(tvStatus)

        // 控制按鈕列（外層加 HorizontalScrollView 防止螢幕過窄擠壓）
        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val btnBind = Button(this).apply {
            text = "連線 (Bind)"
            setOnClickListener { hudClient.bind() }
        }
        val btnUnbind = Button(this).apply {
            text = "斷線"
            setOnClickListener { hudClient.unbind() }
        }
        val btnScan = Button(this).apply {
            text = "掃描服務"
            setOnClickListener { hudClient.diagnoseAndFindTarget() }
        }
        val btnPull = Button(this).apply {
            text = "手動拉取"
            setOnClickListener { pullAndRender() }
        }
        val btnCopyLog = Button(this).apply {
            text = "複製 Log"
            setOnClickListener { copyAllLogsToClipboard() }
        }
        cbFetchBitmap = CheckBox(this).apply {
            text = "抓取路口圖"
            setTextColor(Color.WHITE)
            isChecked = false
        }

        btnRow.addView(btnBind)
        btnRow.addView(btnUnbind)
        btnRow.addView(btnScan)
        btnRow.addView(btnPull)
        btnRow.addView(btnCopyLog)
        btnRow.addView(cbFetchBitmap)

        val btnScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = true
            addView(btnRow)
        }
        root.addView(btnScroll)

        // 數據顯示區 (等寬字體方便對齊檢視，支援長按選取複製)
        tvData = TextView(this).apply {
            text = "等待導航王 HUD 資料..."
            setTextColor(Color.parseColor("#E0E0E0"))
            setBackgroundColor(Color.parseColor("#1E1E1E"))
            textSize = 14f
            typeface = Typeface.MONOSPACE
            setPadding(20, 20, 20, 20)
            setTextIsSelectable(true)
        }
        val dataParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = 16 }
        root.addView(tvData, dataParams)

        // 路口放大圖預覽區
        ivJunction = ImageView(this).apply {
            setBackgroundColor(Color.parseColor("#1A1A1A"))
            scaleType = ImageView.ScaleType.FIT_CENTER
        }
        val imgParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            300
        ).apply { topMargin = 16 }
        root.addView(ivJunction, imgParams)

        // 即時 Log 區（支援長按選取複製）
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
        ).apply { topMargin = 16 }
        root.addView(tvLog, logParams)

        return ScrollView(this).apply {
            setBackgroundColor(Color.parseColor("#121212"))
            addView(root)
        }
    }

    /**
     * 將目前狀態、數據摘要與完整 Log 一鍵複製至系統剪貼簿
     */
    private fun copyAllLogsToClipboard() {
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        if (clipboard == null) {
            Toast.makeText(this, "無法取得系統剪貼簿服務", Toast.LENGTH_SHORT).show()
            return
        }
        val content = buildString {
            appendLine(tvStatus.text)
            appendLine()
            appendLine("=== 診斷 Log ===")
            appendLine(logBuffer.joinToString("\n"))
            appendLine()
            appendLine("=== 目前 HUD 數據 ===")
            appendLine(tvData.text)
        }
        val clip = ClipData.newPlainText("NaviKingHudVerifierLog", content)
        clipboard.setPrimaryClip(clip)
        Toast.makeText(this, "已複製完整 Log 至剪貼簿", Toast.LENGTH_SHORT).show()
    }

    // ==================== NaviKingHudClient.Listener ====================

    override fun onConnectionStateChanged(connected: Boolean, message: String) {
        runOnUiThread {
            tvStatus.text = "狀態：$message"
            tvStatus.setTextColor(
                if (connected) Color.parseColor("#69F0AE") else Color.parseColor("#FF5252")
            )
            appendLog(message)
        }
        if (connected) {
            pullAndRender()
        }
    }

    override fun onTickCallbackReceived(tickCount: Long) {
        // 收到導航王每秒回呼 (EngineUpdatePreSecond.W1) 後，於背景執行緒拉取最新資料
        pullAndRender(tickCount)
    }

    override fun onLog(message: String) {
        runOnUiThread { appendLog(message) }
    }

    // ==================== 資料拉取與畫面更新 ====================

    private fun pullAndRender(tickCount: Long = -1L) {
        val wantBitmap = cbFetchBitmap.isChecked
        ioExecutor.execute {
            val snapshot = hudClient.fetchSnapshot(wantBitmap)
            runOnUiThread {
                if (snapshot == null) {
                    tvData.text = "無法拉取資料（尚未連線或 Binder 已失效）"
                    return@runOnUiThread
                }
                tvData.text = formatSnapshot(snapshot, tickCount)
                if (wantBitmap && snapshot.junctionBitmap != null) {
                    ivJunction.setImageBitmap(snapshot.junctionBitmap)
                } else if (!wantBitmap) {
                    ivJunction.setImageDrawable(null)
                }
            }
        }
    }

    private fun formatSnapshot(s: HudSnapshot, tickCount: Long): String {
        val timeStr = timeFormat.format(Date(s.timestampMs))
        val sb = StringBuilder()
        sb.appendLine("=== 系統狀態 ($timeStr | Tick=$tickCount) ===")
        sb.appendLine("引擎就緒 (Code 1) : ${s.isEngineReady}")
        sb.appendLine("GPS 定位 (Code 3) : ${s.isGpsActive}")
        sb.appendLine("導航中   (Code 4) : ${s.isNavigating}")
        sb.appendLine("路口圖模式(Code13): ${s.junctionMode} (1=擴充, 6=擬真)")
        sb.appendLine("顯示模式 (Code27) : ${s.displayMode}")
        sb.appendLine()

        sb.appendLine("=== 車速與道路 ===")
        sb.appendLine("當前車速 (Code26) : ${s.currentSpeed} km/h")
        sb.appendLine("道路速限 (Code 8) : ${s.roadSpeedLimit} km/h")
        sb.appendLine("當前路名 (Code20) : ${s.currentRoadName}")
        sb.appendLine("縣市區域 (Code21) : ${s.cityName}")
        sb.appendLine()

        sb.appendLine("=== 轉向與路徑 (RouteData Code 5) ===")
        if (s.routeData != null) {
            sb.appendLine("路口距離 : ${s.routeData.nearCrossDist} m")
            sb.appendLine("轉彎圖示 : ${s.routeData.turnResName}")
            sb.appendLine("下條路名 : ${s.routeData.nextRoadName}")
        } else {
            sb.appendLine("(null / 未導航)")
        }
        sb.appendLine("總剩餘距離(Code22): ${s.remainDist}")
        sb.appendLine("總剩餘時間(Code23): ${s.remainTime}")
        sb.appendLine("預計抵達  (Code24): ${s.etaTime}")
        sb.appendLine("匝道距離  (Code15): ${s.entryRemainDist}")
        sb.appendLine()

        sb.appendLine("=== 固定測速 (Code 18 / 19) ===")
        sb.appendLine("類型 CPF_Type : ${s.fixedCameraType} (-999=無)")
        sb.appendLine("距離 CPF_Dist : ${s.fixedCameraDist} m")
        sb.appendLine()

        sb.appendLine("=== 區間測速 (SectionCameraInfo Code 7) ===")
        if (s.sectionCameraInfo != null) {
            val sc = s.sectionCameraInfo
            sb.appendLine("速限=${sc.limit} | 均速=${sc.averageSpeed} | 建議=${sc.advisorySpeed}")
            sb.appendLine("距起點=${sc.remainDistanceToStart.toInt()}m | 距終點=${sc.remainDistanceToEnd.toInt()}m")
            sb.appendLine("超速=${sc.isSpeeding} | 隧道=${sc.isTunnelMode} | 類型=${sc.type}")
        } else {
            sb.appendLine("(無區間測速)")
        }
        sb.appendLine()

        sb.appendLine("=== 科技執法 (AiCameraInfo Code 6) ===")
        if (s.aiCameraInfo != null) {
            val ai = s.aiCameraInfo
            sb.appendLine("距離=${ai.remainDist.toInt()}m | 類型=${ai.type} | Bits=0x${ai.cameraTypeBits.toString(16)}")
        } else {
            sb.appendLine("(無科技執法)")
        }

        return sb.toString()
    }

    private fun appendLog(msg: String) {
        val line = "[${timeFormat.format(Date())}] $msg"
        if (logBuffer.size >= 200) {
            logBuffer.removeFirst()
        }
        logBuffer.addLast(line)
        tvLog.text = logBuffer.joinToString("\n")
    }
}
