import Foundation

/// Hands a staged share to the app. Apple doesn't let an extension open its app, so when the open is
/// refused the URL waits in the App Group and the app replays it the next time it becomes active.
enum ShareHandoff {
    private static let deferredKey = "deferred_share_handoff"

    static var groupDefaults: UserDefaults? {
        UserDefaults(suiteName: Bundle.main.infoDictionary?["AppGroupIdentifier"] as? String ?? "group.id.homebase.feed")
    }

    static func open(
        _ url: URL,
        with opener: (URL, @escaping (Bool) -> Void) -> Void,
        defaults: UserDefaults? = groupDefaults,
        completion: @escaping (Bool) -> Void
    ) {
        // A hand-off left from an earlier refused open names a share this one has replaced.
        defaults?.removeObject(forKey: deferredKey)
        opener(url) { opened in
            if !opened { defaults?.set(url.absoluteString, forKey: deferredKey) }
            completion(opened)
        }
    }

    static func takeDeferred(from defaults: UserDefaults? = groupDefaults) -> URL? {
        guard let defaults, let deferred = defaults.string(forKey: deferredKey) else { return nil }
        defaults.removeObject(forKey: deferredKey)
        return URL(string: deferred)
    }
}
