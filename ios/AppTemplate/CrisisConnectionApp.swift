// Copy this entry file into your Xcode iOS or macOS App target after linking
// the local Swift Package `CrisisConnectionIOS` (`CrisisConnectionCore`).
// Uses `CrisisConnectionRootView()` so Xcode's auto-generated `ContentView.swift`
// never shadows the package UI.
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
