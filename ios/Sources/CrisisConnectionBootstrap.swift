import Foundation
import FirebaseCore
import FirebaseAppCheck
import FirebaseFirestore

/// Library bootstrap helper for host iOS and macOS apps.
/// Configures Firebase App Check and persistent offline Firestore cache when
/// `GoogleService-Info.plist` is bundled; skips gracefully in local sandbox or SwiftUI Previews.
public enum CrisisConnectionBootstrap {
    @MainActor
    public static func configure() {
        guard FirebaseApp.app() == nil else { return }
        guard Bundle.main.path(forResource: "GoogleService-Info", ofType: "plist") != nil else {
            return
        }

        let providerFactory = AppCheckDebugProviderFactory()
        AppCheck.setAppCheckProviderFactory(providerFactory)
        FirebaseApp.configure()

        let settings = FirestoreSettings()
        settings.cacheSettings = PersistentCacheSettings()
        Firestore.firestore().settings = settings
    }
}
