import XCTest
import UniformTypeIdentifiers

final class SharedContentSaverTests: XCTestCase {

    private final class StubExtensionContext: NSExtensionContext {
        private let items: [NSExtensionItem]

        init(_ items: [NSExtensionItem]) {
            self.items = items
            super.init()
        }

        override var inputItems: [Any] { items }
    }

    private var containerURL: URL!
    private var filesDir: URL!
    private var descriptorURL: URL!
    private var tempDir: URL!
    private var preexistingFiles: Set<String> = []
    private var preexistingDescriptor: Data?
    private var lockedDirs: [URL] = []

    /// `save()` completes on `group.notify(queue: .main)`, and the test host is the whole app —
    /// its Kotlin/Native startup owns the main queue for >10s, so whichever test the runner
    /// happens to put first pays for the launch.
    private let saveTimeout: TimeInterval = 90

    private let vcardBytes = Data("BEGIN:VCARD\nVERSION:3.0\nFN:Ada Vance\nEND:VCARD\n".utf8)
    private let movieBytes = Data([0x00, 0x00, 0x00, 0x18, 0x66, 0x74, 0x79, 0x70, 0x6D, 0x70, 0x34, 0x32])
    private let pngBytes = Data([0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0x00, 0x00, 0x00, 0x0D])
    private let opaqueBytes = Data([0x7F, 0x21, 0x03, 0xEE, 0x00, 0x91, 0xAB, 0x5C])

    override func setUpWithError() throws {
        try super.setUpWithError()

        containerURL = try XCTUnwrap(
            FileManager.default.containerURL(
                forSecurityApplicationGroupIdentifier: SharedContentSaver.appGroupId
            ),
            "host app must carry the \(SharedContentSaver.appGroupId) App Group entitlement"
        )
        filesDir = containerURL.appendingPathComponent(SharedContentSaver.sharedFilesDir)
        descriptorURL = containerURL.appendingPathComponent(SharedContentSaver.sharedContentFile)

        preexistingFiles = Set((try? FileManager.default.contentsOfDirectory(atPath: filesDir.path)) ?? [])
        preexistingDescriptor = try? Data(contentsOf: descriptorURL)

        tempDir = URL(fileURLWithPath: NSTemporaryDirectory())
            .appendingPathComponent("shared_content_saver_\(UUID().uuidString)")
        try FileManager.default.createDirectory(at: tempDir, withIntermediateDirectories: true)
    }

    override func tearDownWithError() throws {
        let current = (try? FileManager.default.contentsOfDirectory(atPath: filesDir.path)) ?? []
        for name in current where !preexistingFiles.contains(name) {
            try? FileManager.default.removeItem(at: filesDir.appendingPathComponent(name))
        }
        if let preexistingDescriptor {
            try preexistingDescriptor.write(to: descriptorURL)
        } else {
            try? FileManager.default.removeItem(at: descriptorURL)
        }
        for url in lockedDirs {
            try? FileManager.default.setAttributes(
                [.posixPermissions: 0o700], ofItemAtPath: url.path
            )
        }
        lockedDirs = []
        try? FileManager.default.removeItem(at: tempDir)

        try super.tearDownWithError()
    }

    // MARK: - Data-vended attachments

    func testMovieVendedAsDataIsSaved() throws {
        let descriptor = try save([dataProvider(movieBytes, .mpeg4Movie)])

        XCTAssertEqual(descriptor.contentType, "VIDEO")
        XCTAssertEqual(descriptor.mimeTypes, ["video/mp4"])
        let name = try XCTUnwrap(descriptor.fileNames.first)
        XCTAssertEqual(descriptor.fileNames.count, 1)
        XCTAssertTrue(name.hasPrefix("share_"))
        XCTAssertTrue(name.hasSuffix(".mp4"))
        XCTAssertEqual(try writtenBytes(descriptor), movieBytes)
    }

    func testMovieVendedAsDataFallsBackToMovWhenTypeOffersNoExtension() throws {
        XCTAssertNil(UTType.movie.preferredFilenameExtension)

        let descriptor = try save([dataProvider(movieBytes, .movie)])

        XCTAssertEqual(descriptor.contentType, "VIDEO")
        XCTAssertEqual(descriptor.mimeTypes, ["video/quicktime"])
        XCTAssertTrue(try XCTUnwrap(descriptor.fileNames.first).hasSuffix(".mov"))
        XCTAssertEqual(try writtenBytes(descriptor), movieBytes)
    }

