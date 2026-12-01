<p align="center">
  <img src="./docs/readme/banner.webp" alt="TARGET & TARGET PC — Offline P2P File Sharing & Messaging" width="100%">
</p>

# ⚡ TARGET & TARGET PC

> **High-speed, offline-capable P2P file transfer and real-time local + Tailscale messaging across Android and Windows PC — zero cloud, zero external servers.**

TARGET (**`Target Android`**) and TARGET PC (**`TargetPC`**) move files and messages directly between your devices using an embedded dual-stack networking engine written natively in **Kotlin (Android)** and **C# / .NET 8 / WPF (Windows)**.

---

## 📁 Repository Structure

| Folder | Platform | Stack |
|---|---|---|
| [`Target Android/`](./Target%20Android) | Android 7.0+ (`minSdk 24`, `targetSdk 36`) | Kotlin, Jetpack Compose + AppCompat XML, Coroutines, Gson, `WifiP2pManager` |
| [`TargetPC/`](./TargetPC) | Windows 10 / 11 (`x64`) | C#, .NET 8, WPF, `System.Net.Sockets`, `SslStream`, `System.Text.Json` |
| [`docs/screenshots/`](./docs/screenshots) | App UI captures | Real screenshots of **TARGET PC** & **TARGET** |

> **Platform Support Note:** Windows (`TargetPC.exe`, `.zip`, `.msix`) and Android (`.apk`) builds are supported from this codebase. Linux and iOS/macOS targets are not present in this repository (`TargetPC` depends on `.NET 8 WPF` / `net8.0-windows`).

---

## 🔗 Real-Time Connection Modes & Setup

Every transfer mode is strictly scoped to the fastest reliable direct link and works **100% offline** (and remains isolated from active internet adapters like Ethernet Fiber or Mobile Data):

| Scenario | Transport Used | How to Connect |
|---|---|---|
| **Phone ↔ Phone** | **Wi-Fi Direct only** (`192.168.49.*`) | Open **TARGET** on both phones → grant Location / Nearby Wi-Fi permissions → tap **Receive** or select the nearby Wi-Fi Direct peer on **Home** → accept the Wi-Fi Direct prompt and transfer directly with no router needed. |
| **Laptop / Windows PC ↔ Phone** | **Phone Hotspot ↔ Laptop Wi-Fi only** | Turn on **Mobile Hotspot** (5 GHz recommended) on the phone → connect your Windows PC's Wi-Fi to that hotspot → open **TARGET PC** on Windows and **PC Share** on Android. Only the phone hosting the active hotspot is authorized to exchange files with the PC. |
| **Windows PC ↔ Windows PC** | **Same Wi-Fi LAN / Ethernet / Hotspot** | Connect both Windows PCs to the same Wi-Fi, Ethernet switch, or Hotspot → open **TARGET PC** → switch to the **PC to PC** tab → auto-discovered PCs appear immediately for direct single-stream TLS transfer. |
| **Chats (Local + Cross-Network)** | **Local TCP + Tailscale VPN (`100.64.0.0/10`)** | Works offline on Wi-Fi Direct, Hotspot, or LAN, **and** across separate internet connections (e.g., PC on Wi-Fi/Ethernet + Tailscale and Phone on Mobile Data + Tailscale) over TCP port `8779`. |

---

## 💬 Real-Time Chats & 📜 Transfer History

- **Chats (`TARGET` & `TARGET PC`):**
  - Instant peer discovery and two-way text, voice notes (audio recording/playback), images, stickers, GIFs, replies, emoji reactions, unread counters, and per-device filtering (`All`, `Unread`, `Mobiles`, `PCs`).
  - Automatic sync and offline pending-message queue flush (`flushPendingMessagesToPeer`) once a peer comes back online.
- **Transfer History:**
  - Persistent local transfer logs split by `All`, `Sent`, and `Received`, displaying file size, average throughput (`MB/s`), timestamp, SHA-256 verification status, file thumbnails, and one-click open / show-in-folder actions.

---

## ⚙️ Backend Networking Architecture

TARGET embeds its full P2P engine inside both apps (no Node.js, Socket.IO, or external broker):

| Port | Protocol | Service |
|---|---|---|
| `8780` | **UDP** | Multi-interface `TARGET_SHARE` discovery beacon (broadcast every `2.5s`, preserves multiple candidate routes per `DeviceId`, filters virtual/WSL/Hyper-V adapters). |
| `8778` | **TCP + TLS** | Single-stream `FILE_V2` transfer engine (`ProtocolVersion = 2`) with `2 MB` TCP socket buffers, adaptive `512 KB–2 MB` I/O buffers, inline SHA-256 verification (`IncrementalHash` / `MessageDigest`), interrupted partial-file resume, path traversal protection, and instant cancellation (`CancelActiveTransfers()`). |
| `8779` | **TCP** | Persistent JSON control & chat channel (`HELLO`, `CHAT_MSG`, `AUTH_REJECT`) over local interfaces and Tailscale CGNAT (`100.64.0.0/10`). |

### Bandwidth & Internet Isolation (`BandwidthController`)
- **Default Mode (`MaximumSpeed` / `MAXIMUM_SPEED`):** Unlimited (`0` cap).
- **Hardware Isolation:** Transfers running over `WIFI_DIRECT`, `PHONE_HOTSPOT`, or a dedicated non-internet adapter bypass throttling completely so local file transfers run at full link speed even while Ethernet or Mobile Data stays connected.
- **Shared-Adapter Pacing Modes:** Optional `Balanced` (`80 Mbps` Wi-Fi / `350 Mbps` Ethernet) and `InternetSafe` (`12 Mbps` default, `1–500 Mbps` configurable) modes when sharing a single adapter with internet traffic.

---

## 📸 Screenshots

### Windows — TARGET PC

| Home Dashboard | PC to PC Sharing |
|---|---|
| ![TARGET PC Home](./docs/screenshots/pc_home.png) | ![TARGET PC to PC](./docs/screenshots/pc_to_pc.png) |

| Transfer History | Real-Time Chats | Settings |
|---|---|---|
| ![TARGET PC History](./docs/screenshots/pc_history.png) | ![TARGET PC Chats](./docs/screenshots/pc_chats.png) | ![TARGET PC Settings](./docs/screenshots/pc_settings.png) |

### Android — TARGET

| Home (Wi-Fi Direct) | PC & Laptop Sharing | Transfer History | Chats |
|---|---|---|---|
| ![TARGET Home](./docs/screenshots/android_home.png) | ![TARGET PC Share](./docs/screenshots/android_pc.png) | ![TARGET History](./docs/screenshots/android_history.png) | ![TARGET Chats](./docs/screenshots/android_chats.png) |

---

## 🛠️ Building from Source

### Windows (`TargetPC`)
Requires **.NET 8 SDK** (`net8.0-windows`):
```powershell
cd TargetPC
dotnet build TargetPC.csproj -c Release
# Self-contained single-file EXE:
dotnet publish TargetPC.csproj -c Release -r win-x64 --self-contained true -p:PublishSingleFile=true -o Publish\TargetPC_Standalone
```

### Android (`Target Android`)
Requires **JDK 17** and **Android SDK** (`Target Android/local.properties` with `sdk.dir`):
```powershell
cd "Target Android"
.\gradlew.bat testDebugUnitTest assembleDebug
```
Output APK: `Target Android/app/build/outputs/apk/debug/app-debug.apk`
