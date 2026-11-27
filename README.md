# Crisis Connection: Closed-Loop Hybrid AI Humanitarian Aid Network

[![License: Apache 2.0](https://img.shields.io/badge/License-Apache_2.0-blue.svg)](./LICENSE)
[![Live Demo](https://img.shields.io/badge/Live_Demo-crisis--connection.web.app-4ea1f3)](https://crisis-connection.web.app)

**Live Hosted App (Desktop & Mobile PWA):** [https://crisis-connection.web.app](https://crisis-connection.web.app)

Built for **#BuildHybridAI** using the **Firebase AI Logic Hybrid Inference SDK** across **Web (Desktop & Mobile PWA)**, **Chrome Side Panel Extension**, **Android (Kotlin + Compose + Gemini Nano 4)**, and **iOS / macOS (SwiftUI + Apple Foundation Models)**, backed by **Cloud Firestore**, **Firebase Authentication**, **Firebase App Check**, and **Firebase Remote Config**.

---

## Ready-to-Install Builds (`releases/`)

You do not need to compile anything to try Crisis Connection across your devices. Pre-built packages are included in [`releases/`](./releases/):

| Platform | Ready-to-Use Artifact / URL | Quick Install Steps |
| :--- | :--- | :--- |
| **Web (Laptop, Desktop, Any Phone)** | **[https://crisis-connection.web.app](https://crisis-connection.web.app)** or [`releases/crisis-connection-web-pwa.zip`](./releases/crisis-connection-web-pwa.zip) | Open URL in any browser. Click **Install** in Chrome/Edge address bar (or **Add to Home Screen** on mobile) for standalone offline PWA mode. |
| **Android Phone / Tablet** | [`releases/crisis-connection-android.apk`](./releases/crisis-connection-android.apk) | Copy `.apk` to any Android 8.0+ device -> tap to open -> allow **Install unknown apps** -> tap **Install** (*More details -> Install anyway* if Play Protect prompts). |
| **Chrome / Brave / Edge Extension** | [`releases/crisis-connection-chrome-extension.zip`](./releases/crisis-connection-chrome-extension.zip) | Unzip -> open `chrome://extensions` -> toggle **Developer mode** ON -> click **Load unpacked** -> select unzipped folder -> open from toolbar icon. |
| **iPhone / iPad** | **[https://crisis-connection.web.app](https://crisis-connection.web.app)** (PWA) or [`ios/`](./ios/) (Xcode) | **Zero-Xcode install:** Open URL in Safari -> **Share -> Add to Home Screen**. **Native SwiftUI build:** Open `ios/` in Xcode on macOS (see [docs/RUN_ON_ALL_DEVICES.md](./docs/RUN_ON_ALL_DEVICES.md)). |

> **Full Installation, Access Configuration & Multi-Device Sync Guide:** See **[docs/RUN_ON_ALL_DEVICES.md](./docs/RUN_ON_ALL_DEVICES.md)** for complete step-by-step instructions, credential setup, LAN/WAN sync details, and troubleshooting for every platform.

---

## Configuring Access & Multi-Device Sync

1. **Works Out of the Box:**
   - The hosted site (`https://crisis-connection.web.app`) and pre-built releases work immediately in **Offline / Sandbox** mode and connect automatically to real-time Cloud Firestore (`crisis-connection`) when online.
2. **Cross-Device Live Sync (Laptop + Phone + Extension over Wi-Fi or 5G):**
   - Keep devices in **Base camp / Online** mode. Adjusting open beds (`-1 / +1 bed`), submitting a field report, reporting a camp **Destroyed** (or tapping **Undo**), or committing **Cloud reconciliation** propagates across all connected devices in **~150-200 ms** via Cloud Firestore (`aidCamps`, `emergencyAlerts`, `fieldReports`).
   - Switching any device to **Offline** detaches cloud listeners cleanly and locks inference to on-device models + cached aid camps and protocols.
3. **Using Your Own Firebase Project (Zero Rebuild Required on Web & Extension):**
   - Click **Setup** (gear icon in the top-right corner of the Website or Chrome Extension), paste your Firebase Web config (`apiKey`, `projectId`, `authDomain`, `appId`), and click **Save & Reconnect**.
   - In your Firebase Console, ensure **Authentication -> Sign-in method -> Anonymous**, **Cloud Firestore** (with [`firestore.rules`](./firestore.rules)), and **Firebase AI Logic** (Gemini API) are enabled.

---

## Architecture & Platform Split

```
┌───────────────────────────┐   1. Pre-Departure Cache      ┌───────────────────────────────┐
│  MAIN BASE CAMP (WEBSITE) │ ────────────────────────────► │ FIELD COMPANIONS (APPS & EXT) │
│ • Full Tactical SVG Map   │  Aid Camps, Beds, Protocols   │ • Android APK (Gemini Nano 4) │
│ • Multimodal Ward CCTV    │  + On-Device Model Warm-Up    │ • iOS/macOS (Apple FM)        │
│ • AI Conflict Resolution  │                               │ • Chrome Side Panel Extension │
│ • Uncertainty Audit Log   │ ◄──────────────────────────── │ • Quick Bed & Status Updates  │
│ • Shortage Forecasting    │   2. Real-Time Firestore &    │ • 6 Offline Trauma Protocols  │
└───────────────────────────┘      Offline Broadcast Mesh   └───────────────────────────────┘
```

- **Website (`src/`):** Full Base Camp & Field workbench with interactive Sector Meridian topographic map (`distance x danger` Dijkstra routing), Multimodal Field AI (text, voice, camera), Adaptive X-Cycle Local Mesh (`BroadcastChannel` 2-tab offline sync), Cloud Command (CCTV ward bed counter, conflict resolution, shortage forecasting), Diagnostics, and 3-Minute Demo Guide.
- **Chrome Side Panel Extension (`chrome-extension/`):** Focused, clutter-free 2-tab companion (**Field AI & Protocols** + **Camps**) with one-click link to the full command site and live Firestore sync.
- **Android Native (`android/`) & iOS/macOS Native (`ios/`):** Focused, clutter-free 3-tab field handsets (**Camps**, **Field AI**, **Protocols**) built in Jetpack Compose (Material 3 Matte Graphite) and SwiftUI (Apple HIG Matte Graphite) with live bed adjustments, 2-step camp destruction alerts + Undo, and real-time Firestore sync.

---

## Developer Quick Start (Build from Source)

```bash
# 1. Install & run Web PWA locally (serves localhost:5173 + LAN IP for phones on Wi-Fi)
npm install
cp .env.example .env
npm run dev

# 2. Run unit tests, typecheck, Web PWA + Chrome Extension build, and platform checks
npm run verify:platforms

# 3. Build Android Debug APK via Gradle Wrapper (requires JDK 17+ & Android SDK 35)
cd android && ./gradlew testDebugUnitTest assembleDebug

# 4. Run Swift Package tests on macOS (requires Xcode 16.3+ / Swift 6.1+)
cd ios && swift test

# 5. Deploy Web PWA & Firestore rules to Firebase Hosting
npx firebase-tools deploy --only hosting,firestore:rules
```

Additional documentation:
- **[docs/RUN_ON_ALL_DEVICES.md](./docs/RUN_ON_ALL_DEVICES.md):** Step-by-step installation, access configuration, and troubleshooting on every device
- **[releases/README.md](./releases/README.md):** Pre-built installer guide
- **[DESIGN.md](./DESIGN.md):** Matte Graphite Field Instrument design system
- **[docs/DEVPOST_SUBMISSION.md](./docs/DEVPOST_SUBMISSION.md):** Project write-up and 3-minute demo script

---

## License

Licensed under the [Apache License 2.0](./LICENSE).