    func testGenericFileVendedAsDataIsSaved() throws {
        let descriptor = try save([dataProvider(vcardBytes, .vCard)])

        XCTAssertEqual(descriptor.contentType, "FILE")
        XCTAssertEqual(descriptor.mimeTypes, ["text/vcard"])
        XCTAssertEqual(descriptor.fileNames.count, 1)
        XCTAssertTrue(try XCTUnwrap(descriptor.fileNames.first).hasSuffix(".vcf"))
        XCTAssertEqual(try writtenBytes(descriptor), vcardBytes)
    }

    func testGenericFileVendedAsDataFallsBackToDatWhenTypeOffersNoExtension() throws {
        XCTAssertNil(UTType.data.preferredFilenameExtension)

        let descriptor = try save([dataProvider(opaqueBytes, .data)])

        XCTAssertEqual(descriptor.contentType, "FILE")
        XCTAssertEqual(descriptor.mimeTypes, ["application/octet-stream"])
        XCTAssertTrue(try XCTUnwrap(descriptor.fileNames.first).hasSuffix(".dat"))
        XCTAssertEqual(try writtenBytes(descriptor), opaqueBytes)
    }

    func testTextAlongsideDataFileKeepsBoth() throws {
        let descriptor = try save([dataProvider(vcardBytes, .vCard)], text: "look at this")

        XCTAssertEqual(descriptor.contentType, "MIXED")
        XCTAssertEqual(descriptor.text, "look at this")
        XCTAssertEqual(descriptor.fileNames.count, 1)
        XCTAssertEqual(descriptor.mimeTypes, ["text/vcard"])
    }

    // MARK: - Extension derivation

    func testSuggestedNameExtensionWinsOverRegisteredType() throws {
        let descriptor = try save([dataProvider(vcardBytes, .vCard, suggestedName: "report.pdf")])

        XCTAssertEqual(descriptor.mimeTypes, ["application/pdf"])
        XCTAssertTrue(try XCTUnwrap(descriptor.fileNames.first).hasSuffix(".pdf"))
    }

    func testRegisteredTypeSuppliesExtensionWhenSuggestedNameHasNone() throws {
        let descriptor = try save([dataProvider(vcardBytes, .vCard, suggestedName: "Ada Vance")])

        XCTAssertEqual(descriptor.mimeTypes, ["text/vcard"])
        XCTAssertTrue(try XCTUnwrap(descriptor.fileNames.first).hasSuffix(".vcf"))
    }

    func testSuggestedNameCannotEscapeTheSharedFilesDirectory() throws {
        let descriptor = try save([
            dataProvider(vcardBytes, .vCard, suggestedName: "../../../../escaped.vcf")
        ])

        let name = try XCTUnwrap(descriptor.fileNames.first)
        XCTAssertFalse(name.contains("/"))
        XCTAssertFalse(name.contains(".."))
        XCTAssertTrue(name.hasPrefix("share_"))
        XCTAssertTrue(name.hasSuffix(".vcf"))

        let written = filesDir.appendingPathComponent(name).standardizedFileURL
        XCTAssertEqual(written.deletingLastPathComponent().path, filesDir.standardizedFileURL.path)
        XCTAssertTrue(FileManager.default.fileExists(atPath: written.path))
        XCTAssertFalse(
            FileManager.default.fileExists(
                atPath: containerURL.appendingPathComponent("escaped.vcf").path
            )
        )
    }

    func testSuggestedNameIsRecordedButNeverBecomesThePath() throws {
        let descriptor = try save([dataProvider(vcardBytes, .vCard, suggestedName: "../../x.vcf")])

        let name = try XCTUnwrap(descriptor.fileNames.first)
        XCTAssertTrue(name.hasPrefix("share_"))
        XCTAssertFalse(name.contains("/"))
        XCTAssertEqual(descriptor.originalNames, ["../../x.vcf"], "recorded as given; the app cleans it")
        XCTAssertTrue(FileManager.default.fileExists(atPath: filesDir.appendingPathComponent(name).path))
    }

    func testSuggestedNameWithoutExtensionIsRecordedAsGiven() throws {
        let descriptor = try save([dataProvider(vcardBytes, .vCard, suggestedName: "St. John")])

        XCTAssertEqual(descriptor.originalNames, ["St. John"], "the app adds the staged extension")
    }

