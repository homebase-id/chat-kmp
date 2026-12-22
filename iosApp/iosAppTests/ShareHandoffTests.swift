import XCTest

final class ShareHandoffTests: XCTestCase {

    private var suiteName: String!
    private var defaults: UserDefaults!
    private let url = URL(string: "homebase-share://send?conversationIds=a,b")!

    override func setUp() {
        super.setUp()
        suiteName = "ShareHandoffTests-\(UUID().uuidString)"
        defaults = UserDefaults(suiteName: suiteName)
    }

    override func tearDown() {
        defaults.removePersistentDomain(forName: suiteName)
        super.tearDown()
    }

    private func open(_ url: URL, succeeds: Bool) -> Bool? {
        var result: Bool?
        ShareHandoff.open(url, with: { _, done in done(succeeds) }, defaults: defaults) { result = $0 }
        return result
    }

    func testRefusedOpenIsReplayedOnceByTheApp() {
        XCTAssertEqual(open(url, succeeds: false), false)

        XCTAssertEqual(ShareHandoff.takeDeferred(from: defaults), url)
        XCTAssertNil(ShareHandoff.takeDeferred(from: defaults))
    }

    func testOpenedHandoffLeavesNothingToReplay() {
        XCTAssertEqual(open(url, succeeds: true), true)

        XCTAssertNil(ShareHandoff.takeDeferred(from: defaults))
    }

    func testANewShareDropsAnEarlierRefusedHandoff() {
        _ = open(url, succeeds: false)
        let webDrop = URL(string: "homebase-share://webdrop")!

        XCTAssertEqual(open(webDrop, succeeds: true), true)

        XCTAssertNil(ShareHandoff.takeDeferred(from: defaults))
    }
}
