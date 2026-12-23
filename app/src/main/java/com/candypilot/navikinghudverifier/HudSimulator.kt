package com.candypilot.navikinghudverifier

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF

/**
 * 內建導航王 HUD 模擬器
 *
 * 用途：
 * 在尚未連上真實車機導航王前，產生每秒動態變化的導航數據與高解析度 (640x360) 模擬路口圖，
 * 讓 PC / Comma 裝置可以直接透過 UDP Port 5566 驗證 JSON 解析與獨立高品質圖像分片同步。
 */
class HudSimulator {

    private var step: Int = 0

    // 模擬輪播的轉彎場景（模擬導航王實際可能出現的路名與轉彎圖示字串）
    private val scenarios = listOf(
        Triple("turn_right", "加昌路", "楠梓新路"),
        Triple("turn_left", "高楠公路", "加昌路"),
        Triple("keep_right_ramp", "國道1號 南下匝道", "興楠路"),
        Triple("go_straight", "國道1號", "國道1號")
    )

    /**
     * 產生下一幀 (10Hz / 每 100ms) 的模擬 HudSnapshot 與高品質路口圖
     */
    fun nextSnapshot(includeImage: Boolean): HudSnapshot {
        step += 1
        val sec = step / 10
        val scenarioIdx = (step / 200) % scenarios.size
        val (turnIcon, nextRoad, currentRoad) = scenarios[scenarioIdx]

        // 10Hz 平滑遞減：路口距離從 400m 每 100ms 遞減 2m (20 m/s)，20 秒切換下一個路口
        val distToTurn = (400 - ((step % 200) * 2)).coerceAtLeast(0)
        val remainDist = (5400 - (step * 2)).coerceAtLeast(100)
        val remainTime = (remainDist / 15).coerceAtLeast(10)
        val speed = 55 + ((sec * 3) % 22)
        val speedLimit = if (scenarioIdx == 3) 100 else 70
        // 模擬平滑變化的車頭方位角 (0~359 度)
        val headingDeg = (step * 2) % 360

        // 每 10 秒輪流模擬固定測速、區間測速、科技執法三種情境，方便 Receiver / PC 端一次驗完所有欄位
        val cameraCycle = (step / 100) % 3
        val fixedCamType = if (cameraCycle == 0) 1 else -999
        val fixedCamDist = if (cameraCycle == 0) (350 - ((step % 100) * 3)).coerceAtLeast(10) else 0
        val fixedCamLimit = if (cameraCycle == 0) 60 else 0
        val fixedCamAlert = if (cameraCycle == 0) 1 else 0

        val sectionCam = if (cameraCycle == 1) {
            val avgSpd = 66 + (sec % 7)
            HudSectionCameraInfo(
                startX = 0,
                startY = 0,
                endX = 0,
                endY = 0,
                type = 1,
                limit = 70,
                remainDistanceToStart = 0.0,
                remainDistanceToEnd = (1200 - (step % 100) * 10).coerceAtLeast(10).toDouble(),
                sectionDistance = 2000.0,
                enteringTime = 0.0,
                minTravelTime = 102,
                legalTravelTime = 102,
                travelTime = 45 + (sec % 10),
                averageSpeed = avgSpd,
                advisorySpeed = 68,
                isTunnelMode = false,
                isSpeeding = avgSpd > 70
            )
        } else {
            null
        }

        val aiCam = if (cameraCycle == 2) {
            HudAiCameraInfo(
                remainDist = (280 - (step % 100) * 2).coerceAtLeast(10).toDouble(),
                endX = 0.0,
                endY = 0.0,
                type = 2,
                cameraTypeBits = 0b0000_0101L
            )
        } else {
            null
        }

        val bitmap = if (includeImage) {
            renderHighQualityJunctionBitmap(
                seq = step,
                turnIcon = turnIcon,
                distMeters = distToTurn,
                nextRoad = nextRoad,
                speed = speed,
                speedLimit = speedLimit
            )
        } else {
            null
        }

        return HudSnapshot(
            timestampMs = System.currentTimeMillis(),
            source = "simulator",
            isEngineReady = true,
            isGpsActive = true,
            isNavigating = true,
            currentSpeed = speed,
            roadSpeedLimit = speedLimit,
            headingDeg = headingDeg,
            currentRoadName = currentRoad,
            cityName = "高雄市 楠梓區",
            routeData = HudRouteData(
                nearCrossDist = distToTurn,
                turnResName = turnIcon,
                nextRoadName = nextRoad
            ),
            remainDist = remainDist,
            remainTime = remainTime,
            etaTime = 1245,
            entryRemainDist = if (scenarioIdx == 2) distToTurn else 0,
            fixedCameraType = fixedCamType,
            fixedCameraDist = fixedCamDist,
            fixedCameraSpeedLimit = fixedCamLimit,
            fixedCameraAlert = fixedCamAlert,
            sectionCameraInfo = sectionCam,
            aiCameraInfo = aiCam,
            junctionMode = 6,
            displayMode = 2,
            junctionBitmap = bitmap
        )
    }

