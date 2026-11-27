# Pre-Built Releases (`releases/`)

Ready-to-copy and ready-to-install builds for **Crisis Connection**:

| File / Platform | Target Devices | How to Install & Open |
| :--- | :--- | :--- |
| **`crisis-connection-android.apk`** | Android 8.0+ phones & tablets (`API 26+`) | Copy `.apk` to your Android device (USB, Google Drive, Quick Share, or download directly from GitHub) -> tap the file -> allow **Install unknown apps** if prompted -> tap **Install** -> tap **Install anyway** if Google Play Protect warns about an unsigned Play Store developer. |
| **`crisis-connection-chrome-extension.zip`** | Desktop Chrome, Brave, Edge (`v116+`) | Unzip into a folder -> open `chrome://extensions` -> enable **Developer mode** (top right) -> click **Load unpacked** -> select the unzipped folder -> click the **Crisis Connection** icon in your browser toolbar to open the Side Panel. |
| **`crisis-connection-web-pwa.zip`** | Any static host, laptop, Android, iPhone, or iPad | Unzip and serve with any static server (`npx serve .`), **or** open the live hosted app directly at **[https://crisis-connection.web.app](https://crisis-connection.web.app)**. |
| **iPhone / iPad Standalone App** | iOS / iPadOS (zero Xcode required) | Open **[https://crisis-connection.web.app](https://crisis-connection.web.app)** in **Safari** -> tap **Share** -> **Add to Home Screen** -> **Add**. *(Apple blocks sideloading raw `.ipa` files without per-device Xcode signing; for native SwiftUI compilation on macOS, open `ios/` in Xcode following [`../docs/RUN_ON_ALL_DEVICES.md`](../docs/RUN_ON_ALL_DEVICES.md).)* |

## Configuring Cloud Access After Installing

- **Live Hosted Website (`https://crisis-connection.web.app`), Pre-Built Android APK, & Pre-Built Extension:**
  - Already work immediately offline in **Local Sandbox** mode (aid camp routing, CPR/trauma protocols, offline Field AI fallback).
  - When connected to the internet, they sync live through Cloud Firestore (`crisis-connection`) using automatic Firebase Anonymous Authentication.
- **Connecting to Your Own Firebase Project (No Rebuild Needed on Web or Extension):**
  1. Click **Setup** (gear icon in the top-right header of the Website or Chrome Extension).
  2. Paste your Firebase Web App `apiKey`, `projectId`, `authDomain`, `appId`, and optional `storageBucket` / `messagingSenderId`, then click **Save & Reconnect**.
  3. Ensure **Authentication -> Sign-in method -> Anonymous** and **Cloud Firestore** are enabled in your Firebase Console.

For complete setup, LAN/WAN sync details, and source build instructions across all platforms, see [`../docs/RUN_ON_ALL_DEVICES.md`](../docs/RUN_ON_ALL_DEVICES.md).
