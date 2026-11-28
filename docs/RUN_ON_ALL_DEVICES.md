# Running, Installing & Configuring Crisis Connection on Every Device

This step-by-step guide covers **copy-and-install pre-built packages**, **configuring Firebase & AI access**, **connecting devices together (5G / Wi-Fi / BLE Mesh / Offline)**, and **building from source** across **Web (Desktop & Mobile PWA)**, **Chrome Extension (MV3 Side Panel)**, **Android (Kotlin + Compose)**, and **iOS / macOS (SwiftUI)**.

---

## 1. Fastest Way: Copy & Install Pre-Built Apps (No Coding or Build Tools Needed)

All pre-built distributables live in the [`releases/`](../releases/) directory of this repository, alongside the live hosted web app.

### A. Desktop, Laptop, or Any Browser (Windows, macOS, Linux, Android, iOS)
1. Open **[https://crisis-connection.web.app](https://crisis-connection.web.app)** in your browser.
2. *(Optional)* Install as a standalone offline-ready app:
   - **Chrome / Edge / Brave (Desktop):** Click the **Install Crisis Connection** icon in the right side of the address bar.
   - **Chrome on Android:** Tap **⋮ -> Add to Home screen -> Install**.
   - **Safari on iPhone / iPad:** Tap **Share (square with upward arrow) -> Add to Home Screen -> Add**.
3. Click **Field pack** in the top bar once while online so aid camps, hazard zones, and emergency protocols are cached locally before going offline.

### B. Android Phone or Tablet (`releases/crisis-connection-android.apk`)
1. On your Android phone (Android 8.0 / API 26 or newer), download [`releases/crisis-connection-android.apk`](../releases/crisis-connection-android.apk) from GitHub (or copy it from your computer via USB cable, Google Drive, or Quick Share).
2. Open your **Files** / **Downloads** app and tap `crisis-connection-android.apk`.
3. If Android prompts **"For your security, your phone currently isn't allowed to install unknown apps from this source"**:
   - Tap **Settings** -> toggle **Allow from this source** ON -> tap Back.
4. Tap **Install**.
5. If Google Play Protect shows **"Blocked by Play Protect"** / **"Unrecognized app developer"** (standard for debug-signed hackathon APKs not published on Google Play):
   - Tap **More details** -> tap **Install anyway**.
6. Tap **Open**. The app launches immediately with all 3 field tabs (**Camps**, **Field AI**, **Protocols**), connects to live Cloud Firestore when online, and prompts for **Nearby devices (Bluetooth)** permission so the always-on BLE Mesh radio can sync directly with nearby Android, iOS, and Chrome Extension units both online and offline.

### C. Chrome / Brave / Edge Side Panel Extension (`releases/crisis-connection-chrome-extension.zip`)
1. Download [`releases/crisis-connection-chrome-extension.zip`](../releases/crisis-connection-chrome-extension.zip) and extract/unzip it into a permanent folder on your computer (for example, `~/CrisisConnectionExtension`).
   - *(If you cloned this repo locally, you can also use `chrome-extension/dist` after running `npm run build:extension`.)*
2. Open Chrome (v116+), Brave, or Edge and navigate to `chrome://extensions` (or `brave://extensions` / `edge://extensions`).
3. Turn **Developer mode** ON in the top-right corner.
4. Click **Load unpacked** (top-left) and select the unzipped folder containing `manifest.json`.
5. Click the puzzle-piece **Extensions** icon in your browser toolbar, pin **Crisis Connection**, and click its icon to open the lean Side Panel companion beside any tab.
6. *(Optional BLE Mesh)* Click **Pair BLE** in the Side Panel header (or in the Web app's **Local mesh** tab) on Chrome, Brave, or Edge to link directly over Web Bluetooth to a nearby Android or iOS handset running Crisis Connection. Paired BLE links stay active in both **Online** and **Offline** modes.

### D. iPhone, iPad & macOS
- **Instant install on any iPhone or iPad (No Mac or Apple Developer account needed):**
  1. Open **[https://crisis-connection.web.app](https://crisis-connection.web.app)** in **Safari**.
  2. Tap **Share -> Add to Home Screen -> Add**.
  3. Launch **CrisisConnect** from your Home Screen: it runs full-screen in standalone mode (`#111211` Matte Graphite theme), syncs live in ~150-200 ms with the laptop website and Android app over Wi-Fi or 5G, and caches data for offline use.
- **Native SwiftUI iOS / macOS build (`ios/`):**
  - Apple iOS hardware blocks sideloading raw `.ipa` files unless cryptographically signed with your own Apple ID / Team in Xcode. To run the native SwiftUI + Apple Foundation Models build on an iPhone, iPad, or Mac, follow **Section 4D** below (takes ~2 minutes with a free Apple ID in Xcode).

---

## 2. How to Configure Access & Credentials from Any Platform

Crisis Connection works in **two modes**:
1. **Zero-Config Offline / Sandbox Mode:** Works immediately with zero credentials (all 5 aid camps, Dijkstra safe routing, 2-tab local mesh, CCTV schematic analyzer, and all 6 CPR/trauma protocols).
2. **Live Cloud & Cross-Device Sync Mode:** Connects Web, Chrome Extension, Android, and iOS together in real time via Cloud Firestore + Cloud Gemini.

### Option A: Use or Switch Firebase Credentials Live In-App (Web & Chrome Extension, No Rebuild)
If you open the Web app or Chrome Extension and want to connect it to a Firebase project (or switch projects) without touching code:
1. Click **Setup** (the gear icon in the top-right corner of the Website or Chrome Extension Side Panel).
2. Enter your Firebase Web App values from **Firebase Console -> Project Settings -> General -> Your apps -> Web app**:
   - `API Key` (`AIza...`)
   - `Project ID` (for example, `crisis-connection`)
   - `Auth Domain` (`<project-id>.firebaseapp.com`)
   - `App ID` (`1:...:web:...`)
   - *(Optional)* `Storage Bucket`, `Messaging Sender ID`, `App Check Debug Token`, `reCAPTCHA v3 Site Key`
3. Click **Save & Reconnect**. The status indicator dot next to the gear icon turns **green** once connected.

### Option B: Full One-Time Setup for Your Own Firebase Project (If Hosting Your Own Backend)
If you create your own Firebase project from scratch in the [Firebase Console](https://console.firebase.google.com/):
1. **Enable Anonymous Auth (Required for Multi-Device Firestore Sync):**
   - Go to **Build -> Authentication -> Get started -> Sign-in method -> Anonymous -> Enable -> Save**.
   - *(Why: `firestore.rules` requires `request.auth != null` so every laptop, phone, and extension signs in silently with an anonymous session.)*
2. **Create Cloud Firestore Database & Deploy Security Rules:**
   - Go to **Build -> Firestore Database -> Create database** (choose `(default)` database in any region).
   - Deploy the included `firestore.rules` file:
     ```bash
     npx firebase-tools login
     npx firebase-tools use <your-project-id>
     npx firebase-tools deploy --only firestore:rules
     ```
     *(Or copy-paste the contents of [`../firestore.rules`](../firestore.rules) into **Firestore Database -> Rules -> Publish**.)*
3. **Enable Firebase AI Logic (Required for Live Cloud Gemini Inference):**
   - Go to **Build -> Firebase AI Logic -> Get started** and enable the **Gemini Developer API** (Google AI backend).
4. **Optional: Enable On-Device Gemini Nano 4 in Desktop Chrome (v139+):**
   - Open `chrome://flags/#prompt-api-for-gemini-nano-multimodal-input` -> set to **Enabled**.
   - Open `chrome://flags/#optimization-guide-on-device-model` -> set to **Enabled BypassPerfRequirement**.
   - Relaunch Chrome, open Crisis Connection, and click **Field pack** to warm up Gemini Nano 4 locally.
5. **Optional: App Check Setup (Only if You Enforce App Check on Firebase AI Logic):**
   - Crisis Connection isolates App Check onto a secondary `"crisis-ai"` Firebase instance so **Auth and Firestore cross-device sync never stall on new phones or browsers**.
   - If you enforce App Check on Firebase AI Logic: register your app under **Build -> App Check -> Apps**, generate a debug token in **Manage debug tokens**, and paste that UUID into **Setup -> App Check Debug Token** (or `.env` `VITE_APP_CHECK_DEBUG_TOKEN=<your-uuid>`).
6. **Optional: Remote Config Keys:**
   - Under **Engage -> Remote Config**, you can add optional live parameters:
     - `cloud_model_name` (`gemini-3.5-flash-lite`)
     - `default_inference_mode` (`prefer_on_device`)
     - `danger_weight` (`0.45`)
     - `mesh_base_cycle_sec` (`15`)

---

## 3. How Devices Connect & Sync Together (Dual Internet + BLE Mesh)

Crisis Connection runs **Dual Internet + BLE Mesh** simultaneously so phones and laptops sync over Cloud Firestore when connected AND directly over Bluetooth Low Energy (`BLE`) whenever nearby, even in total cellular/Wi-Fi blackouts.

- **Shared Cross-Platform BLE GATT Wire Spec (Android + iOS + Web / Chrome Extension):**
  - **Service UUID:** `7C1D0001-4B52-4953-4953-434F4E4E4543`
  - **Characteristic UUID:** `7C1D0002-4B52-4953-4953-434F4E4E4543` (Read, Write, WriteWithoutResponse, Notify)
  - **Compact JSON Payload (`<= 180` UTF-8 bytes):** carries camp ID, open beds, status (`A`/`O`/`D`/`X`), safety level, Lamport version, timestamp, multi-hop TTL (`0..3`), message ID deduplication (`m`), and Undo override (`u`).
- **Online-to-Offline Bridging:** When an **Offline** Android or iOS handset sends a camp update over BLE to a nearby **Online** phone or Chrome Extension/Web tab, the online device applies the update immediately and bridges it up to **Cloud Firestore** without echo loops so distant base-camp dashboards receive it too.

| Scenario | Network Needed | What Syncs Live |
| :--- | :--- | :--- |
| **Laptop Website <-> Phone App / Mobile PWA / Chrome Extension** | Any internet on each device (Laptop on Wi-Fi + Phone on 5G cellular, or same Wi-Fi) | **Real-time (~150-200 ms) via Cloud Firestore:** Adjusting beds (`-1 / +1 bed`), logging a field report (`Reconcile N` badge updates live on Laptop), reporting a camp **Destroyed** (Laptop map reroutes safest green path + shows red Critical Alert banner), clicking **Undo**, **Commit resolution**, or **Reset demo**. |
| **Android <-> iOS <-> Chrome Extension / Web over BLE Mesh** | **Zero internet required** (Bluetooth ON; also runs simultaneously while Online!) | **Direct BLE GATT relay + multi-hop forwarding:** Android and iOS advertise and scan automatically; Chrome Extension and Web click **Pair BLE** to connect over Web Bluetooth. Camp bed counts, status (`A/O/D/X`), Destroy alerts, and Undo overrides sync peer-to-peer and bridge into Firestore on any online node. |
| **Phone Browser Opening Laptop Dev/Preview Server Over Local Wi-Fi (LAN)** | Phone & Laptop on the same Wi-Fi router | Run `npm run dev` (`:5173`) or `npm run preview` (`:4173`) on your laptop and open the printed `Network: http://192.168.x.x:4173/` URL on your phone. *(Allow TCP port `4173`/`5173` in your laptop firewall if blocked.)* |
| **2 Browser Tabs Offline on the Same Laptop** | **Zero internet** (DevTools Network Offline or Wi-Fi off) | **Real-time offline gossip via `BroadcastChannel`:** Open **Local mesh -> Open 2nd handset tab**, switch both to **Offline**, and test camp destruction (`4 s` Emergency burst), bed reports, and dropped hazards. |
| **Single Phone or Laptop in Total Blackout (`Offline` / Airplane Mode)** | **Zero internet** | Detaches cloud listeners cleanly while keeping BLE Mesh + `BroadcastChannel` active; runs local cached aid camps, offline Dijkstra routing, cached 6 emergency protocols, and on-device AI (Gemini Nano 4 / Apple Intelligence / transparent `Offline rules` fallback). |

### Platform BLE Permissions Checklist
- **Android (`android/app/src/main/AndroidManifest.xml`):** Declares `BLUETOOTH_SCAN` (`neverForLocation`), `BLUETOOTH_ADVERTISE`, `BLUETOOTH_CONNECT` (Android 12+), legacy `BLUETOOTH`, `BLUETOOTH_ADMIN`, `ACCESS_FINE_LOCATION` (`maxSdkVersion="30"`), and `android.hardware.bluetooth_le` (`required="false"`). Grant **Nearby devices** when prompted on launch.
- **iOS & macOS (`Info.plist`):** When creating your Xcode App target (Section 4D), add the **`NSBluetoothAlwaysUsageDescription`** key in your target's **Info** tab, for example: `Crisis Connection uses Bluetooth Low Energy to relay aid camp updates with nearby responders when cellular or Wi-Fi is down.` *(On iOS Simulator, CoreBluetooth reports `.unsupported` and stays safely disabled without crashing.)*
- **Chrome Extension & Web (`Pair BLE`):** Requires a Chromium browser with Web Bluetooth (Chrome, Brave, or Edge on Desktop or Android) over `chrome-extension://`, `https://`, or `http://localhost`. Click **Pair BLE** in the Extension header or **Local mesh** tab and pick any nearby Crisis Connection Android/iOS handset.

---

## 4. Building Every Platform from Source

### A. Web PWA (`dist/`)
```bash
git clone https://github.com/RobotsAndAryan/crisis_connection.git
cd crisis_connection
npm install
cp .env.example .env    # Fill in Firebase Web config (or configure later in-app via Setup)
npm run dev             # Dev server at http://localhost:5173 (and LAN IP)
npm run build           # Production PWA build in dist/
npm run preview         # Production preview at http://localhost:4173 (and LAN IP)
```

### B. Chrome Extension (`chrome-extension/dist/`)
```bash
npm run build:extension
```
Outputs the verified Manifest V3 extension package to `chrome-extension/dist/`.

### C. Android Native App (`android/`)
You can build from the command line using the included Gradle Wrapper (`./gradlew`) **or** in Android Studio:

1. *(Optional for your own Firebase project)* Place your `google-services.json` (package name `com.crisisconnection.android`) at `android/app/google-services.json`. Without it, Gradle still builds cleanly in offline sandbox mode.
2. **Command-line build (JDK 17+ and Android SDK 35):**
   ```bash
   cd android
   ./gradlew testDebugUnitTest assembleDebug
   ```
   The installable APK is written to `android/app/build/outputs/apk/debug/app-debug.apk`.
3. **Android Studio build:** Open the `android/` folder in Android Studio Ladybug+ -> wait for Gradle Sync -> click **Run (`app`)**.

### D. iOS & macOS Native SwiftUI Package (`ios/`)
1. Open **macOS** with **Xcode 16.3+ or Xcode 26+** (Swift 6.1+).
   - *(Note: On-device Apple Foundation Models requires iOS 26 / macOS 26 on Apple Intelligence hardware; on iOS 18+ / macOS 15+ or Simulators, the package compiles cleanly and uses Cloud Gemini + offline fallback.)*
2. To run unit tests via CLI on macOS:
   ```bash
   cd ios
   swift test
   ```
3. To build & install onto an iPhone, iPad, or Mac in Xcode:
   - **File -> New -> Project -> App (SwiftUI)** (set Signing Team to your Apple ID under **Signing & Capabilities**).
   - **File -> Add Package Dependencies -> Add Local...** -> select the `ios/` folder -> link `CrisisConnectionCore`.
   - *(Optional for live Firebase)* Drag `GoogleService-Info.plist` into your Xcode App target (**Copy items if needed**).
   - *(App Icon)* Replace your Xcode App target's default `Assets.xcassets` (or drag [`../ios/AppTemplate/Assets.xcassets/AppIcon.appiconset`](../ios/AppTemplate/Assets.xcassets/AppIcon.appiconset) into your `Assets.xcassets`) so the Matte Graphite Crisis Connection icon appears on iPhone, iPad, and Mac Home Screens.
   - *(Required for live BLE Mesh on physical iPhone/iPad/Mac)* In your Xcode App target's **Info** tab (`Info.plist`), add **`Privacy - Bluetooth Always Usage Description`** (`NSBluetoothAlwaysUsageDescription`) with a short explanation such as `Crisis Connection uses Bluetooth Low Energy to relay aid camp updates with nearby responders when offline.`
   - Replace the generated `@main` App file with [`../ios/AppTemplate/CrisisConnectionApp.swift`](../ios/AppTemplate/CrisisConnectionApp.swift) (it launches `CrisisConnectionRootView()` so Xcode's auto-generated `ContentView.swift` cannot shadow the package UI; you can delete the generated `ContentView.swift`) and press **Cmd + R**.
   - *(If iOS prompts **"Untrusted Developer"** on first run with a free Apple ID: on your iPhone open **Settings -> General -> VPN & Device Management** -> tap your Apple ID -> tap **Trust**.)*

### E. Automated Cross-Platform Verification & CI
- Local verification across Web, Chrome Extension, Android, and iOS:
  ```bash
  npm run verify:platforms
  ```
- GitHub Actions CI ([`.github/workflows/build-all-platforms.yml`](../.github/workflows/build-all-platforms.yml)) automatically builds Web PWA, Chrome Extension, Android APK (`ubuntu-latest`), and tests the Apple Swift Package (`macos-15`) on every push to `main`.

---

## 5. Troubleshooting Common Access & Install Issues

| Issue | Cause | Solution |
| :--- | :--- | :--- |
| Android says **"App not installed"** or **"Blocked by Play Protect"** | Sideloading a debug-signed APK outside Google Play | Enable **Install unknown apps** for your Files/Browser app, and tap **More details -> Install anyway** on the Play Protect prompt |
| Phone cannot reach `http://192.168.x.x:4173` on Wi-Fi | Laptop firewall blocking incoming LAN port or AP client isolation | Allow TCP port (`sudo ufw allow 4173/tcp` on Linux), or open **[https://crisis-connection.web.app](https://crisis-connection.web.app)** directly on your phone |
| Laptop and phone changes do not sync | Either device is set to **Offline**, or Anonymous Auth isn't enabled on custom Firebase project | Ensure both devices show **Base camp / Online**, and confirm **Authentication -> Sign-in method -> Anonymous** is enabled in Firebase Console |
| Camera or Microphone blocked on `http://192.168.x.x` | Browsers restrict `getUserMedia` and Speech API to HTTPS or `localhost` | Open the HTTPS site (`https://crisis-connection.web.app`) when testing camera or voice on mobile |
| Chrome **Nano 4** shows `Unavailable` | Using non-Chrome browser, mobile browser, or Prompt API flag disabled | Use Chrome Desktop v139+ with `chrome://flags/#prompt-api-for-gemini-nano-multimodal-input` enabled, or rely on automatic Cloud Gemini / offline fallback |
| Cloud AI shows **`Offline rules`** with a reason note on a new browser or debug APK | Local on-device neural LLM (`Gemini Nano 4` / `Apple Intelligence`) is unavailable AND Firebase AI Logic enforces App Check on cloud Gemini calls | Read the inline reason shown under the `Offline rules` badge. For Cloud Gemini, open browser DevTools Console (or Android `adb logcat \| grep DebugAppCheckProvider`), copy the printed `Firebase App Check debug token: <uuid>`, and register it in **Firebase Console -> App Check -> Apps -> Manage debug tokens** (or set `VITE_RECAPTCHA_SITE_KEY` for public web traffic) |
| **Pair BLE** button is disabled or finds no devices | Browser lacks Web Bluetooth (Safari/Firefox), Bluetooth is off, or nearby phone has not granted BLE permissions | Use Chrome, Brave, or Edge on Desktop or Android, turn Bluetooth ON on both devices, grant **Nearby devices** on Android or add `NSBluetoothAlwaysUsageDescription` to `Info.plist` on iOS, and keep Crisis Connection open on the phone |
| iPhone says **"Untrusted Developer"** after Xcode install | Free Apple ID development certificate not yet trusted on device | Open iPhone **Settings -> General -> VPN & Device Management** -> select your Apple ID -> tap **Trust** |
| Xcode builds iOS app cleanly but screen is blank / Simulator logs `cannot add handler to 0 from 0` | Xcode's auto-generated `ContentView.swift` shadowed `ContentView()`, or Simulator needs a clean reset | Ensure your `@main` App calls `CrisisConnectionRootView()` (from `CrisisConnectionCore`) and delete Xcode's default `ContentView.swift`. If Simulator still appears blank, run **Product -> Clean Build Folder** (`Shift + Cmd + K`) and **Device -> Erase All Content and Settings** in Simulator *(note: `cannot add handler to 0 from 0` and `PointerUI` lines are harmless iOS Simulator runtime logs)* |
