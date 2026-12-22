package com.candypilot.navikinghudreceiver

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Android 端 UDP HUD 接收與同幀同步重組引擎
 *
 * 監聽 UDP Port 5566：
 * - 解析開頭為 '{' 的 UTF-8 JSON 封包
 * - 解析 Magic="NKIM" (20-byte Big-Endian Header) 的獨立高品質 JPEG 分片封包
 * - 依據 seq 嚴格對齊 JSON 與完整 JPEG 圖像後再回呼給 GUI 渲染
 */
class UdpHudReceiverEngine(
    // 使用 listenPort 命名，避免在 DatagramSocket.apply {} 內被 DatagramSocket.getPort() (-1) 遮蔽
    private val listenPort: Int = 5566,
    private val listener: Listener
) {
    interface Listener {
        fun onFrameSynced(frame: SyncedHudFrame)
        fun onLog(message: String)
    }

    data class SyncedHudFrame(
        val seq: Int,
        val senderIp: String,
        val json: JSONObject,
        val bitmap: Bitmap?,
        val imageBytes: Int,
        val chunkCount: Int
    )

    private class ImageAssembly(
        val seq: Int,
        val chunkTotal: Int,
        val totalBytes: Int,
        val createdAtMs: Long = System.currentTimeMillis()
    ) {
        val chunks = HashMap<Int, ByteArray>()

        fun addChunk(idx: Int, data: ByteArray): ByteArray? {
            chunks[idx] = data
            if (chunks.size == chunkTotal) {
                val out = ByteArrayOutputStream(totalBytes)
                for (i in 0 until chunkTotal) {
                    val part = chunks[i] ?: return null
                    out.write(part)
                }
                val merged = out.toByteArray()
                if (merged.size == totalBytes) {
                    return merged
                }
            }
            return null
        }
    }

    companion object {
        private const val HEADER_SIZE = 20
        private val IMAGE_MAGIC = byteArrayOf('N'.code.toByte(), 'K'.code.toByte(), 'I'.code.toByte(), 'M'.code.toByte())
    }

    private val running = AtomicBoolean(false)
    private var workerThread: Thread? = null
    private var socket: DatagramSocket? = null

    private val pendingJson = ConcurrentHashMap<Int, Pair<JSONObject, String>>()
    private val assemblies = ConcurrentHashMap<Int, ImageAssembly>()

    fun start() {
        if (!running.compareAndSet(false, true)) return
        workerThread = Thread({ runLoop() }, "UdpHudReceiverThread").apply { start() }
    }

    fun stop() {
        running.set(false)
        try {
            socket?.close()
        } catch (_: Exception) {
        }
        socket = null
        workerThread = null
        pendingJson.clear()
        assemblies.clear()
        listener.onLog("UDP 接收引擎已停止")
    }

    private fun runLoop() {
        try {
            val sock = DatagramSocket(null).apply {
                reuseAddress = true
                broadcast = true
                receiveBufferSize = 512 * 1024
                soTimeout = 300
                // 明確綁定外部傳入的 listenPort (預設 5566)，避免誤取 DatagramSocket.getPort() 回傳 -1
                bind(InetSocketAddress(listenPort))
            }
            socket = sock
            listener.onLog("開始監聽 UDP Broadcast 0.0.0.0:$listenPort ...")

            val buf = ByteArray(65535)
            val packet = DatagramPacket(buf, buf.size)
            var lastCleanupMs = System.currentTimeMillis()

            while (running.get()) {
                val now = System.currentTimeMillis()
                if (now - lastCleanupMs > 1000L) {
                    lastCleanupMs = now
                    cleanupStale(now)
                }

                try {
                    sock.receive(packet)
                } catch (_: SocketTimeoutException) {
                    continue
                }

                val len = packet.length
                val senderIp = packet.address?.hostAddress ?: "unknown"
                if (len <= 0) continue

                if (len >= HEADER_SIZE && isImageMagic(buf)) {
                    handleImageChunk(buf, len)
                } else if (buf[0] == '{'.code.toByte()) {
                    val text = String(buf, 0, len, Charsets.UTF_8)
                    handleJsonPacket(text, senderIp)
                }
            }
        } catch (e: Exception) {
            if (running.get()) {
                listener.onLog("UDP 接收例外: ${e.javaClass.simpleName}: ${e.message}")
            }
        } finally {
            try {
                socket?.close()
            } catch (_: Exception) {
            }
            socket = null
        }
    }

    private fun isImageMagic(buf: ByteArray): Boolean {
        return buf[0] == IMAGE_MAGIC[0] &&
            buf[1] == IMAGE_MAGIC[1] &&
            buf[2] == IMAGE_MAGIC[2] &&
            buf[3] == IMAGE_MAGIC[3]
    }

    private fun handleJsonPacket(text: String, senderIp: String) {
        try {
            val obj = JSONObject(text)
            val seq = obj.optInt("seq", -1)
            val imgMeta = obj.optJSONObject("image")

            if (imgMeta == null) {
                listener.onFrameSynced(
                    SyncedHudFrame(
                        seq = seq,
                        senderIp = senderIp,
                        json = obj,
                        bitmap = null,
                        imageBytes = 0,
                        chunkCount = 0
                    )
                )
            } else {
                pendingJson[seq] = Pair(obj, senderIp)
            }
        } catch (e: Exception) {
            listener.onLog("JSON 解析失敗 ($senderIp): ${e.message}")
        }
    }

    private fun handleImageChunk(buf: ByteArray, len: Int) {
        val bb = ByteBuffer.wrap(buf, 0, HEADER_SIZE).order(ByteOrder.BIG_ENDIAN)
        bb.position(4) // 略過 Magic
        val seq = bb.int
        bb.int // imageSeq
        val chunkIdx = bb.short.toInt() and 0xFFFF
        val chunkTotal = bb.short.toInt() and 0xFFFF
        val totalBytes = bb.int

        val payloadLen = len - HEADER_SIZE
        val payload = ByteArray(payloadLen)
        System.arraycopy(buf, HEADER_SIZE, payload, 0, payloadLen)

        val asm = assemblies.getOrPut(seq) {
            ImageAssembly(seq = seq, chunkTotal = chunkTotal, totalBytes = totalBytes)
        }
        val mergedJpeg = asm.addChunk(chunkIdx, payload)
        if (mergedJpeg != null) {
            assemblies.remove(seq)
            val matched = pendingJson.remove(seq)
            if (matched != null) {
                val (jsonObj, senderIp) = matched
                val bmp = BitmapFactory.decodeByteArray(mergedJpeg, 0, mergedJpeg.size)
                listener.onFrameSynced(
                    SyncedHudFrame(
                        seq = seq,
                        senderIp = senderIp,
                        json = jsonObj,
                        bitmap = bmp,
                        imageBytes = mergedJpeg.size,
                        chunkCount = chunkTotal
                    )
                )
            }
        }
    }

    private fun cleanupStale(nowMs: Long) {
        val staleKeys = assemblies.entries
            .filter { nowMs - it.value.createdAtMs > 2500L }
            .map { it.key }
        for (k in staleKeys) {
            assemblies.remove(k)
            pendingJson.remove(k)
        }
    }
}
