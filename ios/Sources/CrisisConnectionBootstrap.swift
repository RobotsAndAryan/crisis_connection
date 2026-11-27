import Foundation
import FirebaseCore
@preconcurrency import FirebaseAppCheck
@preconcurrency import FirebaseFirestore

/// Library bootstrap helper for host iOS and macOS apps.
/// Configures Firebase App Check (Debug provider in DEBUG builds, App Attest / DeviceCheck in release)
/// and persistent offline Firestore cache when `GoogleService-Info.plist` is bundled.
public enum CrisisConnectionBootstrap {
    @MainActor
    public private(set) static var isConfigured: Bool = false

    @MainActor
    public static func configure() {
        guard !isConfigured else { return }
        guard Bundle.main.path(forResource: "GoogleService-Info", ofType: "plist") != nil else {
            return
        }

        #if DEBUG
        let providerFactory = AppCheckDebugProviderFactory()
        #elseif os(iOS)
        let providerFactory = AppAttestProviderFactory()
        #else
        let providerFactory = DeviceCheckProviderFactory()
        #endif

        AppCheck.setAppCheckProviderFactory(providerFactory)
        FirebaseApp.configure()

        let settings = FirestoreSettings()
        settings.cacheSettings = PersistentCacheSettings()
        Firestore.firestore().settings = settings
        isConfigured = true
    }
}
