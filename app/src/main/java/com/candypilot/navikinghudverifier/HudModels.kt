package com.candypilot.navikinghudverifier

import android.graphics.Bitmap
import android.os.Parcel
import org.json.JSONArray
import org.json.JSONObject

/**
 * 對應導航王 com.kingwaytek.engine.struct.RouteData (HudAdapter Transaction 5)
 * Parcel 讀取順序嚴格對齊原 APK 的 writeToParcel：
 * 1. nearCrossDist (Int)
 * 2. turnResName (String)
 * 3. next_road_name (String)
 */
data class HudRouteData(
    val nearCrossDist: Int,
    val turnResName: String,
    val nextRoadName: String
) {
    companion object {
        fun readFromParcel(parcel: Parcel): HudRouteData {
            val nearCrossDist = parcel.readInt()
            val turnResName = parcel.readString().orEmpty()
            val nextRoadName = parcel.readString().orEmpty()
            return HudRouteData(nearCrossDist, turnResName, nextRoadName)
        }
    }
}

/**
 * 對應導航王 com.kingwaytek.engine.struct.AiCameraInfo (HudAdapter Transaction 6)
 * Parcel 讀取順序嚴格對齊原 APK 的 writeToParcel：
 * 1. remainDist (Double)
 * 2. endX (Double)
 * 3. endY (Double)
 * 4. type (Int)
 * 5. cameraTypeBits (Long)
 */
data class HudAiCameraInfo(
    val remainDist: Double,
    val endX: Double,
    val endY: Double,
    val type: Int,
    val cameraTypeBits: Long
) {
    companion object {
        fun readFromParcel(parcel: Parcel): HudAiCameraInfo {
            val remainDist = parcel.readDouble()
            val endX = parcel.readDouble()
            val endY = parcel.readDouble()
            val type = parcel.readInt()
            val cameraTypeBits = parcel.readLong()
            return HudAiCameraInfo(remainDist, endX, endY, type, cameraTypeBits)
        }
    }
}

/**
 * 對應導航王 com.kingwaytek.engine.struct.SectionCameraInfo (HudAdapter Transaction 7)
 * Parcel 讀取順序嚴格對齊原 APK 的 writeToParcel (共 17 個欄位)
 */
data class HudSectionCameraInfo(
    val startX: Int,
    val startY: Int,
    val endX: Int,
    val endY: Int,
    val type: Int,
    val limit: Int,
    val remainDistanceToStart: Double,
    val remainDistanceToEnd: Double,
    val sectionDistance: Double,
    val enteringTime: Double,
    val minTravelTime: Int,
    val legalTravelTime: Int,
    val travelTime: Int,
    val averageSpeed: Int,
    val advisorySpeed: Int,
    val isTunnelMode: Boolean,
    val isSpeeding: Boolean
) {
    companion object {
        fun readFromParcel(parcel: Parcel): HudSectionCameraInfo {
            val startX = parcel.readInt()
            val startY = parcel.readInt()
            val endX = parcel.readInt()
            val endY = parcel.readInt()
            val type = parcel.readInt()
            val limit = parcel.readInt()
            val remainDistanceToStart = parcel.readDouble()
            val remainDistanceToEnd = parcel.readDouble()
            val sectionDistance = parcel.readDouble()
            val enteringTime = parcel.readDouble()
            val minTravelTime = parcel.readInt()
            val legalTravelTime = parcel.readInt()
            val travelTime = parcel.readInt()
            val averageSpeed = parcel.readInt()
            val advisorySpeed = parcel.readInt()
            val isTunnelMode = parcel.readInt() == 1
            val isSpeeding = parcel.readInt() == 1
            return HudSectionCameraInfo(
                startX = startX,
                startY = startY,
                endX = endX,
                endY = endY,
                type = type,
                limit = limit,
                remainDistanceToStart = remainDistanceToStart,
                remainDistanceToEnd = remainDistanceToEnd,
                sectionDistance = sectionDistance,
                enteringTime = enteringTime,
                minTravelTime = minTravelTime,
                legalTravelTime = legalTravelTime,
                travelTime = travelTime,
                averageSpeed = averageSpeed,
                advisorySpeed = advisorySpeed,
                isTunnelMode = isTunnelMode,
                isSpeeding = isSpeeding
            )
        }
    }
}

