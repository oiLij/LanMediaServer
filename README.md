# LAN Media Server

Lightweight, pure-Java **FTP** and **DLNA/UPnP** media server for Android phones and Android TV (`com.lanmedia.server`). Stream videos, music, and photos over your local Wi-Fi or hotspot—no cloud, no ads, and ~1.8 MB installed.

## Download
Get the latest signed APK from [Releases](https://github.com/oiLij/LanMediaServer/releases/latest).

Builds are signed with a persistent release key and auto-incremented `versionCode`, so future releases install cleanly as in-place **Updates** without wiping saved folders or settings.

## Screenshots
| Stopped (Empty) | Stopped (Folders) | Running |
| :---: | :---: | :---: |
| <img src="screenshots/home-empty.jpg" width="240" alt="Home screen - Stopped before selecting folders"> | <img src="screenshots/home-stopped.jpg" width="240" alt="Home screen - Stopped"> | <img src="screenshots/home-running.jpg" width="240" alt="Home screen - Running"> |

| FTP Settings | DLNA & Idle Settings |
| :---: | :---: |
| <img src="screenshots/settings-ftp.png" width="240" alt="Server settings - FTP"> | <img src="screenshots/settings-dlna.png" width="240" alt="Server settings - DLNA and idle timer"> |

<p align="center">
  <img src="screenshots/notification.jpg" width="380" alt="Notification with Stop & Exit action">
</p>


## Features
- **FTP Server + mDNS Discovery:** Pure-Java FTP server with local service advertisement for fast access from VLC, Kodi, file managers, and desktop clients.
- **DLNA / UPnP Server:** Pure-Java SSDP/SOAP engine with HTTP Range seeking and MiniDLNA-style **All**, **Recently Added**, and **Folders** views.
- **Independent Content Filters:** Separate toggles for **FTP** and **DLNA** (**Videos**, **Music**, **Pictures**, **Other Files**). Empty folders stay hidden automatically.
- **Subtitle & Lyrics Sidecars:** External subtitles (`.srt`, `.vtt`, `.ass`, `.ssa`, `.sub`, `.idx`) stay visible with **Videos**; synced lyrics (`.lrc`) stay visible with **Music**.
- **Port Presets + Custom Entry:** Five conflict-free presets plus a **Custom** option (`1024–65535`) for both servers.
- **Lifecycle & Controls:** Material 3 UI with Android TV D-pad focus support, clickable folder breadcrumbs, **Quick Settings tile**, live rescan hot-reload, and active client counters.
- **Clean Shutdown:** Configurable idle auto-stop & exit timer (`Off`, `30m`, `1h`, `2h`, or custom `1–1440` min) and a notification **Stop & Exit** button that stops servers, removes the app from Recents, and terminates the process.
- **Compact & Modern:** R8-minified ~1.8 MB APK with a pure-vector adaptive icon and Android 13+ monochrome themed icon support.

## Default Ports
| Server | Default Port | Built-in Presets | Custom Range |
| --- | --- | --- | --- |
| **FTP** | `2121` | `2121`, `2122`, `2221`, `3721`, `4121` | `1024–65535` |
| **DLNA** | `8200` | `8200`, `8201`, `8202`, `8282`, `9000` | `1024–65535` |

## Quick Start
1. Install the latest APK from **Releases**.
2. Grant **All Files Access** so local folders can be shared.
3. Set Battery Usage for **LAN Media Server** to **Unrestricted** to prevent background kills during playback.
4. Pick the folders you want to share, adjust ports or content filters in **Server Settings** if needed, and tap **Start**.
5. Connect from your TV, phone, or PC using the displayed FTP address or by selecting **LAN Media Server** under DLNA/UPnP.

## Build (CI)
APKs are built via GitHub Actions (`.github/workflows/build.yml`) using `gradle assembleFullRelease` on feature branches or manual `workflow_dispatch` runs (`main` pushes are ignored).

## License
Licensed under the [MIT License](LICENSE).
