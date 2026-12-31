# PC Vision (Floating PC Monitor + Camera Hand Tracking)

Apna custom open-source project jo **PC ki screen** ko wireless Wi-Fi ke through tumhare Android phone par **floating AR/VR screen** ke roop mein dikhata hai — **bina ARCore ke** (Vivo T2x 5G jaise phones par bhi chalega!).

## Features (v1)
- **Live Wireless PC Screen Stream** (Python `mss` + `Pillow` + `websockets`)
- **Camera Hand Tracking** (MediaPipe Hand Landmarker — pinch = left click/drag)
- **Move & Resize** floating PC window via top move bar / bottom-right corner handle
- **No VR Box Needed:** Built-in **AR Single Mode** (test right now) + **VR Stereo Mode** toggle (jab Cardboard VR box lo)
- **Front / Back Camera Toggle** (front camera se bina VR box ke test karna super easy hai)
- **Cinema Mode** (dark background) & **Room Passthrough**
- **Virtual Gyro Head Tracking + One-tap Recenter** (Vivo T2x friendly)
- **Direct Touch Fallback** & Scroll buttons (`▲` / `▼`)

---

## 1. APK Download (GitHub Actions)
1. Is folder ko GitHub repo par push karo.
2. GitHub repo mein **Actions** tab kholo → **"Build PC Vision APK"** run complete hone ka wait karo (~3–5 min).
3. Neeche **Artifacts** se **`pc-vision-debug-apk`** download karo → unzip karke `app-debug.apk` apne phone mein install karo.

---

## 2. PC Server Chalana (Windows)
1. `pc-server/start_server.bat` par double-click karo.
2. Terminal mein aisa IP dikhega:
   ```
   Enter this in your Android app:  192.168.1.5:8765
   ```
3. Windows Firewall popup aaye to **Private networks** allow kar do.
4. Phone aur PC **same Wi-Fi** par hone chahiye.

*(Optional flags: `python server.py --fps 30 --quality 65 --max-width 1280 --monitor 1`)*

---

## 3. Phone App Use Karna
1. **PC Vision** app kholo → PC ka `IP:8765` daalo.
2. Bina VR box test ke liye:
   - **VR Stereo Mode:** OFF
   - **Front Camera:** ON
3. **Launch PC Vision** dabao aur Camera permission allow karo.
4. **Controls:**
   - **Index finger** dikhao → cursor move hoga.
   - **Thumb + Index pinch** PC window par → left click / drag.
   - **Top bar pinch + drag** → floating PC screen move karo.
   - **Bottom-right circle pinch + drag** → PC screen resize karo.
   - **VR button** → Cardboard side-by-side stereo mode on/off.
   - **Room / Cinema** → camera passthrough ya dark theatre mode.
   - **Recenter** → gyro drift fix + window center.

---

## Project Structure
```text
pc-vision/
├── pc-server/
│   ├── server.py           # Screen capture + WebSocket + mouse/keyboard control
│   ├── requirements.txt
│   └── start_server.bat
├── android-app/            # Kotlin Android app (CameraX + MediaPipe + OkHttp + Canvas AR/VR)
└── .github/workflows/
    └── build-apk.yml       # Auto-builds & uploads debug APK on push
```
