# USB-C File Share (v1.0)

High-speed, offline Android-to-Android file transfer app using raw **TCP sockets over USB Tethering (RNDIS/NCM)** without Wi-Fi, internet, or MTP bottlenecks.

## Features (v1.0)
- **Full Wire Speed:** Confirmed **36.6 MB/s** sustained average on a 5.58 GB file over USB 2.0 (scales higher on USB 3.x devices and cables).
- **Auto-Find Receiver:** One-tap UDP broadcast discovery (port `50001`) detects the receiver's device name and USB IP automatically.
- **Files, Multi-File Batches & Folders:** Send single files, multiple files, or entire folders while preserving nested subfolder structure inside `Downloads/UsbShare/`.
- **Instant Cancel:** Aborts active transfers cleanly and deletes incomplete partial files.
- **Material 3 UI & Adaptive Icon:** Clean card-based interface with live MB/s speed, progress bar, and custom pixel-art adaptive launcher icon.

## How to Use
1. Install the app on **both Android devices**.
2. Connect both phones using a **USB-C to USB-C data cable**.
3. On **one phone**, open the app, tap **USB Settings**, and turn **USB Tethering** ON.
4. On the **Receiver** phone, tap **Start Receiving**.
5. On the **Sender** phone, tap **Auto-Find** (or enter the Receiver's USB IP manually).
6. Tap **Send Files** or **Send Folder** to start transferring.
7. Received files are saved automatically to `Downloads/UsbShare/`.

> **Note:** Disable any active VPN on both devices if the connection times out, as VPNs can block local USB subnet traffic.

## Tech Stack
- **Language:** Kotlin + XML (Material 3)
- **Networking:** `ServerSocket` / `Socket` (TCP port `50000`, 256 KB chunks, 512 KB socket buffers) & `DatagramSocket` (UDP port `50001`)
- **Storage:** Android `MediaStore` API & `DocumentFile`
- **Concurrency:** Kotlin Coroutines (`Dispatchers.IO`)

## Roadmap
- Foreground service with persistent notification progress bar for background/screen-off transfers
- Transfer history log
- Optional checksum verification

## AI Usage Disclaimer
As a new developer, I used AI tools to assist with writing code, debugging, and generating the app icon for this project. Every feature has been built, tested, and verified on real Android hardware. Feedback, suggestions, and contributions are always welcome!

## About This Project
I originally built this app for my own personal use, put in the effort to make it work reliably and look presentable, and decided to share it here in case others find it useful too. I plan to keep improving it and adding new features based on my own day-to-day experience as well as requests from anyone using it—feel free to open an issue or suggest ideas!
