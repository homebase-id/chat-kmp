import Foundation

/// One app destination row; `id` is the KMP ShareDestination name, which is also the URL host.
struct ShareDestinationRow: Identifiable {
    let id: String
    let title: String
    let subtitle: String
    let symbol: String

    /// Display order, and what each app may take: files-only apps need a file in the share.
    private static let known: [(row: ShareDestinationRow, needsFiles: Bool)] = [
        (ShareDestinationRow(id: "Filesync", title: "Filesync", subtitle: "Save to your files", symbol: "folder"), true),
        (ShareDestinationRow(id: "Vault", title: "Vault", subtitle: "Save to your vault", symbol: "lock"), true),
        (ShareDestinationRow(id: "Feed", title: "Feed", subtitle: "Post to your feed", symbol: "newspaper"), false),
        (ShareDestinationRow(id: "WebDrop", title: "New WebDrop", subtitle: "Share as a self-destructing link", symbol: "link"), true),
    ]

    static func offered(activated: [String], hasFiles: Bool) -> [ShareDestinationRow] {
        known
            .filter { activated.contains($0.row.id) && (hasFiles || !$0.needsFiles) }
            .map { $0.row }
    }
}
