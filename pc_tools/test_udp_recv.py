#!/usr/bin/env python3
"""
NaviKing HUD UDP Broadcast PC 端接收驗證腳本 (test_udp_recv.py)

功能：
1. 監聽 UDP Port 5566，同時接收：
   - UTF-8 JSON 導航資料封包（以 '{' 開頭）
   - 獨立高品質 JPEG 二進位分片封包（Magic = b"NKIM"，固定 20-byte Big-Endian Header）
2. 透過 `seq` 將 JSON 與重組後的高品質 JPEG 圖像進行嚴格同幀同步。
3. 零強制第三方套件依賴：純 Python 標準庫即可在終端機印出即時數據並自動更新 `latest_junction.jpg`。
   若系統已安裝 Pillow (PIL) 與 tkinter，加上 `--gui` 可開啟即時預覽視窗。

使用方式：
  python test_udp_recv.py
  python test_udp_recv.py --port 5566 --save latest_junction.jpg
  python test_udp_recv.py --gui
"""

import argparse
import json
import socket
import struct
import sys
import time
from dataclasses import dataclass, field
from typing import Dict, Optional, Tuple

IMAGE_MAGIC = b"NKIM"
HEADER_FMT = "!4sIIHHI"  # magic(4), seq(4), image_seq(4), chunk_idx(2), chunk_total(2), total_bytes(4)
HEADER_SIZE = struct.calcsize(HEADER_FMT)  # 20 bytes


@dataclass
class ImageAssembly:
    seq: int
    image_seq: int
    chunk_total: int
    total_bytes: int
    created_at: float = field(default_factory=time.monotonic)
    chunks: Dict[int, bytes] = field(default_factory=dict)

    def add_chunk(self, idx: int, payload: bytes) -> Optional[bytes]:
        self.chunks[idx] = payload
        if len(self.chunks) == self.chunk_total:
            data = b"".join(self.chunks[i] for i in range(self.chunk_total))
            if len(data) == self.total_bytes:
                return data
        return None


class HudUdpReceiver:
    def __init__(self, port: int, save_path: str):
        self.port = port
        self.save_path = save_path
        self.sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        self.sock.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        # 放大接收緩衝區避免高畫質圖片分片連續湧入時掉包
        try:
            self.sock.setsockopt(socket.SOL_SOCKET, socket.SO_RCVBUF, 512 * 1024)
        except OSError:
            pass
        self.sock.bind(("0.0.0.0", port))
        self.sock.settimeout(0.2)

        # 以 seq 為鍵值存放 JSON 與未完成圖像分片，確保嚴格同步
        self.pending_json: Dict[int, Tuple[dict, str]] = {}
        self.assemblies: Dict[int, ImageAssembly] = {}
        self.last_cleanup = time.monotonic()

    def poll_once(self) -> Optional[Tuple[int, dict, Optional[bytes], str]]:
        """
        讀取一筆 UDP 封包；若某個 seq 已滿足同步條件（無圖 JSON 或 JSON + 完整圖像），回傳完整幀。
        """
        self._cleanup_stale()
        try:
            raw, addr = self.sock.recvfrom(65535)
        except socket.timeout:
            return None

        sender_ip = addr[0]

        # 判斷是否為獨立圖像分片封包 (NKIM)
        if len(raw) >= HEADER_SIZE and raw[:4] == IMAGE_MAGIC:
            magic, seq, image_seq, chunk_idx, chunk_total, total_bytes = struct.unpack(
                HEADER_FMT, raw[:HEADER_SIZE]
            )
            payload = raw[HEADER_SIZE:]
            asm = self.assemblies.get(seq)
            if asm is None:
                asm = ImageAssembly(
                    seq=seq,
                    image_seq=image_seq,
                    chunk_total=chunk_total,
                    total_bytes=total_bytes,
                )
                self.assemblies[seq] = asm

            jpeg_bytes = asm.add_chunk(chunk_idx, payload)
            if jpeg_bytes is not None:
                self.assemblies.pop(seq, None)
                matched = self.pending_json.pop(seq, None)
                if matched is not None:
                    json_obj, ip = matched
                    self._save_image(jpeg_bytes)
                    return seq, json_obj, jpeg_bytes, ip
                else:
                    # 圖像比 JSON 先完整到達時，直接存檔並印出提示
                    self._save_image(jpeg_bytes)
            return None

        # 否則視為 UTF-8 JSON 封包
        if raw.startswith(b"{"):
            try:
                obj = json.loads(raw.decode("utf-8"))
            except Exception as e:
                print(f"[WARN] JSON 解析失敗 ({sender_ip}): {e}")
                return None

            seq = int(obj.get("seq", -1))
            img_meta = obj.get("image")

            # 若該幀無附圖，立即回傳 JSON 幀
            if img_meta is None:
                return seq, obj, None, sender_ip

            # 若該幀有附圖，先暫存等待對應 seq 的所有 NKIM 分片收齊
            self.pending_json[seq] = (obj, sender_ip)
            return None

        return None

    def _save_image(self, jpeg_bytes: bytes) -> None:
        if not self.save_path:
            return
        try:
            with open(self.save_path, "wb") as f:
                f.write(jpeg_bytes)
        except OSError as e:
            print(f"[WARN] 無法寫入圖片 {self.save_path}: {e}")

    def _cleanup_stale(self) -> None:
        now = time.monotonic()
        if now - self.last_cleanup < 1.0:
            return
        self.last_cleanup = now
        # 超過 2.5 秒仍未收齊的分片自動清除，避免記憶體累積
        stale_seqs = [k for k, v in self.assemblies.items() if now - v.created_at > 2.5]
        for k in stale_seqs:
            self.assemblies.pop(k, None)
            self.pending_json.pop(k, None)

    def close(self) -> None:
        self.sock.close()


