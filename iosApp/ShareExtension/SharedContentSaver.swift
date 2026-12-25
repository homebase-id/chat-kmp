import AVFoundation
import Foundation
import UniformTypeIdentifiers
import os

/// Saves shared content from the extension context into the App Group container
/// for the main app to pick up and send.
struct SharedContentSaver {

    static let appGroupId = Bundle.main.infoDictionary?["AppGroupIdentifier"] as? String ?? "group.id.homebase.feed"
    static let sharedContentFile = "shared_content.json"
    static let sharedFilesDir = "shared_files"

    /// Placeholder `targetConversationId` for every share without a chat target (the app
    /// destinations): the field is non-optional, and `destination` says where the share goes.
    static let noConversationTargetId = "__moment__"

    /// Synchronously reports whether the share carries a file, not just text or a link.
    /// Gates the destinations that store files (Filesync, Vault, WebDrop).
    static func hasFiles(in extensionContext: NSExtensionContext) -> Bool {
        anyAttachment(in: extensionContext, where: isFile)
    }

    /// Gates "Share as moment": a moment takes only photos and videos.
    static func hasOnlyMedia(in extensionContext: NSExtensionContext) -> Bool {
        hasFiles(in: extensionContext)
            && !anyAttachment(in: extensionContext) { isFile($0) && !fitsMoment($0) }
    }

    // The app refuses videos AVFoundation can't open (MKV, WebM) and files staged without a photo or video MIME type.
    private static func fitsMoment(_ provider: NSItemProvider) -> Bool {
        let media = provider.registeredTypeIdentifiers
            .compactMap { UTType($0) }
            .filter { $0.conforms(to: .image) || $0.conforms(to: .movie) }
        return !media.isEmpty && media.allSatisfy { type in
            guard type.preferredFilenameExtension != nil else { return true }
            guard let mimeType = type.preferredMIMEType else { return false }
            return mimeType.hasPrefix("image/") || AVURLAsset.isPlayableExtendedMIMEType(mimeType)
        }
    }

    // Same branch order as save(), so a row shows exactly when save() would stage a file.
    private static func isFile(_ provider: NSItemProvider) -> Bool {
        if provider.conforms(to: .url) { return provider.conforms(to: .fileURL) }
        if provider.conforms(to: .plainText) { return false }
        return provider.conforms(to: .image) || provider.conforms(to: .movie) || provider.conforms(to: .data)
    }

    private static func anyAttachment(
        in extensionContext: NSExtensionContext,
        where matches: (NSItemProvider) -> Bool
    ) -> Bool {
        let items = extensionContext.inputItems as? [NSExtensionItem] ?? []
        return items.contains { ($0.attachments ?? []).contains(where: matches) }
    }

    /// Content descriptor mirroring KMP SharedContentDescriptor.
    struct ContentDescriptor: Codable {
        let contentType: String
        let text: String?
        let url: String?
        let fileNames: [String]
        let mimeTypes: [String]
        /// Uncleaned: the app runs safeFileName on it.
        let originalNames: [String?]
        let targetConversationId: String
        let targetConversationIds: [String]
        let destination: String
    }

