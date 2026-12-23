package com.candypilot.navikinghudverifier

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * 自動啟動接收器：
 * 1. 車機開機完成 (BOOT_COMPLETED) 時自動拉起 HudBridgeService 常駐待命。
 * 2. 收到導航王 HUD 啟動廣播或 App 更新後，確保背景橋接服務即時恢復運作。
 */
class AutoStartReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        HudBridgeService.startService(context.applicationContext, reason = "receiver:$action")
    }
}
