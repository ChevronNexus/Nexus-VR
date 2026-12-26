#!/usr/bin/env python3
"""
NexusVR Protocol v1 Host Verification Harness (Phase 1 / Milestone 3 Testing)
Validates Android NexusConnectionEngine over USB Tethering or 5 GHz Wi-Fi LAN:
  - UDP :50499 Discovery Responder
  - TCP :50500 Control Handshake (HELLO_CLIENT -> HELLO_ACK) & Heartbeat Ping/Pong
  - UDP :50501 64-byte Little-Endian Tracking Telemetry Receiver
"""

import json
import socket
import struct
import threading
import time

MAGIC_STR = b"NVR1"
MAGIC_LE = 0x3152564E
DISCOVERY_PORT = 50499
CONTROL_PORT = 50500
TRACKING_PORT = 50501
TRACKING_FMT = "<IBBHqffffffffffIhh"  # 64 bytes exact match to PROTOCOL_SPEC.md

HOST_NAME = socket.gethostname() or "NexusTestHost"
stop_event = threading.Event()


def recv_exact(conn: socket.socket, n: int) -> bytes:
    buf = bytearray()
    while len(buf) < n:
        chunk = conn.recv(n - len(buf))
        if not chunk:
            raise EOFError("Connection closed")
        buf.extend(chunk)
    return bytes(buf)


def write_control_frame(conn: socket.socket, payload: dict) -> None:
    body = json.dumps(payload).encode("utf-8")
    header = struct.pack("<II", MAGIC_LE, len(body))
    conn.sendall(header + body)


def read_control_frame(conn: socket.socket) -> dict:
    magic, length = struct.unpack("<II", recv_exact(conn, 8))
    if magic != MAGIC_LE:
        raise ValueError(f"Bad magic: {hex(magic)}")
    body = recv_exact(conn, length)
    return json.loads(body.decode("utf-8"))


def discovery_worker() -> None:
    sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    sock.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
    sock.bind(("0.0.0.0", DISCOVERY_PORT))
    sock.settimeout(0.5)
    print(f"[Discovery] Listening on UDP :{DISCOVERY_PORT}")
    while not stop_event.is_set():
        try:
            data, addr = sock.recvfrom(2048)
        except socket.timeout:
            continue
        if not data.startswith(MAGIC_STR):
            continue
        try:
            msg = json.loads(data[4:].decode("utf-8"))
        except Exception:
            continue
        if msg.get("type") == "DISCOVER_HOST":
            print(f"[Discovery] Beacon from {addr[0]} ({msg.get('deviceName')})")
            reply = MAGIC_STR + json.dumps({
                "type": "HOST_ANNOUNCE",
                "protocolVersion": 1,
                "hostName": HOST_NAME,
                "controlPort": CONTROL_PORT,
                "trackingPort": TRACKING_PORT,
                "videoPort": 50502,
                "steamVrReady": False,
            }).encode("utf-8")
            sock.sendto(reply, addr)
    sock.close()


def tracking_worker() -> None:
    sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    sock.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
    sock.bind(("0.0.0.0", TRACKING_PORT))
    sock.settimeout(0.5)
    print(f"[Tracking] Listening on UDP :{TRACKING_PORT} (struct={struct.calcsize(TRACKING_FMT)}B)")
    pkt_count = 0
    window_start = time.monotonic()
    last_print = window_start

    while not stop_event.is_set():
        try:
            data, addr = sock.recvfrom(512)
        except socket.timeout:
            continue
        if len(data) != 64:
            continue
        fields = struct.unpack(TRACKING_FMT, data)
        magic = fields[0]
        if magic != MAGIC_LE:
            continue
        pkt_count += 1
        now = time.monotonic()
        if now - last_print >= 1.0:
            hz = pkt_count / max(now - window_start, 1e-3)
            qx, qy, qz, qw = fields[5], fields[6], fields[7], fields[8]
            btn_mask = fields[15]
            print(
                f"[Tracking] {hz:.1f} Hz from {addr[0]} | "
                f"quat=({qx:.3f},{qy:.3f},{qz:.3f},{qw:.3f}) | btn=0x{btn_mask:X}"
            )
            pkt_count = 0
            window_start = now
            last_print = now
    sock.close()


def handle_client(conn: socket.socket, addr) -> None:
    print(f"[Control] Client connected from {addr[0]}:{addr[1]}")
    try:
        hello = read_control_frame(conn)
        print(f"[Control] HELLO_CLIENT: {json.dumps(hello)}")
        write_control_frame(conn, {
            "type": "HELLO_ACK",
            "accepted": True,
            "hostName": HOST_NAME,
            "steamVrReady": False,
            "assignedTrackingPort": TRACKING_PORT,
            "assignedVideoPort": 50502,
            "message": "Connected to NexusVR Test Host",
        })
        while not stop_event.is_set():
            msg = read_control_frame(conn)
            mtype = msg.get("type")
            if mtype == "HEARTBEAT_PING":
                write_control_frame(conn, {
                    "type": "HEARTBEAT_PONG",
                    "clientTimeNs": msg.get("clientTimeNs", 0),
                    "serverTimeNs": time.monotonic_ns(),
                })
            elif mtype in ("START_VR_STREAM", "RECENTER_REQUEST"):
                print(f"[Control] {mtype}: {msg}")
    except Exception as exc:
        print(f"[Control] Client {addr[0]} disconnected: {exc}")
    finally:
        conn.close()


def control_worker() -> None:
    srv = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
    srv.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
    srv.bind(("0.0.0.0", CONTROL_PORT))
    srv.listen(4)
    srv.settimeout(0.5)
    print(f"[Control] Listening on TCP :{CONTROL_PORT}")
    while not stop_event.is_set():
        try:
            conn, addr = srv.accept()
        except socket.timeout:
            continue
        threading.Thread(target=handle_client, args=(conn, addr), daemon=True).start()
    srv.close()


if __name__ == "__main__":
    assert struct.calcsize(TRACKING_FMT) == 64
    threads = [
        threading.Thread(target=discovery_worker, daemon=True),
        threading.Thread(target=tracking_worker, daemon=True),
        threading.Thread(target=control_worker, daemon=True),
    ]
    for t in threads:
        t.start()
    print(f"NexusVR Protocol v1 Test Host running ({HOST_NAME}). Press Ctrl+C to stop.")
    try:
        while True:
            time.sleep(1.0)
    except KeyboardInterrupt:
        stop_event.set()