    /// Tests pass `containerURL` to redirect the writes into a directory they can make unwritable.
    static func save(
        extensionContext: NSExtensionContext,
        conversationIds: [String],
        destination: String = "Chat",
        containerURL: URL? = nil,
        completion: @escaping (Bool) -> Void
    ) {
        guard let containerURL = containerURL ?? FileManager.default
            .containerURL(forSecurityApplicationGroupIdentifier: appGroupId)
        else {
            completion(false)
            return
        }

        let filesDir = containerURL.appendingPathComponent(sharedFilesDir)
        try? FileManager.default.createDirectory(at: filesDir, withIntermediateDirectories: true)

        guard let inputItems = extensionContext.inputItems as? [NSExtensionItem] else {
            completion(false)
            return
        }

        // The load completions run concurrently on arbitrary queues.
        let lock = NSLock()
        var text: String?
        var url: String?
        var slots: [CopyResult?] = []
        let group = DispatchGroup()

        for item in inputItems {
            // Check for text in attributedContentText
            if let attributedText = item.attributedContentText?.string, !attributedText.isEmpty {
                lock.withLock { text = attributedText }
            }

            guard let attachments = item.attachments else { continue }

            for provider in attachments {
                let slot = lock.withLock {
                    slots.append(nil)
                    return slots.count - 1
                }
                func stage(_ result: CopyResult?) {
                    lock.withLock { slots[slot] = result }
                }

                // Handle URLs
                if provider.hasItemConformingToTypeIdentifier(UTType.url.identifier) {
                    group.enter()
                    provider.loadItem(forTypeIdentifier: UTType.url.identifier, options: nil) { item, _ in
                        if let shareURL = item as? URL {
                            if shareURL.isFileURL {
                                // File URL — copy the file
                                stage(copyFile(from: shareURL, of: provider, to: filesDir))
                            } else {
                                lock.withLock { url = shareURL.absoluteString }
                            }
                        }
                        group.leave()
                    }
                    continue
                }

                // Handle text
                if provider.hasItemConformingToTypeIdentifier(UTType.plainText.identifier) {
                    group.enter()
                    provider.loadItem(forTypeIdentifier: UTType.plainText.identifier, options: nil) { item, _ in
                        // A blank vend must not overwrite a real `text`, nor stand in as one:
                        // a blank-but-non-nil text shadows `url` on the Kotlin side and sends an
                        // empty message. Mirrors the attributedContentText guard above (#1097).
                        if let string = item as? String, !string.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                            lock.withLock { text = string }
                        }
                        group.leave()
                    }
                    continue
                }

                // Handle images
                if provider.hasItemConformingToTypeIdentifier(UTType.image.identifier) {
                    group.enter()
                    provider.loadItem(forTypeIdentifier: UTType.image.identifier, options: nil) { item, _ in
                        if let imageURL = item as? URL {
                            stage(copyFile(from: imageURL, of: provider, to: filesDir))
                        } else if let imageData = item as? Data {
                            // Sniff the real type from the bytes — never blanket-label as JPEG
                            // (a shared PNG with alpha must keep image/png, etc.). #854.
                            let ext = imageExtensionForData(imageData)
                            let name = stagedName(ext)
                            let destURL = filesDir.appendingPathComponent(name)
                            do {
                                try imageData.write(to: destURL)
                                stage(CopyResult(
                                    name: name,
                                    mimeType: mimeTypeForExtension(ext),
                                    originalName: originalName(of: provider, url: nil)
                                ))
                            } catch {
                                os_log("Share extension: dropping image %{public}@, write failed: %{public}@",
                                       name, error.localizedDescription)
                            }
                        }
                        group.leave()
                    }
                    continue
                }

                // Handle videos
                if provider.hasItemConformingToTypeIdentifier(UTType.movie.identifier) {
                    group.enter()
                    provider.loadItem(forTypeIdentifier: UTType.movie.identifier, options: nil) { item, _ in
                        if let videoURL = item as? URL {
                            stage(copyFile(from: videoURL, of: provider, to: filesDir))
                        } else if let videoData = item as? Data {
                            stage(writeData(
                                videoData,
                                from: provider,
                                conformingTo: .movie,
                                fallbackExtension: "mov",
                                to: filesDir
                            ))
                        }
                        group.leave()
                    }
                    continue
                }

                // Handle generic files (data)
                if provider.hasItemConformingToTypeIdentifier(UTType.data.identifier) {
                    group.enter()
                    provider.loadItem(forTypeIdentifier: UTType.data.identifier, options: nil) { item, _ in
                        if let fileURL = item as? URL {
                            stage(copyFile(from: fileURL, of: provider, to: filesDir))
                        } else if let fileData = item as? Data {
                            stage(writeData(
                                fileData,
                                from: provider,
                                conformingTo: .data,
                                fallbackExtension: "dat",
                                to: filesDir
                            ))
                        }
                        group.leave()
                    }
                    continue
                }
            }
        }

