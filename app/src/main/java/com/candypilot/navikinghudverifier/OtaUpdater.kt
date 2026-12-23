package com.candypilot.navikinghudverifier

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

/**
 * GitHub Releases OTA 自動更新器 (v6 強化套件一致性防護)
 *
 * 透過 BuildConfig.GITHUB_REPO 查詢 `/releases/latest`，
 * 比對遠端 tag_name 與本機 BuildConfig.VERSION_NAME，
 * 下載對應前綴（BuildConfig.OTA_ASSET_PREFIX）的 APK 後，
 * 安裝前強制使用 PackageManager.getPackageArchiveInfo() 驗證 packageName 一致性與 versionCode，
 * 避免誤裝不同套件名導致變成第二個新 App。
 */
class OtaUpdater(
    private val activity: Activity,
    private val onLog: (String) -> Unit
) {
    private val executor = Executors.newSingleThreadExecutor()

    data class ReleaseInfo(
        val versionName: String,
        val apkName: String,
        val downloadUrl: String,
        val releaseNotes: String
    )

    /**
     * 檢查 GitHub 最新 Release
     * @param silentIfLatest true 表示若已是最新版不跳出 Toast 干擾（適合啟動自動檢查）
     */
    fun checkForUpdates(silentIfLatest: Boolean) {
        val repo = BuildConfig.GITHUB_REPO.trim()
        if (repo.isEmpty()) {
            val msg = "OTA 未設定 GITHUB_REPO（請由 GitHub Actions 打包以自動綁定）"
            onLog(msg)
            if (!silentIfLatest) {
                activity.runOnUiThread {
                    Toast.makeText(activity, msg, Toast.LENGTH_LONG).show()
                }
            }
            return
        }

        onLog(
            "開始檢查 OTA 更新 ($repo, 本機 pkg=${activity.packageName}, " +
                "v${BuildConfig.VERSION_NAME} / code=${BuildConfig.VERSION_CODE})..."
        )
        executor.execute {
            try {
                val info = fetchLatestRelease(repo, BuildConfig.OTA_ASSET_PREFIX)
                if (info == null) {
                    onLog("OTA 檢查完成：未找到前綴 [${BuildConfig.OTA_ASSET_PREFIX}] 的 APK Asset")
                    return@execute
                }

                if (isNewerVersion(info.versionName, BuildConfig.VERSION_NAME)) {
                    onLog("發現新版本：v${info.versionName} (${info.apkName})")
                    activity.runOnUiThread {
                        showUpdateDialog(info)
                    }
                } else {
                    onLog("目前已是最新版本 (v${BuildConfig.VERSION_NAME})")
                    if (!silentIfLatest) {
                        activity.runOnUiThread {
                            Toast.makeText(
                                activity,
                                "目前已是最新版本 (v${BuildConfig.VERSION_NAME})",
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    }
                }
            } catch (e: Exception) {
                val err = "OTA 檢查失敗: ${e.javaClass.simpleName}: ${e.message}"
                onLog(err)
                if (!silentIfLatest) {
                    activity.runOnUiThread {
                        Toast.makeText(activity, err, Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
    }

    private fun fetchLatestRelease(repo: String, assetPrefix: String): ReleaseInfo? {
        val url = URL("https://api.github.com/repos/$repo/releases/latest")
        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 8000
            readTimeout = 8000
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("User-Agent", "NaviKingHudSuite-OTA")
        }
        try {
            if (conn.responseCode != 200) {
                throw IllegalStateException("HTTP ${conn.responseCode}")
            }
            val body = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            val json = JSONObject(body)
            val tagName = json.optString("tag_name", "").removePrefix("v").trim()
            val notes = json.optString("body", "")
            val assets = json.optJSONArray("assets") ?: return null

            for (i in 0 until assets.length()) {
                val asset = assets.getJSONObject(i)
                val name = asset.optString("name", "")
                val dlUrl = asset.optString("browser_download_url", "")
                if (name.startsWith(assetPrefix) && name.endsWith(".apk") && dlUrl.isNotEmpty()) {
                    return ReleaseInfo(
                        versionName = tagName,
                        apkName = name,
                        downloadUrl = dlUrl,
                        releaseNotes = notes
                    )
                }
            }
            return null
        } finally {
            conn.disconnect()
        }
    }

    private fun showUpdateDialog(info: ReleaseInfo) {
        if (activity.isFinishing || activity.isDestroyed) return
        val previewNotes = if (info.releaseNotes.length > 600) {
            info.releaseNotes.take(600) + "\n..."
        } else {
            info.releaseNotes
        }
        AlertDialog.Builder(activity)
            .setTitle("發現新版本 v${info.versionName}")
            .setMessage("目前版本：v${BuildConfig.VERSION_NAME}\n檔案：${info.apkName}\n\n$previewNotes")
            .setPositiveButton("立即下載更新") { _, _ ->
                downloadAndInstall(info)
            }
            .setNegativeButton("稍後", null)
            .show()
    }

    private fun downloadAndInstall(info: ReleaseInfo) {
        // Android 8.0+ 需要使用者允許「安裝未知應用程式」
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !activity.packageManager.canRequestPackageInstalls()) {
            Toast.makeText(activity, "請先允許本 App 安裝更新套件，完成後再點一次更新", Toast.LENGTH_LONG).show()
            val intent = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES).apply {
                data = Uri.parse("package:${activity.packageName}")
            }
            activity.startActivity(intent)
            return
        }

        Toast.makeText(activity, "正在背景下載 ${info.apkName} ...", Toast.LENGTH_SHORT).show()
        onLog("開始下載 OTA APK: ${info.downloadUrl}")

        executor.execute {
            try {
                val baseDir = activity.externalCacheDir ?: activity.cacheDir
                val otaDir = File(baseDir, "ota").apply { mkdirs() }
                val apkFile = File(otaDir, info.apkName)

                val conn = (URL(info.downloadUrl).openConnection() as HttpURLConnection).apply {
                    instanceFollowRedirects = true
                    connectTimeout = 15000
                    readTimeout = 30000
                    setRequestProperty("User-Agent", "NaviKingHudSuite-OTA")
                }
                try {
                    if (conn.responseCode != 200) {
                        throw IllegalStateException("下載失敗 HTTP ${conn.responseCode}")
                    }
                    conn.inputStream.use { input ->
                        FileOutputStream(apkFile).use { output ->
                            input.copyTo(output)
                        }
                    }
                } finally {
                    conn.disconnect()
                }

                // 安裝前強制驗證下載回來的 APK 套件名稱與版本號，防止誤裝成新 App
                val archiveInfo = getPackageArchiveInfoCompat(apkFile.absolutePath)
                if (archiveInfo == null) {
                    val msg = "OTA 驗證失敗：無法解析下載的 APK 檔案 (${apkFile.name})"
                    onLog(msg)
                    activity.runOnUiThread { Toast.makeText(activity, msg, Toast.LENGTH_LONG).show() }
                    return@execute
                }

                val apkPkg = archiveInfo.packageName
                val apkVerName = archiveInfo.versionName ?: "unknown"
                val apkVerCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    archiveInfo.longVersionCode
                } else {
                    @Suppress("DEPRECATION")
                    archiveInfo.versionCode.toLong()
                }

                onLog(
                    "OTA APK 驗證：下載 pkg=$apkPkg (v$apkVerName / code=$apkVerCode) " +
                        "vs 本機 pkg=${activity.packageName} (v${BuildConfig.VERSION_NAME} / code=${BuildConfig.VERSION_CODE})"
                )

                if (apkPkg != activity.packageName) {
                    val mismatch = "OTA 套件名稱不符，已攔截安裝！下載=$apkPkg，本機=${activity.packageName}"
                    onLog(mismatch)
                    activity.runOnUiThread {
                        AlertDialog.Builder(activity)
                            .setTitle("OTA 套件不符")
                            .setMessage(mismatch)
                            .setPositiveButton("確定", null)
                            .show()
                    }
                    return@execute
                }

                if (apkVerCode <= BuildConfig.VERSION_CODE.toLong()) {
                    onLog("警告：下載 APK 的 versionCode ($apkVerCode) 未大於本機 (${BuildConfig.VERSION_CODE})，仍繼續喚起安裝程式")
                }

                onLog("OTA 驗證通過 (${apkFile.length()} bytes)，喚起系統覆蓋安裝...")
                activity.runOnUiThread {
                    installApk(apkFile)
                }
            } catch (e: Exception) {
                val err = "OTA 下載失敗: ${e.message}"
                onLog(err)
                activity.runOnUiThread {
                    Toast.makeText(activity, err, Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun getPackageArchiveInfoCompat(apkPath: String): PackageInfo? {
        val pm = activity.packageManager
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getPackageArchiveInfo(apkPath, PackageManager.PackageInfoFlags.of(0))
        } else {
            pm.getPackageArchiveInfo(apkPath, 0)
        }
    }

    private fun installApk(apkFile: File) {
        val uri = FileProvider.getUriForFile(
            activity,
            "${activity.packageName}.fileprovider",
            apkFile
        )
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        activity.startActivity(intent)
    }

    /**
     * 語意化版本號比對（支援 X.Y.Z 格式）
     */
    private fun isNewerVersion(remote: String, local: String): Boolean {
        val rParts = remote.split(".").map { it.toIntOrNull() ?: 0 }
        val lParts = local.split(".").map { it.toIntOrNull() ?: 0 }
        val maxLen = maxOf(rParts.size, lParts.size)
        for (i in 0 until maxLen) {
            val r = rParts.getOrElse(i) { 0 }
            val l = lParts.getOrElse(i) { 0 }
            if (r > l) return true
            if (r < l) return false
        }
        return false
    }

    fun shutdown() {
        executor.shutdownNow()
    }
}
