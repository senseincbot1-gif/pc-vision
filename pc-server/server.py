"""PC Vision Server - Low-latency screen streamer & remote hand-tracking input server.

Streams the PC screen over WebSocket as binary JPEG frames and receives JSON
pointer/gesture events (move, down, up, click, right_click, scroll, key) from
the PC Vision Android AR/VR app.
"""

from __future__ import annotations

import argparse
import asyncio
import io
import json
import signal
import socket
import time
from typing import Any

try:
    import mss
except ImportError as exc:  # pragma: no cover
    raise SystemExit("Missing dependency 'mss'. Run: pip install -r requirements.txt") from exc

try:
    from PIL import Image
except ImportError as exc:  # pragma: no cover
    raise SystemExit("Missing dependency 'Pillow'. Run: pip install -r requirements.txt") from exc

try:
    import pyautogui
except ImportError as exc:  # pragma: no cover
    raise SystemExit("Missing dependency 'pyautogui'. Run: pip install -r requirements.txt") from exc

try:
    import websockets
except ImportError as exc:  # pragma: no cover
    raise SystemExit("Missing dependency 'websockets'. Run: pip install -r requirements.txt") from exc


pyautogui.PAUSE = 0
pyautogui.FAILSAFE = True


def get_local_ip() -> str:
    """Best-effort lookup of this PC's LAN IPv4 address."""
    sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    try:
        sock.connect(("8.8.8.8", 80))
        return sock.getsockname()[0]
    except OSError:
        return "127.0.0.1"
    finally:
        sock.close()


class StreamState:
    def __init__(self, fps: int, quality: int, max_width: int, monitor_index: int) -> None:
        self.fps = max(5, min(60, fps))
        self.quality = max(20, min(95, quality))
        self.max_width = max(320, min(2560, max_width))
        self.monitor_index = max(1, monitor_index)
        self.mouse_down = False


def resolve_monitor(sct: mss.mss, monitor_index: int) -> dict[str, int]:
    """Return a valid monitor dict (index 1..N; index 0 is all monitors combined)."""
    monitors = sct.monitors
    if monitor_index < len(monitors):
        return monitors[monitor_index]
    return monitors[1] if len(monitors) > 1 else monitors[0]


def capture_jpeg(sct: mss.mss, monitor: dict[str, int], max_width: int, quality: int) -> bytes:
    """Capture monitor and encode to JPEG bytes."""
    shot = sct.grab(monitor)
    img = Image.frombytes("RGB", shot.size, shot.bgra, "raw", "BGRX")
    if img.width > max_width:
        scale = max_width / img.width
        new_size = (max_width, max(1, int(img.height * scale)))
        img = img.resize(new_size, Image.Resampling.BILINEAR)

    buf = io.BytesIO()
    img.save(buf, format="JPEG", quality=quality, optimize=False)
    return buf.getvalue()


def normalized_to_screen(monitor: dict[str, int], nx: float, ny: float) -> tuple[int, int]:
    """Clamp normalized [0,1] coords slightly away from screen edges to avoid failsafe traps."""
    cx = max(0.002, min(0.998, float(nx)))
    cy = max(0.002, min(0.998, float(ny)))
    x = int(monitor["left"] + cx * monitor["width"])
    y = int(monitor["top"] + cy * monitor["height"])
    return x, y


def handle_input_event(data: dict[str, Any], state: StreamState, monitor: dict[str, int]) -> None:
    """Execute a pointer or keyboard event sent by the Android client."""
    event_type = str(data.get("type", "")).lower()

    try:
        if event_type == "move":
            x, y = normalized_to_screen(monitor, data.get("x", 0.5), data.get("y", 0.5))
            pyautogui.moveTo(x, y)

        elif event_type == "down":
            x, y = normalized_to_screen(monitor, data.get("x", 0.5), data.get("y", 0.5))
            button = str(data.get("button", "left"))
            pyautogui.moveTo(x, y)
            pyautogui.mouseDown(button=button)
            state.mouse_down = True

        elif event_type == "up":
            button = str(data.get("button", "left"))
            if "x" in data and "y" in data:
                x, y = normalized_to_screen(monitor, data["x"], data["y"])
                pyautogui.moveTo(x, y)
            pyautogui.mouseUp(button=button)
            state.mouse_down = False

        elif event_type == "click":
            x, y = normalized_to_screen(monitor, data.get("x", 0.5), data.get("y", 0.5))
            button = str(data.get("button", "left"))
            pyautogui.click(x=x, y=y, button=button)

        elif event_type == "right_click":
            x, y = normalized_to_screen(monitor, data.get("x", 0.5), data.get("y", 0.5))
            pyautogui.click(x=x, y=y, button="right")

        elif event_type == "scroll":
            dy = int(float(data.get("dy", 0)))
            if dy != 0:
                pyautogui.scroll(dy * 120)

        elif event_type == "key":
            key = str(data.get("key", ""))
            if key:
                pyautogui.press(key)

        elif event_type == "text":
            text = str(data.get("text", ""))
            if text:
                pyautogui.write(text, interval=0.01)

        elif event_type == "config":
            if "fps" in data:
                state.fps = max(5, min(60, int(data["fps"])))
            if "quality" in data:
                state.quality = max(20, min(95, int(data["quality"])))
            if "maxWidth" in data:
                state.max_width = max(320, min(2560, int(data["maxWidth"])))
            if "monitor" in data:
                state.monitor_index = max(1, int(data["monitor"]))

    except pyautogui.FailSafeException:
        print("[!] PyAutoGUI failsafe triggered (mouse reached corner). Ignoring event.")
    except Exception as exc:
        print(f"[!] Input event error ({event_type}): {exc}")


