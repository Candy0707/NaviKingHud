package com.candypilot.navikinghudverifier

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.graphics.Bitmap
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.os.Parcel
import android.os.RemoteException

/**
 * 導航王 (com.kingwaytek.*) HUD AIDL 零依賴直連客戶端
 *
 * 透過直接呼叫 IBinder.transact() 與導航王 EngineService 的 HudAdapter 溝通，
 * 完全隔離原 APK，不需引用任何導航王 AIDL 或 JAR 檔案。
 *
 * v2 修正：
 * - 新增動態掃描機制 (queryIntentServices)，自動尋找車機上宣告 com.kingwaytek.hud 的實際套件與服務。
 * - 加入完整安裝環境診斷 Log，快速排查 bindService 回傳 false 的根因。
 */
class NaviKingHudClient(
    private val context: Context,
    private val listener: Listener
) {

    interface Listener {
        fun onConnectionStateChanged(connected: Boolean, message: String)
        fun onTickCallbackReceived(tickCount: Long)
        fun onLog(message: String)
    }

    companion object {
        // 預設目標導航王套件與服務資訊（當動態掃描找不到時作為備援嘗試）
        const val DEFAULT_TARGET_PACKAGE = "com.kingwaytek.a5i_3d.plus"
        const val DEFAULT_TARGET_SERVICE = "com.kingwaytek.service.EngineService"
        const val ACTION_HUD = "com.kingwaytek.hud"
        const val ACTION_COMMON = "com.kingwaytek.action"

        // 診斷用：常見導航王套件名稱清單
        private val KNOWN_NAVIKING_PACKAGES = listOf(
            "com.kingwaytek.a5i_3d.plus",
            "com.kingwaytek.a5i_3d",
            "com.kingwaytek.navikinga6",
            "com.kingwaytek.naviking3d",
            "com.kingwaytek.naviking.n5"
        )

        // EngineService.onBind 驗證 HUD 來源的必要 Extra
        const val EXTRA_BIND_FROM = "BindServiceFrom"
        const val EXTRA_BIND_VALUE = "FROM_NAVIKING_HUD"

        // AIDL Interface Descriptor (必須與原 APK 完全一致)
        private const val DESCRIPTOR_HUD_ADAPTER = "com.kingwaytek.service.HudAdapter"
        private const val DESCRIPTOR_UPDATE_CB = "com.kingwaytek.service.EngineUpdatePreSecond"

        // HudAdapter Transaction Codes (嚴格對照反編譯後的 onTransact switch-case)
        private const val TX_IS_ENGINE_READY = 1        // i2(): boolean
        private const val TX_IS_GPS_ACTIVE = 3          // r2(): boolean
        private const val TX_IS_NAVIGATING = 4          // b0(): boolean
        private const val TX_GET_ROUTE_DATA = 5         // c2(): RouteData
        private const val TX_GET_AI_CAMERA = 6          // q2(): AiCameraInfo
        private const val TX_GET_SECTION_CAMERA = 7     // d0(): SectionCameraInfo
        private const val TX_GET_ROAD_SPEED_LIMIT = 8   // Q1(): int
        private const val TX_GET_JUNCTION_MODE = 13     // m0(): int (1=擴充視圖, 6=擬真路口圖)
        private const val TX_GET_ENTRY_REMAIN_DIST = 15 // m2(): int
        private const val TX_GET_EXT_VIEW_BITMAP = 16   // R0(): Bitmap
        private const val TX_GET_JUNCTION_BITMAP = 17   // x(): Bitmap
        private const val TX_GET_FIXED_CAM_DIST = 18    // j2(): int
        private const val TX_GET_FIXED_CAM_TYPE = 19    // Q(): int (-999 表示無測速)
        private const val TX_GET_CURRENT_ROAD = 20      // z(): String
        private const val TX_GET_CITY_NAME = 21         // W0(): String
        private const val TX_GET_REMAIN_DIST = 22       // h0(): int
        private const val TX_GET_REMAIN_TIME = 23       // a2(): int
        private const val TX_GET_ETA_TIME = 24          // U(): int
        private const val TX_REGISTER_CALLBACK = 25     // c0(EngineUpdatePreSecond): void
        private const val TX_GET_CURRENT_SPEED = 26     // x0(): int
        private const val TX_GET_DISPLAY_MODE = 27      // G0(): int
    }

    @Volatile
    private var hudBinder: IBinder? = null

    @Volatile
    private var isBound: Boolean = false

    @Volatile
    private var tickCount: Long = 0L

    /**
     * 實作 com.kingwaytek.service.EngineUpdatePreSecond 的 Binder 端點
     * 導航王引擎每秒會透過 Transaction 1 (W1) 通知此端點。
     */
    private val updateCallbackBinder = object : Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            return when (code) {
                INTERFACE_TRANSACTION -> {
                    reply?.writeString(DESCRIPTOR_UPDATE_CB)
                    true
                }
                1 -> {
                    data.enforceInterface(DESCRIPTOR_UPDATE_CB)
                    tickCount += 1
                    listener.onTickCallbackReceived(tickCount)
                    reply?.writeNoException()
                    true
                }
                else -> super.onTransact(code, data, reply, flags)
            }
        }
    }

    /**
     * ServiceConnection 監聽與導航王 EngineService 的連線狀態
     */
    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            if (service == null) {
                listener.onConnectionStateChanged(false, "onServiceConnected 收到空的 IBinder")
                return
            }
            hudBinder = service
            listener.onLog("onServiceConnected: ${name?.flattenToShortString()}")
            listener.onLog("已取得 HudAdapter IBinder (descriptor=${safeGetInterfaceDescriptor(service)})，開始註冊每秒回呼...")
            val registered = registerUpdateCallback(updateCallbackBinder)
            listener.onConnectionStateChanged(
                true,
                if (registered) "已連線並註冊每秒回呼 (Code 25)" else "已連線但註冊回呼失敗"
            )
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            hudBinder = null
            listener.onConnectionStateChanged(false, "與導航王 Service 連線中斷")
        }

        override fun onBindingDied(name: ComponentName?) {
            hudBinder = null
            listener.onConnectionStateChanged(false, "導航王 Service Binding 已死亡 (onBindingDied)")
        }

        override fun onNullBinding(name: ComponentName?) {
            hudBinder = null
            listener.onConnectionStateChanged(false, "導航王回傳 Null Binding (請確認參數)")
        }
    }

    /**
     * 掃描車機上所有符合 com.kingwaytek.hud / com.kingwaytek.action 的服務與已知導航王套件，
     * 輸出詳細診斷 Log，並回傳找到的第一個目標 ComponentName。
     */
    fun diagnoseAndFindTarget(): ComponentName? {
        listener.onLog("--- 開始診斷掃描 (Android API ${Build.VERSION.SDK_INT}) ---")
        val pm = context.packageManager

        // 1. 掃描宣告 com.kingwaytek.hud 的 Service
        val hudServices = queryServicesCompat(pm, Intent(ACTION_HUD))
        listener.onLog("掃描 Action [$ACTION_HUD] 找到 ${hudServices.size} 個服務：")
        for (ri in hudServices) {
            val si = ri.serviceInfo
            listener.onLog(
                "  -> pkg=${si.packageName}, cls=${si.name}, exported=${si.exported}, " +
                    "enabled=${si.enabled}, perm=${si.permission ?: "none"}"
            )
        }

        // 2. 若找不到 hud，改掃描 com.kingwaytek.action 確認是否有其他版本導航王
        if (hudServices.isEmpty()) {
            val commonServices = queryServicesCompat(pm, Intent(ACTION_COMMON))
            listener.onLog("掃描 Action [$ACTION_COMMON] 找到 ${commonServices.size} 個服務：")
            for (ri in commonServices) {
                val si = ri.serviceInfo
                listener.onLog(
                    "  -> pkg=${si.packageName}, cls=${si.name}, exported=${si.exported}, " +
                        "enabled=${si.enabled}, perm=${si.permission ?: "none"}"
                )
            }
        }

        // 3. 逐一檢查常見導航王套件是否安裝於本機
        listener.onLog("檢查常見導航王套件安裝狀態：")
        for (pkg in KNOWN_NAVIKING_PACKAGES) {
            val versionInfo = getInstalledVersionCompat(pm, pkg)
            if (versionInfo != null) {
                listener.onLog("  [已安裝] $pkg ($versionInfo)")
            }
        }
        listener.onLog("--- 診斷掃描結束 ---")

        // 優先回傳掃描到的第一個 exported=true 的 HUD 服務；否則回傳第一筆掃描結果
        val preferred = hudServices.firstOrNull { it.serviceInfo.exported } ?: hudServices.firstOrNull()
        return preferred?.serviceInfo?.let { ComponentName(it.packageName, it.name) }
    }

    /**
     * 發起綁定導航王 EngineService（自動透過動態掃描定位實際安裝的套件與服務）
     */
    fun bind(): Boolean {
        if (isBound) {
            listener.onLog("目前已經處於綁定狀態")
            return true
        }

        val discoveredTarget = diagnoseAndFindTarget()
        val targetComponent = discoveredTarget ?: ComponentName(DEFAULT_TARGET_PACKAGE, DEFAULT_TARGET_SERVICE)

        if (discoveredTarget != null) {
            listener.onLog("使用動態掃描結果進行綁定：${targetComponent.flattenToShortString()}")
        } else {
            listener.onLog("動態掃描未發現 $ACTION_HUD 服務，退回預設目標嘗試綁定：${targetComponent.flattenToShortString()}")
        }

        val intent = Intent(ACTION_HUD).apply {
            component = targetComponent
            putExtra(EXTRA_BIND_FROM, EXTRA_BIND_VALUE)
        }

        return try {
            val ok = context.bindService(intent, serviceConnection, Context.BIND_AUTO_CREATE)
            isBound = ok
            if (ok) {
                listener.onLog("bindService 回傳 true，等待 onServiceConnected...")
            } else {
                listener.onConnectionStateChanged(
                    false,
                    "bindService 回傳 false (target=${targetComponent.flattenToShortString()})"
                )
            }
            ok
        } catch (e: SecurityException) {
            listener.onConnectionStateChanged(false, "權限不足無法綁定 (SecurityException): ${e.message}")
            false
        } catch (e: Exception) {
            listener.onConnectionStateChanged(false, "綁定例外 (${e.javaClass.simpleName}): ${e.message}")
            false
        }
    }

    /**
     * 解除綁定並註銷每秒回呼
     */
    fun unbind() {
        if (hudBinder != null) {
            // 傳入 null 解除導航王內部的 EngineUpdatePreSecond 註冊
            registerUpdateCallback(null)
        }
        if (isBound) {
            try {
                context.unbindService(serviceConnection)
            } catch (e: Exception) {
                listener.onLog("unbindService 例外: ${e.message}")
            }
        }
        isBound = false
        hudBinder = null
        listener.onConnectionStateChanged(false, "已手動斷開連線")
    }

    fun isConnected(): Boolean = hudBinder?.isBinderAlive == true

    /**
     * 一次拉取所有 HUD 關鍵欄位，回傳快照物件
     * @param fetchBitmap 是否同時抓取路口放大圖（Bitmap 跨行程傳輸較耗頻寬，可視需求開關）
     */
    fun fetchSnapshot(fetchBitmap: Boolean): HudSnapshot? {
        val binder = hudBinder ?: return null
        if (!binder.isBinderAlive) return null

        val isEngineReady = transactBoolean(binder, TX_IS_ENGINE_READY)
        val isGpsActive = transactBoolean(binder, TX_IS_GPS_ACTIVE)
        val isNavigating = transactBoolean(binder, TX_IS_NAVIGATING)
        val currentSpeed = transactInt(binder, TX_GET_CURRENT_SPEED)
        val roadSpeedLimit = transactInt(binder, TX_GET_ROAD_SPEED_LIMIT)
        val currentRoadName = transactString(binder, TX_GET_CURRENT_ROAD)
        val cityName = transactString(binder, TX_GET_CITY_NAME)
        val routeData = transactParcelable(binder, TX_GET_ROUTE_DATA) { HudRouteData.readFromParcel(it) }
        val remainDist = transactInt(binder, TX_GET_REMAIN_DIST)
        val remainTime = transactInt(binder, TX_GET_REMAIN_TIME)
        val etaTime = transactInt(binder, TX_GET_ETA_TIME)
        val entryRemainDist = transactInt(binder, TX_GET_ENTRY_REMAIN_DIST)
        val fixedCameraType = transactInt(binder, TX_GET_FIXED_CAM_TYPE, defaultValue = -999)
        val fixedCameraDist = transactInt(binder, TX_GET_FIXED_CAM_DIST)
        val sectionCameraInfo = transactParcelable(binder, TX_GET_SECTION_CAMERA) { HudSectionCameraInfo.readFromParcel(it) }
        val aiCameraInfo = transactParcelable(binder, TX_GET_AI_CAMERA) { HudAiCameraInfo.readFromParcel(it) }
        val junctionMode = transactInt(binder, TX_GET_JUNCTION_MODE, defaultValue = -1)
        val displayMode = transactInt(binder, TX_GET_DISPLAY_MODE, defaultValue = 1)

        val bitmap = if (fetchBitmap) {
            when (junctionMode) {
                1 -> transactBitmap(binder, TX_GET_EXT_VIEW_BITMAP)
                6 -> transactBitmap(binder, TX_GET_JUNCTION_BITMAP)
                else -> null
            }
        } else {
            null
        }

        return HudSnapshot(
            timestampMs = System.currentTimeMillis(),
            isEngineReady = isEngineReady,
            isGpsActive = isGpsActive,
            isNavigating = isNavigating,
            currentSpeed = currentSpeed,
            roadSpeedLimit = roadSpeedLimit,
            currentRoadName = currentRoadName,
            cityName = cityName,
            routeData = routeData,
            remainDist = remainDist,
            remainTime = remainTime,
            etaTime = etaTime,
            entryRemainDist = entryRemainDist,
            fixedCameraType = fixedCameraType,
            fixedCameraDist = fixedCameraDist,
            sectionCameraInfo = sectionCameraInfo,
            aiCameraInfo = aiCameraInfo,
            junctionMode = junctionMode,
            displayMode = displayMode,
            junctionBitmap = bitmap
        )
    }

    // ==================== PackageManager 相容輔助方法 ====================

    @Suppress("DEPRECATION")
    private fun queryServicesCompat(pm: PackageManager, intent: Intent): List<ResolveInfo> {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.queryIntentServices(intent, PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_ALL.toLong()))
        } else {
            pm.queryIntentServices(intent, PackageManager.MATCH_ALL)
        }
    }

    @Suppress("DEPRECATION")
    private fun getInstalledVersionCompat(pm: PackageManager, packageName: String): String? {
        return try {
            val pi = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0))
            } else {
                pm.getPackageInfo(packageName, 0)
            }
            val code = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) pi.longVersionCode else pi.versionCode.toLong()
            "v${pi.versionName} / code=$code"
        } catch (_: PackageManager.NameNotFoundException) {
            null
        } catch (e: Exception) {
            "查詢例外: ${e.message}"
        }
    }

    private fun safeGetInterfaceDescriptor(binder: IBinder): String {
        return try {
            binder.interfaceDescriptor ?: "null"
        } catch (e: Exception) {
            "error:${e.message}"
        }
    }

    // ==================== 底層 Binder Transact 封裝 ====================

    private fun registerUpdateCallback(callback: IBinder?): Boolean {
        val binder = hudBinder ?: return false
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            data.writeInterfaceToken(DESCRIPTOR_HUD_ADAPTER)
            data.writeStrongBinder(callback)
            binder.transact(TX_REGISTER_CALLBACK, data, reply, 0)
            reply.readException()
            true
        } catch (e: RemoteException) {
            listener.onLog("註冊回呼失敗 (Code 25): ${e.message}")
            false
        } finally {
            reply.recycle()
            data.recycle()
        }
    }

    private fun transactBoolean(binder: IBinder, code: Int): Boolean {
        return transactInt(binder, code, 0) != 0
    }

    private fun transactInt(binder: IBinder, code: Int, defaultValue: Int = 0): Int {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            data.writeInterfaceToken(DESCRIPTOR_HUD_ADAPTER)
            binder.transact(code, data, reply, 0)
            reply.readException()
            reply.readInt()
        } catch (e: Exception) {
            defaultValue
        } finally {
            reply.recycle()
            data.recycle()
        }
    }

    private fun transactString(binder: IBinder, code: Int): String {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            data.writeInterfaceToken(DESCRIPTOR_HUD_ADAPTER)
            binder.transact(code, data, reply, 0)
            reply.readException()
            reply.readString().orEmpty()
        } catch (e: Exception) {
            ""
        } finally {
            reply.recycle()
            data.recycle()
        }
    }

    private fun <T> transactParcelable(binder: IBinder, code: Int, reader: (Parcel) -> T): T? {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            data.writeInterfaceToken(DESCRIPTOR_HUD_ADAPTER)
            binder.transact(code, data, reply, 0)
            reply.readException()
            // AIDL 規則：先寫入 1 表示物件非空，0 表示 null
            if (reply.readInt() != 0) reader(reply) else null
        } catch (e: Exception) {
            null
        } finally {
            reply.recycle()
            data.recycle()
        }
    }

    private fun transactBitmap(binder: IBinder, code: Int): Bitmap? {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            data.writeInterfaceToken(DESCRIPTOR_HUD_ADAPTER)
            binder.transact(code, data, reply, 0)
            reply.readException()
            if (reply.readInt() != 0) {
                Bitmap.CREATOR.createFromParcel(reply)
            } else {
                null
            }
        } catch (e: Exception) {
            null
        } finally {
            reply.recycle()
            data.recycle()
        }
    }
}
