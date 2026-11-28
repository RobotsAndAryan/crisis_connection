import Foundation
import FirebaseCore
@preconcurrency import FirebaseAppCheck
@preconcurrency import FirebaseFirestore

/// Scopes Firebase App Check strictly to the dedicated `"crisis-ai"` FirebaseApp used by
/// Firebase AI Logic, returning `nil` for `[DEFAULT]` so Auth and real-time Firestore sync
/// are never stalled by an unregistered iOS or macOS App Check debug token.
private final class CrisisAiAppCheckProviderFactory: NSObject, AppCheckProviderFactory {
    func createProvider(with app: FirebaseApp) -> AppCheckProvider? {
        guard app.name == CrisisConnectionBootstrap.aiAppName else {
            return nil
        }
        #if DEBUG
        return AppCheckDebugProviderFactory().createProvider(with: app)
        #elseif os(iOS)
        return AppAttestProviderFactory().createProvider(with: app)
        #else
        return DeviceCheckProviderFactory().createProvider(with: app)
        #endif
    }
}

/// Library bootstrap helper for host iOS and macOS apps.
/// Configures primary `[DEFAULT]` FirebaseApp for fast Auth + persistent offline Firestore sync
/// and secondary `"crisis-ai"` FirebaseApp with App Check for Firebase AI Logic when
/// `GoogleService-Info.plist` is bundled.
public enum CrisisConnectionBootstrap {
    public static let aiAppName: String = "crisis-ai"
    private static let defaultAppName: String = "__FIRAPP_DEFAULT"

    @MainActor
    public private(set) static var isConfigured: Bool = false

    @MainActor
    public private(set) static var configurationIssue: String?

    @MainActor
    public static var aiApp: FirebaseApp? {
        guard isConfigured else { return nil }
        return FirebaseApp.allApps?[aiAppName] ?? FirebaseApp.allApps?[defaultAppName]
    }

    @MainActor
    public static var defaultApp: FirebaseApp? {
        guard isConfigured else { return nil }
        return FirebaseApp.allApps?[defaultAppName]
    }

    @MainActor
    public static func configure() {
        guard !isConfigured else { return }

        guard let plistPath = Bundle.main.path(forResource: "GoogleService-Info", ofType: "plist") else {
            configurationIssue = "Local only · add GoogleService-Info.plist"
            return
        }

        guard let options = FirebaseOptions(contentsOfFile: plistPath) else {
            configurationIssue = "Local only · invalid GoogleService-Info.plist"
            return
        }

        configurationIssue = nil
        AppCheck.setAppCheckProviderFactory(CrisisAiAppCheckProviderFactory())

        let existingApps = FirebaseApp.allApps ?? [:]
        if existingApps[defaultAppName] == nil {
            FirebaseApp.configure(options: options)
            let settings = FirestoreSettings()
            settings.cacheSettings = PersistentCacheSettings()
            Firestore.firestore().settings = settings
        }

        if existingApps[aiAppName] == nil {
            FirebaseApp.configure(name: aiAppName, options: options)
        }

        isConfigured = true
    }
}