        group.notify(queue: .main) {
            let staged = slots.compactMap { $0 }
            let fileNames = staged.map { $0.name }
            let mimeTypes = staged.map { $0.mimeType }
            // Determine content type
            let contentType: String
            if !fileNames.isEmpty && (text != nil || url != nil) {
                contentType = "MIXED"
            } else if !fileNames.isEmpty {
                let hasImage = mimeTypes.contains { $0.hasPrefix("image/") }
                let hasVideo = mimeTypes.contains { $0.hasPrefix("video/") }
                if hasImage && !hasVideo { contentType = "IMAGE" }
                else if hasVideo && !hasImage { contentType = "VIDEO" }
                else { contentType = "FILE" }
            } else if url != nil {
                contentType = "URL"
            } else {
                contentType = "TEXT"
            }

            let descriptor = ContentDescriptor(
                contentType: contentType,
                text: text,
                url: url,
                fileNames: fileNames,
                mimeTypes: mimeTypes,
                originalNames: staged.map { $0.originalName },
                targetConversationId: conversationIds.first ?? noConversationTargetId,
                targetConversationIds: conversationIds,
                destination: destination
            )

            let descriptorURL = containerURL.appendingPathComponent(sharedContentFile)
            do {
                let jsonData = try JSONEncoder().encode(descriptor)
                try jsonData.write(to: descriptorURL)
                completion(true)
            } catch {
                os_log("Share extension: descriptor write to %{public}@ failed (%d file(s) staged), reporting failure: %{public}@",
                       descriptorURL.path, fileNames.count, error.localizedDescription)
                completion(false)
            }
        }
    }

    // MARK: - File Helpers

    private struct CopyResult {
        let name: String
        let mimeType: String
        let originalName: String?
    }

    private static func copyFile(from sourceURL: URL, of provider: NSItemProvider, to directory: URL) -> CopyResult? {
        let ext = sourceURL.pathExtension
        let name = stagedName(ext)
        let destURL = directory.appendingPathComponent(name)

        do {
            try FileManager.default.copyItem(at: sourceURL, to: destURL)

            let mimeType = mimeTypeForExtension(ext)
            return CopyResult(
                name: name,
                mimeType: mimeType,
                originalName: originalName(of: provider, url: sourceURL)
            )
        } catch {
            return nil
        }
    }

    private static func writeData(
        _ data: Data,
        from provider: NSItemProvider,
        conformingTo type: UTType,
        fallbackExtension: String,
        to directory: URL
    ) -> CopyResult? {
        let ext = dataExtension(for: provider, conformingTo: type, fallback: fallbackExtension)
        let name = stagedName(ext)
        let destURL = directory.appendingPathComponent(name)

        do {
            try data.write(to: destURL)
            return CopyResult(
                name: name,
                mimeType: mimeTypeForExtension(ext),
                originalName: originalName(of: provider, url: nil)
            )
        } catch {
            return nil
        }
    }

    // Unique per file: a share's files are staged concurrently, often within the same millisecond.
    private static func stagedName(_ ext: String) -> String {
        "share_\(UUID().uuidString).\(ext)"
    }

    private static func originalName(of provider: NSItemProvider, url: URL?) -> String? {
        guard let name = provider.suggestedName ?? url?.lastPathComponent, !name.isEmpty else { return nil }
        return name
    }

    /// Only the extension is taken from `suggestedName`: it is cross-process input and must
    /// never become a path component of its own.
    private static func dataExtension(
        for provider: NSItemProvider,
        conformingTo type: UTType,
        fallback: String
    ) -> String {
        if let suggested = provider.suggestedName {
            let ext = (suggested as NSString).pathExtension
            if !ext.isEmpty { return ext }
        }
        for identifier in provider.registeredTypeIdentifiers {
            guard let registered = UTType(identifier),
                  registered.conforms(to: type),
                  let ext = registered.preferredFilenameExtension
            else { continue }
            return ext
        }
        return fallback
    }

    private static func mimeTypeForExtension(_ ext: String) -> String {
        if let utType = UTType(filenameExtension: ext) {
            return utType.preferredMIMEType ?? "application/octet-stream"
        }
        return "application/octet-stream"
    }

    /// Sniff an image file extension from magic bytes. Shared image `Data` carries no
    /// extension or reliable MIME, so we read the signature rather than assume JPEG (#854).
    private static func imageExtensionForData(_ data: Data) -> String {
        let b = [UInt8](data.prefix(16))
        func match(_ sig: [UInt8], at offset: Int = 0) -> Bool {
            guard b.count >= offset + sig.count else { return false }
            for (i, v) in sig.enumerated() where b[offset + i] != v { return false }
            return true
        }
        if match([0x89, 0x50, 0x4E, 0x47]) { return "png" }                       // PNG
        if match([0x47, 0x49, 0x46, 0x38]) { return "gif" }                       // GIF8
        if match([0x52, 0x49, 0x46, 0x46]) && match([0x57, 0x45, 0x42, 0x50], at: 8) { return "webp" } // RIFF…WEBP
        if match([0x66, 0x74, 0x79, 0x70], at: 4) { return "heic" }               // ftyp (HEIF/HEIC family)
        return "jpg"                                                              // FFD8 JPEG / default
    }
}

private extension NSItemProvider {
    func conforms(to type: UTType) -> Bool {
        hasItemConformingToTypeIdentifier(type.identifier)
    }
}
