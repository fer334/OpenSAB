// SPDX-License-Identifier: GPL-3.0-or-later
import XCTest

final class OpenSABSmokeTests: XCTestCase {
    override func setUpWithError() throws {
        continueAfterFailure = false
    }

    private func openApp() -> XCUIApplication {
        let app = XCUIApplication()
        app.launch()
        XCTAssertTrue(app.navigationBars["OpenSAB"].waitForExistence(timeout: 15))
        return app
    }

    private func reveal(_ element: XCUIElement, in app: XCUIApplication) {
        for _ in 0..<8 {
            if element.exists && element.isHittable { return }
            app.swipeUp()
        }
        XCTAssertTrue(element.exists && element.isHittable)
    }

    func testDemoDoesNotRequireBluetooth() {
        let app = openApp()
        let demo = app.switches["demo-mode-toggle"]
        reveal(demo, in: app)
        demo.tap()
        let device = app.descendants(matching: .any)["demo-cluster-name"].firstMatch
        if !device.isHittable { reveal(device, in: app) }
        XCTAssertTrue(device.exists)
        XCTAssertFalse(app.buttons["Disconnect TFT"].exists)
    }

    func testNavigationAndRideLogOpenWithoutAutomaticPermission() {
        let app = openApp()
        let navigation = app.descendants(matching: .any)["feature-navigation"].firstMatch
        reveal(navigation, in: app)
        navigation.tap()
        XCTAssertTrue(app.navigationBars["Navigation"].waitForExistence(timeout: 10))
        app.navigationBars.buttons.firstMatch.tap()
        XCTAssertTrue(app.navigationBars["OpenSAB"].waitForExistence(timeout: 10))
        let rides = app.descendants(matching: .any)["feature-rides"].firstMatch
        reveal(rides, in: app)
        rides.tap()
        XCTAssertTrue(app.navigationBars["Rides"].waitForExistence(timeout: 10))
    }
}
