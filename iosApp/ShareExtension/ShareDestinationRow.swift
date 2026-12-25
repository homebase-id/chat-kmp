import Foundation

/// One app destination row; `id` is the KMP ShareDestination name, which is also the URL host.
struct ShareDestinationRow: Identifiable {
    let id: String
    let title: String
    let subtitle: String
    let symbol: String

    private enum Takes { case anything, files, onlyMedia }

    /// Display order, and what each app may take.
    private static let known: [(row: ShareDestinationRow, takes: Takes)] = [
        (ShareDestinationRow(id: "Moments", title: "Share as moment", subtitle: "Pick a chat to share it in", symbol: "sparkles"), .onlyMedia),
        (ShareDestinationRow(id: "Filesync", title: "Drive", subtitle: "Save to your files", symbol: "folder"), .files),
        (ShareDestinationRow(id: "Vault", title: "Vault", subtitle: "Save to your vault", symbol: "lock"), .files),
        (ShareDestinationRow(id: "Feed", title: "Feed", subtitle: "Post to your feed", symbol: "newspaper"), .anything),
        (ShareDestinationRow(id: "WebDrop", title: "New WebDrop", subtitle: "Share as a self-destructing link", symbol: "link"), .files),
    ]

    static func offered(activated: [String], hasFiles: Bool, hasOnlyMedia: Bool) -> [ShareDestinationRow] {
        known
            .filter { activated.contains($0.row.id) }
            .filter {
                switch $0.takes {
                case .anything: return true
                case .files: return hasFiles
                case .onlyMedia: return hasOnlyMedia
                }
            }
            .map { $0.row }
    }
}