    func testDataWithoutSuggestedNameHasNoOriginalName() throws {
        let descriptor = try save([dataProvider(vcardBytes, .vCard)])

        XCTAssertEqual(descriptor.originalNames, [nil])
    }

    func testFileURLIsRecordedUnderItsOwnName() throws {
        let source = try tempFile("Q3 report.pdf", opaqueBytes)
        let descriptor = try save([urlProvider(source, .fileURL)])

        XCTAssertTrue(try XCTUnwrap(descriptor.fileNames.first).hasPrefix("share_"))
        XCTAssertEqual(descriptor.originalNames, ["Q3 report.pdf"])
    }

    func testManyFilesSharedAtOnceAllArriveInShareOrderWithTheirNames() throws {
        let count = 60
        let bytes = (0..<count).map { Data("file \($0)\n".utf8) }
        let names = (0..<count).map { "file \($0).vcf" }
        let providers = try (0..<count).map { i in
            i.isMultiple(of: 2)
                ? dataProvider(bytes[i], .vCard, suggestedName: names[i])
                : urlProvider(try tempFile(names[i], bytes[i]), .vCard)
        }

        let descriptor = try save(providers)

        XCTAssertEqual(descriptor.originalNames, names)
        XCTAssertEqual(descriptor.mimeTypes, Array(repeating: "text/vcard", count: count))
        XCTAssertEqual(Set(descriptor.fileNames).count, count, "two files were staged under one name")
        for (i, name) in descriptor.fileNames.enumerated() {
            XCTAssertEqual(try Data(contentsOf: filesDir.appendingPathComponent(name)), bytes[i], name)
        }
    }

    // MARK: - URL-vended attachments

    func testMovieVendedAsURLIsCopied() throws {
        let source = try tempFile("clip.mp4", movieBytes)
        let descriptor = try save([urlProvider(source, .mpeg4Movie)])

        XCTAssertEqual(descriptor.contentType, "VIDEO")
        XCTAssertEqual(descriptor.mimeTypes, ["video/mp4"])
        XCTAssertTrue(try XCTUnwrap(descriptor.fileNames.first).hasSuffix(".mp4"))
        XCTAssertEqual(try writtenBytes(descriptor), movieBytes)
    }

    func testGenericFileVendedAsURLIsCopied() throws {
        let source = try tempFile("contact.vcf", vcardBytes)
        let descriptor = try save([urlProvider(source, .vCard)])

        XCTAssertEqual(descriptor.contentType, "FILE")
        XCTAssertEqual(descriptor.mimeTypes, ["text/vcard"])
        XCTAssertTrue(try XCTUnwrap(descriptor.fileNames.first).hasSuffix(".vcf"))
        XCTAssertEqual(try writtenBytes(descriptor), vcardBytes)
    }

    func testImageVendedAsURLIsCopied() throws {
        let source = try tempFile("photo.png", pngBytes)
        let descriptor = try save([urlProvider(source, .png)])

        XCTAssertEqual(descriptor.contentType, "IMAGE")
        XCTAssertEqual(descriptor.mimeTypes, ["image/png"])
        XCTAssertTrue(try XCTUnwrap(descriptor.fileNames.first).hasSuffix(".png"))
        XCTAssertEqual(try writtenBytes(descriptor), pngBytes)
    }

    func testImageVendedAsDataIsSniffedFromMagicBytes() throws {
        let descriptor = try save([dataProvider(pngBytes, .png)])

        XCTAssertEqual(descriptor.contentType, "IMAGE")
        XCTAssertEqual(descriptor.mimeTypes, ["image/png"])
        XCTAssertTrue(try XCTUnwrap(descriptor.fileNames.first).hasSuffix(".png"))
        XCTAssertEqual(try writtenBytes(descriptor), pngBytes)
    }

    func testEveryPickedConversationIsRecordedAsATarget() throws {
        let descriptor = try save([], text: "hi", conversationIds: ["a", "b"])

        XCTAssertEqual(descriptor.targetConversationIds, ["a", "b"])
        XCTAssertEqual(descriptor.targetConversationId, "a")
    }

    func testDestinationIsWrittenForTheApp() throws {
        let descriptor = try save([dataProvider(vcardBytes, .vCard)], conversationIds: [], destination: "Vault")

        XCTAssertEqual(descriptor.destination, "Vault")
    }

    func testDestinationDefaultsToChat() throws {
        XCTAssertEqual(try save([], text: "hi").destination, "Chat")
    }