async def client_handler(ws: Any, default_state: StreamState) -> None:
    remote = getattr(ws, "remote_address", ("unknown", 0))
    print(f"[+] Phone connected: {remote}")

    state = StreamState(
        fps=default_state.fps,
        quality=default_state.quality,
        max_width=default_state.max_width,
        monitor_index=default_state.monitor_index,
    )
    stop_event = asyncio.Event()

    with mss.mss() as sct:
        monitor = resolve_monitor(sct, state.monitor_index)

        # Send initial metadata so phone knows PC screen aspect ratio.
        await ws.send(
            json.dumps(
                {
                    "type": "hello",
                    "width": monitor["width"],
                    "height": monitor["height"],
                    "monitors": max(1, len(sct.monitors) - 1),
                    "monitor": state.monitor_index,
                }
            )
        )

        async def send_frames() -> None:
            while not stop_event.is_set():
                start = time.monotonic()
                active_mon = resolve_monitor(sct, state.monitor_index)
                try:
                    jpeg = await asyncio.to_thread(
                        capture_jpeg, sct, active_mon, state.max_width, state.quality
                    )
                    await ws.send(jpeg)
                except websockets.ConnectionClosed:
                    break
                except Exception as exc:
                    print(f"[!] Frame capture error: {exc}")
                    await asyncio.sleep(0.1)

                elapsed = time.monotonic() - start
                interval = 1.0 / max(1, state.fps)
                await asyncio.sleep(max(0.001, interval - elapsed))

        async def recv_events() -> None:
            async for message in ws:
                if isinstance(message, bytes):
                    continue
                try:
                    data = json.loads(message)
                except json.JSONDecodeError:
                    continue

                if data.get("type") == "ping":
                    active_mon = resolve_monitor(sct, state.monitor_index)
                    await ws.send(
                        json.dumps(
                            {
                                "type": "pong",
                                "width": active_mon["width"],
                                "height": active_mon["height"],
                                "monitors": max(1, len(sct.monitors) - 1),
                            }
                        )
                    )
                    continue

                active_mon = resolve_monitor(sct, state.monitor_index)
                handle_input_event(data, state, active_mon)

        send_task = asyncio.create_task(send_frames())
        recv_task = asyncio.create_task(recv_events())

        done, pending = await asyncio.wait(
            {send_task, recv_task}, return_when=asyncio.FIRST_COMPLETED
        )
        stop_event.set()
        for task in pending:
            task.cancel()
        for task in done:
            try:
                task.result()
            except (asyncio.CancelledError, websockets.ConnectionClosed):
                pass

    if state.mouse_down:
        try:
            pyautogui.mouseUp(button="left")
        except Exception:
            pass

    print(f"[-] Phone disconnected: {remote}")


async def run_server(host: str, port: int, state: StreamState) -> None:
    local_ip = get_local_ip()
    print("=" * 56)
    print("  PC Vision Server is READY!")
    print(f"  Enter this in your Android app:  {local_ip}:{port}")
    print(f"  Stream: max {state.max_width}px | {state.fps} FPS | JPEG Q{state.quality}")
    print("  Tip: Keep phone & PC on the same Wi-Fi network.")
    print("  Press Ctrl+C to stop.")
    print("=" * 56)

    stop_future: asyncio.Future[None] = asyncio.get_running_loop().create_future()

    def _request_stop(*_: Any) -> None:
        if not stop_future.done():
            stop_future.set_result(None)

    for sig in (signal.SIGINT, signal.SIGTERM):
        try:
            signal.signal(sig, _request_stop)
        except (ValueError, OSError):
            pass

    async def _handler(ws: Any) -> None:
        await client_handler(ws, state)

    async with websockets.serve(
        _handler,
        host,
        port,
        max_size=None,
        ping_interval=10,
        ping_timeout=10,
    ):
        await stop_future


def main() -> None:
    parser = argparse.ArgumentParser(description="PC Vision screen streamer & remote control server")
    parser.add_argument("--host", default="0.0.0.0", help="Bind address (default: 0.0.0.0)")
    parser.add_argument("--port", type=int, default=8765, help="WebSocket port (default: 8765)")
    parser.add_argument("--fps", type=int, default=25, help="Target FPS (default: 25)")
    parser.add_argument("--quality", type=int, default=60, help="JPEG quality 20-95 (default: 60)")
    parser.add_argument("--max-width", type=int, default=1280, help="Max frame width in px (default: 1280)")
    parser.add_argument("--monitor", type=int, default=1, help="Monitor index 1..N (default: 1)")
    args = parser.parse_args()

    state = StreamState(
        fps=args.fps,
        quality=args.quality,
        max_width=args.max_width,
        monitor_index=args.monitor,
    )
    try:
        asyncio.run(run_server(args.host, args.port, state))
    except KeyboardInterrupt:
        print("\nServer stopped.")


if __name__ == "__main__":
    main()
