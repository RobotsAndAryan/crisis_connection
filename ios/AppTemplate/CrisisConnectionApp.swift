// Copy this entry file and `ios/AppTemplate/Assets.xcassets` (containing the
// Matte Graphite `AppIcon` set for iOS & macOS) into your Xcode App target after
// linking the local Swift Package `CrisisConnectionIOS` (`CrisisConnectionCore`).
// Uses `CrisisConnectionRootView()` so Xcode's auto-generated `ContentView.swift`
// never shadows the package UI.
//
// Required Info.plist key for always-on CoreBluetooth BLE Mesh:
//   NSBluetoothAlwaysUsageDescription
//   Example value: "Crisis Connection uses Bluetooth Low Energy to sync aid camp updates with nearby field devices even without internet."
import SwiftUI
import CrisisConnectionCore

@main
struct CrisisConnectionApp: App {
    init() {
        CrisisConnectionBootstrap.configure()
    }

    var body: some Scene {
        WindowGroup {
            CrisisConnectionRootView()
        }
    }
}