    func testRowsAreOnlyThoseActivated() {
        let rows = ShareDestinationRow.offered(activated: ["Vault", "Feed"], hasFiles: true)
        XCTAssertEqual(rows.map { $0.id }, ["Vault", "Feed"])
        XCTAssertEqual(ShareDestinationRow.offered(activated: [], hasFiles: true).count, 0)
    }

    func testAVCardCountsAsAFileForTheFileApps() {
        let item = NSExtensionItem()
        item.attachments = [dataProvider(vcardBytes, .vCard)]
        XCTAssertTrue(SharedContentSaver.hasFiles(in: StubExtensionContext([item])))
    }

    func testPlainTextIsNotAFile() {
        let item = NSExtensionItem()
        item.attachments = [NSItemProvider(item: "hi" as NSString, typeIdentifier: UTType.plainText.identifier)]
        XCTAssertFalse(SharedContentSaver.hasFiles(in: StubExtensionContext([item])))
    }

    func testMomentsAreOfferedOnlyWhenEveryFileIsAnImageOrVideo() {
        func context(_ providers: [NSItemProvider]) -> NSExtensionContext {
            let item = NSExtensionItem()
            item.attachments = providers
            return StubExtensionContext([item])
        }
        let image = dataProvider(pngBytes, .png)
        let movie = dataProvider(movieBytes, .mpeg4Movie)
        let pdf = dataProvider(opaqueBytes, .pdf)
        let text = NSItemProvider(item: "hi" as NSString, typeIdentifier: UTType.plainText.identifier)

        XCTAssertTrue(SharedContentSaver.hasOnlyMedia(in: context([image, movie, text])))
        XCTAssertFalse(SharedContentSaver.hasOnlyMedia(in: context([image, pdf])))
        XCTAssertFalse(SharedContentSaver.hasOnlyMedia(in: context([pdf])))
        XCTAssertFalse(SharedContentSaver.hasOnlyMedia(in: context([text])))

        let link = NSItemProvider(item: URL(string: "https://example.com")! as NSURL, typeIdentifier: UTType.url.identifier)
        XCTAssertTrue(SharedContentSaver.hasOnlyMedia(in: context([image, link])))
        // save() stages a provider that is also a web URL as the link, so it brings no media.
        let linkedImage = NSItemProvider(item: URL(string: "https://example.com/a.png")! as NSURL, typeIdentifier: UTType.url.identifier)
        linkedImage.registerDataRepresentation(forTypeIdentifier: UTType.png.identifier, visibility: .all) { completion in
            completion(self.pngBytes, nil)
            return nil
        }
        XCTAssertFalse(SharedContentSaver.hasOnlyMedia(in: context([linkedImage])))
    }

    func testFileOnlyAppsAreHiddenWhenTheShareHasNoFile() {
        let rows = ShareDestinationRow.offered(
            activated: ["Filesync", "Vault", "Feed", "WebDrop"], hasFiles: false
        )
        XCTAssertEqual(rows.map { $0.id }, ["Feed"])
    }

    // MARK: - Write failures (#1309)

    func testStagedShareLandsInTheInjectedContainer() throws {
        let container = try injectedContainer()

        XCTAssertTrue(try saveInto(container, [dataProvider(pngBytes, .png)]))

        let descriptor = try decodeDescriptor(in: container)
        XCTAssertEqual(descriptor.contentType, "IMAGE")
        XCTAssertEqual(descriptor.mimeTypes, ["image/png"])
        let name = try XCTUnwrap(descriptor.fileNames.first)
        XCTAssertEqual(try Data(contentsOf: filesDir(in: container).appendingPathComponent(name)), pngBytes)
    }

    func testDescriptorWriteFailureIsReportedAsFailure() throws {
        let container = try injectedContainer()
        try makeReadOnly(container)

        XCTAssertFalse(
            try saveInto(container, [dataProvider(vcardBytes, .vCard)], text: "look at this"),
            "a descriptor that never reached disk must not be reported as a saved share"
        )
        XCTAssertFalse(
            FileManager.default.fileExists(
                atPath: container.appendingPathComponent(SharedContentSaver.sharedContentFile).path
            )
        )
    }