def format_frame_summary(seq: int, obj: dict, jpeg_bytes: Optional[bytes], sender_ip: str) -> str:
    state = obj.get("state") or {}
    motion = obj.get("motion") or {}
    route = obj.get("route") or {}
    fixed_cam = obj.get("fixed_camera")
    sec_cam = obj.get("section_camera")
    ai_cam = obj.get("ai_camera")
    img_meta = obj.get("image")

    lines = [
        f"============================================================",
        f"[SEQ #{seq}] 來源={sender_ip} | source={obj.get('source')} | "
        f"ready={state.get('engine_ready')} nav={state.get('navigating')} "
        f"view={state.get('junction_view')} theme={state.get('theme')}",
        f"車速={motion.get('speed_kph')} km/h (速限 {motion.get('speed_limit_kph')}) | "
        f"方位={motion.get('heading_deg')}° ({motion.get('heading_dir')}) | "
        f"道路={motion.get('city_name')} {motion.get('road_name')}",
    ]

    if route:
        lines.append(
            f"轉向={route.get('turn_icon')} | 距路口={route.get('near_cross_dist_m')}m -> "
            f"{route.get('next_road_name')} | 總剩餘={route.get('remain_dist_m')}m / {route.get('remain_time_s')}s"
        )
    if fixed_cam:
        cam_limit = fixed_cam.get('limit_kph', 0)
        limit_str = f"限速={cam_limit} km/h | " if cam_limit else ""
        lines.append(f"固定測速: {fixed_cam.get('camera')} | {limit_str}距離={fixed_cam.get('dist_m')}m")
    if sec_cam:
        lines.append(
            f"區間測速: {sec_cam.get('camera')} | 速限={sec_cam.get('limit_kph')} "
            f"均速={sec_cam.get('average_speed_kph')} 建議={sec_cam.get('advisory_speed_kph')} "
            f"距終點={sec_cam.get('remain_to_end_m')}m 超速={sec_cam.get('is_speeding')}"
        )
    if ai_cam:
        lines.append(
            f"科技執法: {ai_cam.get('camera')} | 距離={ai_cam.get('dist_m')}m | "
            f"項目={ai_cam.get('violations')}"
        )
    if img_meta and jpeg_bytes is not None:
        lines.append(
            f"同步圖像: {img_meta.get('format')} {img_meta.get('width')}x{img_meta.get('height')} | "
            f"{len(jpeg_bytes)} bytes ({img_meta.get('chunks')} 分片重組成功)"
        )
    else:
        lines.append("同步圖像: 無")

    return "\n".join(lines)


def run_cli(receiver: HudUdpReceiver) -> None:
    print(f"[INFO] 正在監聽 UDP Broadcast 0.0.0.0:{receiver.port} ... (按 Ctrl+C 結束)")
    try:
        while True:
            frame = receiver.poll_once()
            if frame is not None:
                seq, obj, jpeg_bytes, ip = frame
                print(format_frame_summary(seq, obj, jpeg_bytes, ip))
    except KeyboardInterrupt:
        print("\n[INFO] 已停止接收")


def run_gui(receiver: HudUdpReceiver) -> None:
    try:
        import io
        import tkinter as tk
        from PIL import Image, ImageTk
    except ImportError as e:
        print(f"[WARN] 無法啟動 GUI 預覽 ({e})，自動切換為終端機模式。若需 GUI 請安裝: pip install pillow")
        run_cli(receiver)
        return

    root = tk.Tk()
    root.title(f"NaviKing HUD UDP Receiver (Port {receiver.port})")
    root.configure(bg="#121212")

    img_label = tk.Label(root, bg="#1A1A1A", text="等待同步高品質路口圖...", fg="#888888")
    img_label.pack(padx=12, pady=12)

    txt = tk.Text(root, width=82, height=16, bg="#1E1E1E", fg="#E0E0E0", font=("Consolas", 11))
    txt.pack(padx=12, pady=(0, 12))

    photo_ref = {"img": None}

    def poll_loop():
        # 每次 UI 週期最多消費 15 個 UDP 封包，保持高流暢度
        for _ in range(15):
            frame = receiver.poll_once()
            if frame is None:
                break
            seq, obj, jpeg_bytes, ip = frame
            summary = format_frame_summary(seq, obj, jpeg_bytes, ip)
            txt.delete("1.0", tk.END)
            txt.insert(tk.END, summary + "\n\n" + json.dumps(obj, ensure_ascii=False, indent=2))
            if jpeg_bytes is not None:
                pil_img = Image.open(io.BytesIO(jpeg_bytes))
                tk_img = ImageTk.PhotoImage(pil_img)
                photo_ref["img"] = tk_img
                img_label.configure(image=tk_img, text="")
        root.after(20, poll_loop)

    root.after(20, poll_loop)
    root.mainloop()


def main() -> None:
    parser = argparse.ArgumentParser(description="NaviKing HUD UDP Broadcast Receiver")
    parser.add_argument("--port", type=int, default=5566, help="監聽的 UDP Port (預設 5566)")
    parser.add_argument("--save", type=str, default="latest_junction.jpg", help="同步圖像自動儲存路徑")
    parser.add_argument("--gui", action="store_true", help="開啟即時預覽視窗 (需安裝 pillow)")
    args = parser.parse_args()

    receiver = HudUdpReceiver(port=args.port, save_path=args.save)
    try:
        if args.gui:
            run_gui(receiver)
        else:
            run_cli(receiver)
    finally:
        receiver.close()


if __name__ == "__main__":
    main()