/**
 * 每次從導航王或模擬器產生的完整 HUD 快照資料
 *
 * v6 修正對照（依反編譯 SpeedDigit.java 與 com.kingwaytek.navi.h 驗證）：
 * - currentSpeed        : Code 2  (ApiProxy_getInteger(4, 0)) 真實車速 (km/h)
 * - roadSpeedLimit      : Code 8  (MM_GetCurrentRoadSpeed)    當前道路速限 (km/h)
 * - headingDeg          : Code 26 (navi.h.a(true))            車頭方位角 (0~360 度)
 * - fixedCameraAlert    : Code 9  (ApiProxy_getInteger(5, 0)) 測速警示狀態數值
 * - fixedCameraLimitKph : Code 10 (ApiProxy_getInteger(7, 0)) 固定測速照相速限 (km/h)
 */
data class HudSnapshot(
    val timestampMs: Long,
    val source: String, // "naviking" 或 "simulator"
    val isEngineReady: Boolean,
    val isGpsActive: Boolean,
    val isNavigating: Boolean,
    val currentSpeed: Int,
    val roadSpeedLimit: Int,
    val headingDeg: Int,
    val currentRoadName: String,
    val cityName: String,
    val routeData: HudRouteData?,
    val remainDist: Int,
    val remainTime: Int,
    val etaTime: Int,
    val entryRemainDist: Int,
    val fixedCameraType: Int,
    val fixedCameraDist: Int,
    val fixedCameraSpeedLimit: Int,
    val fixedCameraAlert: Int,
    val sectionCameraInfo: HudSectionCameraInfo?,
    val aiCameraInfo: HudAiCameraInfo?,
    val junctionMode: Int,
    val displayMode: Int,
    val junctionBitmap: Bitmap?
)

/**
 * 圖像獨立分片傳輸的中繼資訊（寫入 JSON 供接收端同步重組，不含 Base64 像素資料）
 */
data class HudImageMeta(
    val format: String,
    val width: Int,
    val height: Int,
    val totalBytes: Int,
    val chunkCount: Int,
    val imageSeq: Int
)

/**
 * 將 HudSnapshot 序列化為純語意字串 JSON（不包含任何 mode / type 數字代號欄位）
 */
object HudJsonSerializer {

    // 對應 com.kingwaytek.navi.h.a 的八方位名稱表
    private val HEADING_DIRECTIONS = arrayOf("北", "東北", "東", "東南", "南", "西南", "西", "西北")

    /**
     * 將車頭方位角 (0~360 度) 轉為中文八方位字串（與導航王 navi.h.a.b 邏輯完全一致）
     */
    fun mapHeadingDirection(rawDeg: Int): String {
        val normalized = ((rawDeg % 360) + 360) % 360
        var shifted = normalized + 22.5f
        if (shifted >= 360.0f) {
            shifted -= 360.0f
        }
        val idx = (shifted / 45.0f).toInt().coerceIn(0, HEADING_DIRECTIONS.lastIndex)
        return HEADING_DIRECTIONS[idx]
    }

    /**
     * 將路口圖原始整數代碼轉為可讀字串
     */
    fun mapJunctionViewLabel(rawCode: Int): String = when (rawCode) {
        1 -> "ext_view"
        6 -> "junction_3d"
        else -> "none"
    }

    /**
     * 將顯示主題原始整數代碼轉為可讀字串
     */
    fun mapThemeLabel(rawCode: Int): String = when (rawCode) {
        0 -> "day"
        1 -> "day"
        2 -> "night"
        else -> "auto"
    }

    /**
     * 將固定測速 CPF_Type 整數代碼轉為可讀字串
     * 導航王無測速時回傳 -999
     */
    fun mapFixedCameraLabel(rawCode: Int): String = when (rawCode) {
        0 -> "fixed_speed_camera"
        1 -> "fixed_speed_camera"
        2 -> "red_light_camera"
        3 -> "mobile_speed_camera"
        4 -> "elevated_speed_camera"
        5 -> "highway_speed_camera"
        else -> "speed_camera_$rawCode"
    }

    /**
     * 將區間測速代碼轉為可讀字串
     */
    fun mapSectionCameraLabel(sc: HudSectionCameraInfo): String {
        return if (sc.isTunnelMode) "tunnel_section_speed_camera" else "section_speed_camera"
    }

    /**
     * 將科技執法代碼與位元遮罩轉為可讀字串清單
     */
    fun mapAiCameraLabel(ai: HudAiCameraInfo): String {
        return "tech_enforcement_${ai.type}"
    }

    fun mapAiViolationTags(bits: Long): List<String> {
        if (bits == 0L) return listOf("general_enforcement")
        val tags = mutableListOf<String>()
        for (bit in 0 until 32) {
            if ((bits and (1L shl bit)) != 0L) {
                tags.add("rule_bit_$bit")
            }
        }
        return if (tags.isEmpty()) listOf("general_enforcement") else tags
    }