    func testFailedImageDataWriteIsNotClaimedInTheDescriptor() throws {
        let container = try injectedContainer()
        try makeReadOnly(filesDir(in: container))

        XCTAssertTrue(try saveInto(container, [dataProvider(pngBytes, .png)], text: "look at this"))

        let descriptor = try decodeDescriptor(in: container)
        XCTAssertEqual(descriptor.fileNames, [], "the descriptor names a file that was never written")
        XCTAssertEqual(descriptor.mimeTypes, [])
        XCTAssertEqual(descriptor.contentType, "TEXT")
        XCTAssertEqual(descriptor.text, "look at this")
        XCTAssertEqual(
            try FileManager.default.contentsOfDirectory(atPath: filesDir(in: container).path), []
        )
    }

    // MARK: - Helpers

    private func save(
        _ providers: [NSItemProvider],
        text: String? = nil,
        conversationIds: [String] = ["conversation-under-test"],
        destination: String = "Chat",
        file: StaticString = #filePath,
        line: UInt = #line
    ) throws -> SharedContentSaver.ContentDescriptor {
        let item = NSExtensionItem()
        item.attachments = providers
        if let text {
            item.attributedContentText = NSAttributedString(string: text)
        }

        var saved = false
        let finished = expectation(description: "SharedContentSaver.save")
        SharedContentSaver.save(
            extensionContext: StubExtensionContext([item]),
            conversationIds: conversationIds,
            destination: destination
        ) { success in
            saved = success
            finished.fulfill()
        }
        wait(for: [finished], timeout: saveTimeout)
        XCTAssertTrue(saved, "save() reported failure", file: file, line: line)

        return try JSONDecoder().decode(
            SharedContentSaver.ContentDescriptor.self,
            from: Data(contentsOf: descriptorURL)
        )
    }

    private func writtenBytes(_ descriptor: SharedContentSaver.ContentDescriptor) throws -> Data {
        let name = try XCTUnwrap(descriptor.fileNames.first)
        return try Data(contentsOf: filesDir.appendingPathComponent(name))
    }

    private func dataProvider(
        _ bytes: Data,
        _ type: UTType,
        suggestedName: String? = nil
    ) -> NSItemProvider {
        let provider = NSItemProvider(item: bytes as NSData, typeIdentifier: type.identifier)
        provider.suggestedName = suggestedName
        return provider
    }

    private func urlProvider(_ url: URL, _ type: UTType) -> NSItemProvider {
        NSItemProvider(item: url as NSURL, typeIdentifier: type.identifier)
    }

    private func tempFile(_ name: String, _ bytes: Data) throws -> URL {
        let url = tempDir.appendingPathComponent(name)
        try bytes.write(to: url)
        return url
    }

    private func filesDir(in container: URL) -> URL {
        container.appendingPathComponent(SharedContentSaver.sharedFilesDir)
    }

    private func injectedContainer() throws -> URL {
        let container = tempDir.appendingPathComponent("container_\(UUID().uuidString)")
        try FileManager.default.createDirectory(
            at: filesDir(in: container), withIntermediateDirectories: true
        )
        return container
    }

    private func makeReadOnly(
        _ url: URL,
        file: StaticString = #filePath,
        line: UInt = #line
    ) throws {
        try FileManager.default.setAttributes([.posixPermissions: 0o500], ofItemAtPath: url.path)
        lockedDirs.append(url)

        let probe = url.appendingPathComponent("probe_\(UUID().uuidString)")
        let wrote = (try? Data([0x00]).write(to: probe)) != nil
        try? FileManager.default.removeItem(at: probe)
        XCTAssertFalse(
            wrote,
            "\(url.lastPathComponent) is still writable — the injected failure never happened",
            file: file,
            line: line
        )
    }

    private func saveInto(
        _ container: URL,
        _ providers: [NSItemProvider],
        text: String? = nil
    ) throws -> Bool {
        let item = NSExtensionItem()
        item.attachments = providers
        if let text {
            item.attributedContentText = NSAttributedString(string: text)
        }

        var saved: Bool?
        let finished = expectation(description: "SharedContentSaver.save")
        SharedContentSaver.save(
            extensionContext: StubExtensionContext([item]),
            conversationIds: ["conversation-under-test"],
            containerURL: container
        ) { success in
            saved = success
            finished.fulfill()
        }
        wait(for: [finished], timeout: saveTimeout)
        return try XCTUnwrap(saved)
    }

    private func decodeDescriptor(in container: URL) throws -> SharedContentSaver.ContentDescriptor {
        try JSONDecoder().decode(
            SharedContentSaver.ContentDescriptor.self,
            from: Data(contentsOf: container.appendingPathComponent(SharedContentSaver.sharedContentFile))
        )
    }
}
