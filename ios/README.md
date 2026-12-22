# OpenSAB for iOS: discovery preview

This first SwiftUI target detects nearby advertisements for the Vehicle Information
service documented in the [upstream BLE Transport guide](https://github.com/subenoeva/OpenSAB/wiki/BLE-Transport).
It does not connect, pair, send commands, project onto the dash, or modify
firmware. No account, location permission, or network access is used by the app.

## Build

Install Xcode with the iOS SDK and XcodeGen. From `ios/`, run `xcodegen generate`
and open `OpenSAB.xcodeproj`. Select your development team for an iPhone install.
The simulator can show the UI, not validate real Bluetooth discovery.

To test, park the motorcycle, launch the app on an iPhone running iOS 18 or later,
and tap **Find nearby clusters** while your cluster advertises. Allow Bluetooth
when prompted. Check that a device appears, then verify the scan times out and
stops when the app goes into the background. This is a proposed device smoke test,
not a claimed device result.

The iOS preview is under GPL-3.0-or-later, as is OpenSAB.


In the simulator, enable **Demo mode** to display a clearly labeled fixture without using Bluetooth. The demo does not validate physical discovery.
