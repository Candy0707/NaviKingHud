package com.candypilot.navikinghudverifier

import android.graphics.Bitmap
import java.io.ByteArrayOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * UDP HUD 廣播發送器（支援 JSON + 獨立高品質圖像分片同步傳輸）
 *
 * 封包協議（共用同一 UDP Port，預設 5566）：
 * 1. JSON 數據封包：
 *    - UTF-8 純文字，開頭位元組為 '{' (0x7B)。
 *    - 內含 `seq` 與 `image` 中繼資料（format/width/height/bytes/chunks/image_seq），不含 Base64。
 * 2. 圖像二進位分片封包（防 UDP 爆包與 IP 層碎片掉包）：
 *    - 固定 20-byte Big-Endian Header + Payload（每片上限 1200 bytes，確保整包遠小於 1500 MTU）：
 *      [0..3]   Magic = "NKIM" (4 bytes)
 *      [4..7]   seq (int32, 與 JSON 的 seq 完全同步)
 *      [8..11]  imageSeq (int32, 圖像序號)
 *      [12..13] chunkIndex (uint16, 0-based)
 *      [14..15] chunkTotal (uint16, 總分片數)
 *      [16..19] totalBytes (int32, 圖像 JPEG 總位元組數)
 *      [20..]   JPEG 分片資料
 */
class UdpHudBroadcaster(
    private val port: Int = DEFAULT_PORT
) {
    companion object {
        const val DEFAULT_PORT = 5566
        private val IMAGE_MAGIC = byteArrayOf('N'.code.toByte(), 'K'.code.toByte(), 'I'.code.toByte(), 'M'.code.toByte())
        private const val HEADER_SIZE = 20
        // 單片 payload 維持 1200 bytes，含 IP(20)+UDP(8)+Header(20) = 1248 bytes，安全低於標準 1500 MTU
        private const val CHUNK_PAYLOAD_SIZE = 1200
        // 高品質 JPEG 壓縮品質 (92% 兼顧銳利畫質與區域網傳輸速度)
        private const val JPEG_QUALITY = 92
    }

    data class SendResult(
        val targetAddresses: List<String>,
        val jsonBytes: Int,
        val imageBytes: Int,
        val imageChunks: Int,
        val error: String? = null
    )

    private var socket: DatagramSocket? = null

    @Synchronized
    private fun ensureSocket(): DatagramSocket {
        val current = socket
        if (current != null && !current.isClosed) {
            return current
        }
        return DatagramSocket().apply {
            broadcast = true
            // 放大發送緩衝區，避免連續送出高畫質圖片分片時造成核心緩衝溢位
            sendBufferSize = 256 * 1024
        }.also { socket = it }
    }

    /**
     * 同步廣播一幀 HUD 數據（JSON + 可選的獨立高品質 JPEG 分片）
     */
    fun broadcastFrame(
        snapshot: HudSnapshot,
        seq: Int,
        sendImage: Boolean
    ): SendResult {
        val targets = resolveBroadcastAddresses()
        val targetStrings = targets.map { it.hostAddress ?: "255.255.255.255" }

        return try {
            val sock = ensureSocket()

            // 1. 若有圖像且開啟傳圖，先以高品質 JPEG 編碼並計算分片數
            var jpegBytes: ByteArray? = null
            var imageMeta: HudImageMeta? = null

            val bmp = snapshot.junctionBitmap
            if (sendImage && bmp != null && !bmp.isRecycled) {
                val baos = ByteArrayOutputStream()
                bmp.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, baos)
                val encoded = baos.toByteArray()
                if (encoded.isNotEmpty()) {
                    val chunks = (encoded.size + CHUNK_PAYLOAD_SIZE - 1) / CHUNK_PAYLOAD_SIZE
                    if (chunks <= 65535) {
                        jpegBytes = encoded
                        imageMeta = HudImageMeta(
                            format = "jpeg",
                            width = bmp.width,
                            height = bmp.height,
                            totalBytes = encoded.size,
                            chunkCount = chunks,
                            imageSeq = seq
                        )
                    }
                }
            }

            // 2. 序列化並廣播 JSON 數據封包
            val jsonStr = HudJsonSerializer.toJsonString(snapshot, seq, imageMeta)
            val jsonData = jsonStr.toByteArray(Charsets.UTF_8)
            for (addr in targets) {
                sock.send(DatagramPacket(jsonData, jsonData.size, addr, port))
            }

            // 3. 緊接著廣播對應 seq 的獨立二進位圖像分片
            var sentChunks = 0
            if (jpegBytes != null && imageMeta != null) {
                val totalBytes = jpegBytes.size
                val chunkTotal = imageMeta.chunkCount
                val headerBuf = ByteBuffer.allocate(HEADER_SIZE).order(ByteOrder.BIG_ENDIAN)

                for (chunkIdx in 0 until chunkTotal) {
                    val offset = chunkIdx * CHUNK_PAYLOAD_SIZE
                    val len = minOf(CHUNK_PAYLOAD_SIZE, totalBytes - offset)
                    val packetBuf = ByteArray(HEADER_SIZE + len)

                    headerBuf.clear()
                    headerBuf.put(IMAGE_MAGIC)
                    headerBuf.putInt(seq)
                    headerBuf.putInt(imageMeta.imageSeq)
                    headerBuf.putShort(chunkIdx.toShort())
                    headerBuf.putShort(chunkTotal.toShort())
                    headerBuf.putInt(totalBytes)

                    System.arraycopy(headerBuf.array(), 0, packetBuf, 0, HEADER_SIZE)
                    System.arraycopy(jpegBytes, offset, packetBuf, HEADER_SIZE, len)

                    for (addr in targets) {
                        sock.send(DatagramPacket(packetBuf, packetBuf.size, addr, port))
                    }
                    sentChunks += 1
                }
            }

            SendResult(
                targetAddresses = targetStrings,
                jsonBytes = jsonData.size,
                imageBytes = jpegBytes?.size ?: 0,
                imageChunks = sentChunks
            )
        } catch (e: Exception) {
            SendResult(
                targetAddresses = targetStrings,
                jsonBytes = 0,
                imageBytes = 0,
                imageChunks = 0,
                error = "${e.javaClass.simpleName}: ${e.message}"
            )
        }
    }

    /**
     * 自動偵測本機所有啟用中的 IPv4 網卡子網廣播位址（如 192.168.x.255）；
     * 若偵測不到則自動退回 255.255.255.255，不需要手動設定單播 IP。
     */
    private fun resolveBroadcastAddresses(): List<InetAddress> {
        val result = LinkedHashSet<InetAddress>()
        try {
            val interfaces = NetworkInterface.getNetworkInterfaces()
            while (interfaces != null && interfaces.hasMoreElements()) {
                val nif = interfaces.nextElement()
                if (!nif.isUp || nif.isLoopback) continue
                for (ifAddr in nif.interfaceAddresses) {
                    val addr = ifAddr.address
                    val bcast = ifAddr.broadcast
                    if (addr is Inet4Address && bcast != null && !bcast.isLoopbackAddress) {
                        result.add(bcast)
                    }
                }
            }
        } catch (_: Exception) {
            // 略過介面列舉例外，交由下方預設廣播位址接手
        }
        if (result.isEmpty()) {
            try {
                result.add(InetAddress.getByName("255.255.255.255"))
            } catch (_: Exception) {
            }
        }
        return result.toList()
    }

    @Synchronized
    fun close() {
        try {
            socket?.close()
        } catch (_: Exception) {
        }
        socket = null
    }
}