    /**
     * 產生準備透過 UDP 廣播的 JSON 字串
     * 注意：所有欄位皆避免使用 mode / type，全面改用語意字串描述。
     */
    fun toJsonString(
        snapshot: HudSnapshot,
        seq: Int,
        imageMeta: HudImageMeta?
    ): String {
        val root = JSONObject()
        root.put("version", "1.1")
        root.put("seq", seq)
        root.put("ts_ms", snapshot.timestampMs)
        root.put("source", snapshot.source)

        // 系統與導航狀態
        val stateObj = JSONObject().apply {
            put("engine_ready", snapshot.isEngineReady)
            put("gps_active", snapshot.isGpsActive)
            put("navigating", snapshot.isNavigating)
            put("junction_view", mapJunctionViewLabel(snapshot.junctionMode))
            put("theme", mapThemeLabel(snapshot.displayMode))
        }
        root.put("state", stateObj)

        // 車速、方位角與當前道路資訊（自動清理前後多餘空白）
        val motionObj = JSONObject().apply {
            put("speed_kph", snapshot.currentSpeed)
            put("speed_limit_kph", snapshot.roadSpeedLimit)
            put("heading_deg", snapshot.headingDeg)
            put("heading_dir", mapHeadingDirection(snapshot.headingDeg))
            put("road_name", snapshot.currentRoadName.trim())
            put("city_name", snapshot.cityName.trim())
        }
        root.put("motion", motionObj)

        // 轉向與剩餘路徑資訊
        if (snapshot.routeData != null) {
            val routeObj = JSONObject().apply {
                put("near_cross_dist_m", snapshot.routeData.nearCrossDist)
                put("turn_icon", snapshot.routeData.turnResName)
                put("next_road_name", snapshot.routeData.nextRoadName.trim())
                put("remain_dist_m", snapshot.remainDist)
                put("remain_time_s", snapshot.remainTime)
                put("eta_time", snapshot.etaTime)
                put("entry_remain_dist_m", snapshot.entryRemainDist)
            }
            root.put("route", routeObj)
        } else {
            root.put("route", JSONObject.NULL)
        }

        // 固定測速照相（-999 表示無測速；一併附帶 Code 10 測速照相速限）
        if (snapshot.fixedCameraType != -999 && snapshot.fixedCameraDist > 0) {
            val fixedObj = JSONObject().apply {
                put("camera", mapFixedCameraLabel(snapshot.fixedCameraType))
                put("dist_m", snapshot.fixedCameraDist)
                put("limit_kph", snapshot.fixedCameraSpeedLimit.coerceAtLeast(0))
            }
            root.put("fixed_camera", fixedObj)
        } else {
            root.put("fixed_camera", JSONObject.NULL)
        }

        // 區間測速
        val sc = snapshot.sectionCameraInfo
        if (sc != null) {
            val secObj = JSONObject().apply {
                put("camera", mapSectionCameraLabel(sc))
                put("limit_kph", sc.limit)
                put("average_speed_kph", sc.averageSpeed)
                put("advisory_speed_kph", sc.advisorySpeed)
                put("remain_to_start_m", sc.remainDistanceToStart)
                put("remain_to_end_m", sc.remainDistanceToEnd)
                put("section_dist_m", sc.sectionDistance)
                put("is_tunnel", sc.isTunnelMode)
                put("is_speeding", sc.isSpeeding)
            }
            root.put("section_camera", secObj)
        } else {
            root.put("section_camera", JSONObject.NULL)
        }

        // 科技執法
        val ai = snapshot.aiCameraInfo
        if (ai != null) {
            val aiObj = JSONObject().apply {
                put("camera", mapAiCameraLabel(ai))
                put("dist_m", ai.remainDist)
                put("violations", JSONArray(mapAiViolationTags(ai.cameraTypeBits)))
            }
            root.put("ai_camera", aiObj)
        } else {
            root.put("ai_camera", JSONObject.NULL)
        }

        // 獨立分片圖像同步中繼資料（圖像本身不塞進 JSON，由 NKIM 二進位封包同步傳送）
        if (imageMeta != null) {
            val imgObj = JSONObject().apply {
                put("format", imageMeta.format)
                put("width", imageMeta.width)
                put("height", imageMeta.height)
                put("bytes", imageMeta.totalBytes)
                put("chunks", imageMeta.chunkCount)
                put("image_seq", imageMeta.imageSeq)
            }
            root.put("image", imgObj)
        } else {
            root.put("image", JSONObject.NULL)
        }

        return root.toString()
    }
}