    /**
     * 繪製 640x360 高解析度模擬擬真路口圖，並在畫面中印上同步序號 (SEQ)
     * 方便在 PC 端肉眼驗證 JSON 與圖像是否嚴格同幀同步。
     */
    private fun renderHighQualityJunctionBitmap(
        seq: Int,
        turnIcon: String,
        distMeters: Int,
        nextRoad: String,
        speed: Int,
        speedLimit: Int
    ): Bitmap {
        val width = 640
        val height = 360
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)

        // 夜間高速公路深藍漸層感背景
        canvas.drawColor(Color.parseColor("#0D1B2A"))

        val paint = Paint(Paint.ANTI_ALIAS_FLAG)

        // 繪製透視路面
        paint.color = Color.parseColor("#2B3440")
        val roadPath = Path().apply {
            moveTo(220f, 120f)
            lineTo(420f, 120f)
            lineTo(610f, 360f)
            lineTo(30f, 360f)
            close()
        }
        canvas.drawPath(roadPath, paint)

        // 繪製車道標線
        paint.color = Color.parseColor("#E0E6ED")
        paint.strokeWidth = 6f
        paint.style = Paint.Style.STROKE
        canvas.drawLine(320f, 130f, 320f, 355f, paint)
        canvas.drawLine(250f, 130f, 150f, 355f, paint)
        canvas.drawLine(390f, 130f, 490f, 355f, paint)

        // 繪製高亮度導引箭頭
        paint.style = Paint.Style.FILL
        paint.color = Color.parseColor("#00E676")
        val arrowPath = Path()
        when (turnIcon) {
            "turn_right", "keep_right_ramp" -> {
                arrowPath.moveTo(350f, 320f)
                arrowPath.lineTo(350f, 210f)
                arrowPath.lineTo(430f, 210f)
                arrowPath.lineTo(430f, 180f)
                arrowPath.lineTo(500f, 230f)
                arrowPath.lineTo(430f, 280f)
                arrowPath.lineTo(430f, 250f)
                arrowPath.lineTo(385f, 250f)
                arrowPath.lineTo(385f, 320f)
                arrowPath.close()
            }
            "turn_left" -> {
                arrowPath.moveTo(290f, 320f)
                arrowPath.lineTo(290f, 210f)
                arrowPath.lineTo(210f, 210f)
                arrowPath.lineTo(210f, 180f)
                arrowPath.lineTo(140f, 230f)
                arrowPath.lineTo(210f, 280f)
                arrowPath.lineTo(210f, 250f)
                arrowPath.lineTo(255f, 250f)
                arrowPath.lineTo(255f, 320f)
                arrowPath.close()
            }
            else -> {
                arrowPath.moveTo(300f, 320f)
                arrowPath.lineTo(300f, 200f)
                arrowPath.lineTo(265f, 200f)
                arrowPath.lineTo(320f, 135f)
                arrowPath.lineTo(375f, 200f)
                arrowPath.lineTo(340f, 200f)
                arrowPath.lineTo(340f, 320f)
                arrowPath.close()
            }
        }
        canvas.drawPath(arrowPath, paint)

        // 頂部國道綠色路牌框
        paint.color = Color.parseColor("#00796B")
        canvas.drawRoundRect(RectF(24f, 16f, 616f, 102f), 14f, 14f, paint)
        paint.style = Paint.Style.STROKE
        paint.color = Color.WHITE
        paint.strokeWidth = 3f
        canvas.drawRoundRect(RectF(24f, 16f, 616f, 102f), 14f, 14f, paint)

        // 路牌文字
        paint.style = Paint.Style.FILL
        paint.color = Color.WHITE
        paint.textSize = 32f
        canvas.drawText("$nextRoad  (${distMeters}m)", 44f, 58f, paint)

        paint.color = Color.parseColor("#B2DFDB")
        paint.textSize = 22f
        canvas.drawText("ICON: $turnIcon | SPD: $speed / LIM: $speedLimit", 44f, 90f, paint)

        // 右下角同步序號浮水印（供 PC 端核對與 JSON 的 seq 一致）
        paint.color = Color.parseColor("#FFD54F")
        paint.textSize = 24f
        canvas.drawText("SIM SEQ #$seq", 435f, 340f, paint)

        return bmp
    }
}
