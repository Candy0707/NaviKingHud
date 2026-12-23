package com.candypilot.navikinghudverifier

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * 背景前景橋接服務 (HudBridgeService)
 *
 * 核心職責：
 * 1. 以 Foreground Service + START_STICKY 常駐，避免 7862 車機系統在切換 App 後將服務殺掉。
 * 2. 實機模式下背景每 3 秒自動偵測並綁定導航王 EngineService，並保留 Code 25 (EngineUpdatePreSecond) 註冊以維持 HUD 活躍。
 * 3. 採用 10Hz (每 100ms) 主動輪詢排程器，實機與模擬器皆以 10Hz 廣播 JSON 與獨立高品質圖像分片。
 * 4. 模擬器模式預設關閉（開機/啟動即自動跟隨導航王）。
 */
class HudBridgeService : Service(), NaviKingHudClient.Listener {

    interface UiObserver {
        fun onServiceStateUpdated(state: BridgeRuntimeState)
        fun onSnapshotUpdated(snapshot: HudSnapshot, seq: Int, jsonPreview: String)
        fun onLogAppended(allLogs: String)
    }

    data class BridgeRuntimeState(
        val serviceRunning: Boolean,
        val simulatorEnabled: Boolean,
        val sendImageEnabled: Boolean,
        val naviKingConnected: Boolean,
        val statusText: String,
        val txCount: Int,
        val lastJsonBytes: Int,
        val lastImageBytes: Int,
        val lastImageChunks: Int,
        val lastBroadcastTargets: String
    )

