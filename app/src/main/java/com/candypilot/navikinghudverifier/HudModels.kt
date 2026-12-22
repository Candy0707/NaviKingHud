package com.candypilot.navikinghudverifier

import android.graphics.Bitmap
import android.os.Parcel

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
 * 每次從導航王拉取的完整 HUD 快照資料
 */
data class HudSnapshot(
    val timestampMs: Long,
    val isEngineReady: Boolean,
    val isGpsActive: Boolean,
    val isNavigating: Boolean,
    val currentSpeed: Int,
    val roadSpeedLimit: Int,
    val currentRoadName: String,
    val cityName: String,
    val routeData: HudRouteData?,
    val remainDist: Int,
    val remainTime: Int,
    val etaTime: Int,
    val entryRemainDist: Int,
    val fixedCameraType: Int,
    val fixedCameraDist: Int,
    val sectionCameraInfo: HudSectionCameraInfo?,
    val aiCameraInfo: HudAiCameraInfo?,
    val junctionMode: Int,
    val displayMode: Int,
    val junctionBitmap: Bitmap?
)
