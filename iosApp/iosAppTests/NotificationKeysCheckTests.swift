import XCTest
@testable import ComposeApp

/// Signs the app out, so run it only on a simulator without a signed-in account.
final class NotificationKeysCheckTests: XCTestCase {
    func testTheExtensionGetsAPrivateChatDrivesKeysUntilSignOut() {
        let done = expectation(description: "notification key checks finished")
        var report: CheckReport?
        NotificationKeysChecks.shared.runChecks { report = $0; done.fulfill() }
        wait(for: [done], timeout: 60)
        let failures = report?.failures ?? ["no report"]
        XCTAssertTrue(failures.isEmpty, failures.joined(separator: "\n"))
    }
}