    companion object {
        private const val CHANNEL_ID = "naviking_hud_bridge_channel"
        private const val NOTIFICATION_ID = 5566

        // 主動輪詢頻率：10Hz (100ms)
        private const val POLL_INTERVAL_MS = 100L
        // 通知列更新節流間隔：1000ms（避免 10Hz 頻繁呼叫 NotificationManager 被系統節流）
        private const val NOTIFY_THROTTLE_MS = 1000L

        private const val PREF_NAME = "hud_bridge_prefs"
        private const val KEY_SIMULATOR = "simulator_enabled"
        private const val KEY_SEND_IMAGE = "send_image_enabled"

        const val ACTION_START = "com.candypilot.navikinghudverifier.ACTION_START"
        const val ACTION_STOP = "com.candypilot.navikinghudverifier.ACTION_STOP"
        const val ACTION_SET_CONFIG = "com.candypilot.navikinghudverifier.ACTION_SET_CONFIG"
        const val ACTION_TRIGGER_SCAN = "com.candypilot.navikinghudverifier.ACTION_TRIGGER_SCAN"
        const val EXTRA_SIMULATOR = "extra_simulator"
        const val EXTRA_SEND_IMAGE = "extra_send_image"
        const val EXTRA_REASON = "extra_reason"

        // 供 MainActivity 訂閱即時畫面與 Log 的靜態狀態橋接
        private val observers = CopyOnWriteArrayList<UiObserver>()
        private val logBuffer = ArrayDeque<String>(250)
        private val logTimeFormat = SimpleDateFormat("HH:mm:ss", Locale.getDefault())

        @Volatile
        var currentState: BridgeRuntimeState = BridgeRuntimeState(
            serviceRunning = false,
            simulatorEnabled = false, // 預設關閉模擬器，直接跟隨導航王
            sendImageEnabled = true,
            naviKingConnected = false,
            statusText = "背景服務尚未啟動",
            txCount = 0,
            lastJsonBytes = 0,
            lastImageBytes = 0,
            lastImageChunks = 0,
            lastBroadcastTargets = "-"
        )
            private set

        @Volatile
        var latestSnapshot: HudSnapshot? = null
            private set

        @Volatile
        var latestJsonPreview: String = ""
            private set

        fun addObserver(observer: UiObserver) {
            observers.addIfAbsent(observer)
            observer.onServiceStateUpdated(currentState)
            observer.onLogAppended(getAllLogs())
            latestSnapshot?.let { snap ->
                observer.onSnapshotUpdated(snap, currentState.txCount, latestJsonPreview)
            }
        }

        fun removeObserver(observer: UiObserver) {
            observers.remove(observer)
        }

        @Synchronized
        fun appendLog(msg: String) {
            val line = "[${logTimeFormat.format(Date())}] $msg"
            if (logBuffer.size >= 250) {
                logBuffer.removeFirst()
            }
            logBuffer.addLast(line)
            val joined = logBuffer.joinToString("\n")
            for (obs in observers) {
                obs.onLogAppended(joined)
            }
        }

        @Synchronized
        fun getAllLogs(): String = logBuffer.joinToString("\n")

        fun startService(context: Context, reason: String = "manual") {
            val intent = Intent(context, HudBridgeService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_REASON, reason)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stopService(context: Context) {
            val intent = Intent(context, HudBridgeService::class.java).apply {
                action = ACTION_STOP
            }
            context.startService(intent)
        }

        fun updateConfig(context: Context, simulatorEnabled: Boolean, sendImageEnabled: Boolean) {
            val intent = Intent(context, HudBridgeService::class.java).apply {
                action = ACTION_SET_CONFIG
                putExtra(EXTRA_SIMULATOR, simulatorEnabled)
                putExtra(EXTRA_SEND_IMAGE, sendImageEnabled)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun triggerScan(context: Context) {
            val intent = Intent(context, HudBridgeService::class.java).apply {
                action = ACTION_TRIGGER_SCAN
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }
    }

    private lateinit var hudClient: NaviKingHudClient
    private val simulator = HudSimulator()
    private val broadcaster = UdpHudBroadcaster(UdpHudBroadcaster.DEFAULT_PORT)
    private val scheduler = Executors.newSingleThreadScheduledExecutor()

    private var watchdogTask: ScheduledFuture<*>? = null
    private var pollingTask: ScheduledFuture<*>? = null

    private val seqGenerator = AtomicInteger(0)
    // 預設關閉模擬器，直接進入跟隨導航王模式
    private val isSimulatorEnabled = AtomicBoolean(false)
    private val isSendImageEnabled = AtomicBoolean(true)

    @Volatile
    private var lastAutoBindAttemptMs: Long = 0L

    @Volatile
    private var lastNotifyUpdateMs: Long = 0L

    @Volatile
    private var lastEngineTickCount: Long = 0L

    override fun onCreate() {
        super.onCreate()
        loadPrefs()
        hudClient = NaviKingHudClient(this, this)
        startForegroundInternal("背景服務啟動中...")
        appendLog("HudBridgeService onCreate (10Hz 主動輪詢 | UDP Broadcast Port=${UdpHudBroadcaster.DEFAULT_PORT})")
        startWatchdogLoop()
        startPollingLoop()
        publishState(
            status = if (isSimulatorEnabled.get()) {
                "模擬器 10Hz 廣播中 (Port ${UdpHudBroadcaster.DEFAULT_PORT})"
            } else {
                "背景待機中，自動跟隨導航王 (10Hz)..."
            }
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                appendLog("收到手動停止背景服務指令")
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_SET_CONFIG -> {
                val sim = intent.getBooleanExtra(EXTRA_SIMULATOR, isSimulatorEnabled.get())
                val img = intent.getBooleanExtra(EXTRA_SEND_IMAGE, isSendImageEnabled.get())
                isSimulatorEnabled.set(sim)
                isSendImageEnabled.set(img)
                savePrefs(sim, img)
                appendLog("更新設定：模擬模式=$sim, 高品質傳圖=$img (10Hz)")
                publishState(
                    status = if (sim) "模擬器 10Hz 廣播中 (Port ${UdpHudBroadcaster.DEFAULT_PORT})"
                    else if (hudClient.isConnected()) "已連線導航王，10Hz 跟隨廣播中"
                    else "背景待機中，自動跟隨導航王 (10Hz)..."
                )
            }
            ACTION_TRIGGER_SCAN -> {
                scheduler.execute {
                    hudClient.diagnoseAndFindTarget(verbose = true)
                    if (!hudClient.isConnected()) {
                        hudClient.bind(verbose = true)
                    }
                }
            }
            else -> {
                val reason = intent?.getStringExtra(EXTRA_REASON) ?: "system_restart"
                appendLog("HudBridgeService onStartCommand (reason=$reason)")
            }
        }
        // 回傳 START_STICKY：若被車機系統強制回收，系統會在資源允許時自動重建服務
        return START_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        // 使用者從最近任務滑掉 UI 時，確保背景服務持續運作不被一起清掉
        appendLog("偵測到 UI 被滑除 (onTaskRemoved)，維持背景服務常駐")
        startService(applicationContext, reason = "task_removed_keepalive")
    }

    override fun onDestroy() {
        super.onDestroy()
        watchdogTask?.cancel(true)
        pollingTask?.cancel(true)
        hudClient.unbind()
        broadcaster.close()
        scheduler.shutdownNow()
        currentState = currentState.copy(
            serviceRunning = false,
            naviKingConnected = false,
            statusText = "背景服務已停止"
        )
        notifyObserversState()
        appendLog("HudBridgeService onDestroy")
    }

    override fun onBind(intent: Intent?): IBinder? = null

    // ==================== NaviKingHudClient.Listener ====================

    override fun onConnectionStateChanged(connected: Boolean, message: String) {
        appendLog(message)
        publishState(status = message)
    }

    override fun onTickCallbackReceived(tickCount: Long) {
        // 保留 Code 25 (EngineUpdatePreSecond) 註冊以維持導航王 HUD 模組活躍；
        // 實際資料拉取與 UDP 廣播統一由 10Hz (100ms) 主動輪詢排程器負責。
        lastEngineTickCount = tickCount
    }

    override fun onLog(message: String) {
        appendLog(message)
    }

    // ==================== 背景自動跟隨與 10Hz 主動輪詢排程 ====================

    /**
     * 每 3 秒巡檢一次導航王連線狀態：
     * 若尚未連線且偵測到車機上有 com.kingwaytek.hud 服務，立即自動 bindService。
     */
    private fun startWatchdogLoop() {
        watchdogTask?.cancel(false)
        watchdogTask = scheduler.scheduleWithFixedDelay({
            try {
                if (!isSimulatorEnabled.get() && !hudClient.isConnected()) {
                    val now = SystemClock.elapsedRealtime()
                    if (now - lastAutoBindAttemptMs >= 3000L) {
                        lastAutoBindAttemptMs = now
                        val target = hudClient.diagnoseAndFindTarget(verbose = false)
                        if (target != null) {
                            hudClient.bind(verbose = false)
                        }
                    }
                }
            } catch (e: Exception) {
                appendLog("背景巡檢例外: ${e.message}")
            }
        }, 1, 3, TimeUnit.SECONDS)
    }

    /**
     * 統一的 10Hz (每 100ms) 主動輪詢與廣播排程器：
     * - 模擬器開啟時：每 100ms 產生模擬幀並廣播。
     * - 實機模式時：每 100ms 主動從導航王 HudAdapter 拉取最新數據，
     *   僅在導航王引擎就緒 (isEngineReady == true) 時對外廣播。
     */
    private fun startPollingLoop() {
        pollingTask?.cancel(false)
        pollingTask = scheduler.scheduleWithFixedDelay({
            try {
                val wantImg = isSendImageEnabled.get()
                if (isSimulatorEnabled.get()) {
                    val snap = simulator.nextSnapshot(includeImage = wantImg)
                    dispatchSnapshot(snap)
                } else if (hudClient.isConnected()) {
                    val snap = hudClient.fetchSnapshot(fetchBitmap = wantImg) ?: return@scheduleWithFixedDelay
                    if (snap.isEngineReady) {
                        dispatchSnapshot(snap)
                    }
                }
            } catch (e: Exception) {
                appendLog("10Hz 輪詢排程例外: ${e.message}")
            }
        }, 100L, POLL_INTERVAL_MS, TimeUnit.MILLISECONDS)
    }

    /**
     * 統一的發送管線（實機與模擬器共用）：
     * 1. 產生遞增 seq
     * 2. 廣播 JSON + 獨立高品質圖像分片
     * 3. 節流更新通知列 (1Hz) 並即時通知 UI 預覽
     */
    private fun dispatchSnapshot(snapshot: HudSnapshot) {
        val seq = seqGenerator.incrementAndGet()
        val sendImg = isSendImageEnabled.get()
        val result = broadcaster.broadcastFrame(snapshot, seq, sendImage = sendImg)

        if (result.error != null) {
            appendLog("UDP 廣播失敗 (seq=$seq): ${result.error}")
        }

        // 產出供 UI 預覽的 JSON 文字（不含 Base64，閱讀非常乾淨）
        val previewMeta = if (result.imageBytes > 0 && snapshot.junctionBitmap != null) {
            HudImageMeta(
                format = "jpeg",
                width = snapshot.junctionBitmap.width,
                height = snapshot.junctionBitmap.height,
                totalBytes = result.imageBytes,
                chunkCount = result.imageChunks,
                imageSeq = seq
            )
        } else {
            null
        }
        val jsonPreview = HudJsonSerializer.toJsonString(snapshot, seq, previewMeta)

        latestSnapshot = snapshot
        latestJsonPreview = jsonPreview

        val targetDesc = result.targetAddresses.joinToString(", ")
        val statusMsg = if (snapshot.source == "simulator") {
            "模擬 10Hz 廣播中 | seq=$seq | Port ${UdpHudBroadcaster.DEFAULT_PORT}"
        } else {
            "導航王 10Hz 廣播中 | seq=$seq | Tick=$lastEngineTickCount"
        }

        currentState = BridgeRuntimeState(
            serviceRunning = true,
            simulatorEnabled = isSimulatorEnabled.get(),
            sendImageEnabled = sendImg,
            naviKingConnected = hudClient.isConnected(),
            statusText = statusMsg,
            txCount = seq,
            lastJsonBytes = result.jsonBytes,
            lastImageBytes = result.imageBytes,
            lastImageChunks = result.imageChunks,
            lastBroadcastTargets = targetDesc
        )

        val nowMs = SystemClock.elapsedRealtime()
        if (nowMs - lastNotifyUpdateMs >= NOTIFY_THROTTLE_MS) {
            lastNotifyUpdateMs = nowMs
            updateNotification(statusMsg)
        }

        notifyObserversState()
        for (obs in observers) {
            obs.onSnapshotUpdated(snapshot, seq, jsonPreview)
        }
    }

    // ==================== 前景服務通知與偏好儲存 ====================

    private fun startForegroundInternal(contentText: String) {
        createNotificationChannel()
        val notification = buildNotification(contentText)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java) ?: return
            val channel = NotificationChannel(
                CHANNEL_ID,
                "NaviKing HUD 背景廣播服務",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "保持與導航王連線並以 10Hz 透過 UDP 廣播 HUD 資訊給 Comma 裝置"
            }
            nm.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(contentText: String): Notification {
        val openIntent = Intent(this, MainActivity::class.java)
        val piFlags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        } else {
            PendingIntent.FLAG_UPDATE_CURRENT
        }
        val pendingIntent = PendingIntent.getActivity(this, 0, openIntent, piFlags)

        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }

        return builder
            .setContentTitle("NaviKing HUD Bridge (10Hz | UDP 5566)")
            .setContentText(contentText)
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setContentIntent(pendingIntent)
            .setOngoing(true)
            .build()
    }

    private fun updateNotification(contentText: String) {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        nm.notify(NOTIFICATION_ID, buildNotification(contentText))
    }

    private fun publishState(status: String) {
        currentState = currentState.copy(
            serviceRunning = true,
            simulatorEnabled = isSimulatorEnabled.get(),
            sendImageEnabled = isSendImageEnabled.get(),
            naviKingConnected = hudClient.isConnected(),
            statusText = status
        )
        updateNotification(status)
        notifyObserversState()
    }

    private fun notifyObserversState() {
        val state = currentState
        for (obs in observers) {
            obs.onServiceStateUpdated(state)
        }
    }

    private fun loadPrefs() {
        val prefs = getSharedPreferences(PREF_NAME, MODE_PRIVATE)
        // 預設關閉模擬模式，安裝後直接自動跟隨導航王
        isSimulatorEnabled.set(prefs.getBoolean(KEY_SIMULATOR, false))
        isSendImageEnabled.set(prefs.getBoolean(KEY_SEND_IMAGE, true))
    }

    private fun savePrefs(sim: Boolean, img: Boolean) {
        getSharedPreferences(PREF_NAME, MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_SIMULATOR, sim)
            .putBoolean(KEY_SEND_IMAGE, img)
            .apply()
    }
}
