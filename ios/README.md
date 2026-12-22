# OpenSAB for iOS (experimental)

This is a SwiftUI prototype for iOS 18+. It is not yet an iOS replacement for OpenSAB Android and does not project content onto a motorcycle's screen. Keep the motorcycle parked for all Bluetooth checks. The demo is simulated and is not evidence of hardware support. The first IPA was confirmed by the tester to connect and discover Vehicle Information. The second preview attempts to read only the six documented, readable characteristics of that service, displays decoded data locally, and stops on a read error. The upstream session establishes security before reading identity; a successful BLE connection alone does not establish that session. This preview does not implement or bypass application-layer security, write characteristic data, or access the firmware service.

## Xcode

On a Mac with Xcode and XcodeGen:

```sh
cd ios
xcodegen generate
open OpenSAB.xcodeproj
```

Build the OpenSAB scheme for a simulator and enable **Demo mode**. Run on a physical iPhone to exercise Core Bluetooth, with the usual Xcode signing for that device. Do not identify a paired or authenticated TFT session simply from Bluetooth connection status.

## iPhone test build

In the `fer334/OpenSAB` fork, enable GitHub Actions before pushing `ios/ipa-preview`. The workflow compiles for the simulator and iPhone separately. After packaging and validation succeed, it uploads the IPA and publishes a prerelease for the commit. Only this branch of this fork can publish. If the push was made through an integration that did not trigger Actions, check the fork's Actions settings and trigger eligibility rather than changing the default branch.

`OpenSAB-iOS-unsigned.ipa` requires signing before installation (for example, in Feather using an existing signing setup). It is not a directly installable IPA. Check for **OpenSAB** in Feather, install, launch, then test the real Bluetooth flow. Simulator builds cannot verify the Honda connection.

For local package-validator tests (no Xcode required):

```sh
cd ios
python3 -m unittest discover -s ci
# With Swift 5.9+ installed, independently test the vehicle information decoder:
swift test
```

See [the implementation and contribution plan](CONTRIBUTING-UPSTREAM.md) for feature parity, testing and what remains unverified.
