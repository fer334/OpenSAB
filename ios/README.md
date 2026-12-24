# OpenSAB for iOS (experimental, iOS 18+)

SwiftUI companion port in the fer334 fork. Reference Android source: `5bba87a3b2b4d8e6f153a059d7d2754bfe5ec83a`. Android source files and release workflows remain unchanged. The original maintainer has not endorsed this port.

**Not a safety or emergency system.** Park before configuring or testing. The prior 0.1 IPA was confirmed by the tester to connect and discover Vehicle Information. The 0.2 IPA compiled and added six identity fields; physical values were not reported. The 0.3 migration adds the documented SAB session exchange (explicit authorization only), assignment, confirmed handover and text cards. No firmware service, native-gauge/control commands, unknown commands, security bypass, or blind projection. This is not confirmation the board accepts those frames. If it rejects a request, never assume support or manually force it.

## Feature parity and boundaries

| Android feature | iOS implementation / status |
| --- | --- |
| Bluetooth and vehicle identity | First preview's discovery confirmed on physical hardware; six documented read-only fields, 0.2 built, read values still unverified. |
| SAB session | Open-source Android exchange port, new key generated or locally stored authenticated key reused. Explicit opt-in, legacy wire crypto only, key in device-only Keychain. No pairing reset, recovery guesses, authentication bypass or hardcoded secret. Apple crypto fixture checks in CI; actual physical acceptance pending. |
| TFT/handlebar / mirror | 27 documented assignment records, each must receive matching accepted result. Wait for both the receipt and explicit SAB_MODE grant before writing supported Mystery Box cards. Display capability required. Test card, phone mirror of accepted text, button events, music, route and weather cards. No blind handover, arbitrary control writes, native gauge modification or firmware update. Color/segment LCD parity, distinct icons and complete menu layout unverified. |
| Navigation | MapKit driving route preview and Apple Maps live-guidance handoff. Optional experimental own-app progression using route geometry, current and next step only, stops giving instruction when GPS uncertain/off-route. TFT text after granted mode; no access to turn feeds of another app. No automatic reroute or validated navigation accuracy. |
| Music | Authorized Apple Music playback and system volume view; TFT current track/artist and previous, next, select/play-pause from handlebar while linked and granted. Spotify/Tidal/YouTube Music universal metadata/controls not exposed by public iOS API; not claimed. |
| Calls/messages | Contact picker, dialer confirmation, system Messages composer, optional location link and quick reply share. Incoming calls, cross-app notifications/contents, automatic replies and universal answering from handlebar not available through this path. |
| Ride log | Manual or opt-in auto-start on authenticated session; local storage only, checkpointing, screen-lock background location while recording, duration, distance, estimated elevation, km splits, satellite/terrain map, replay marker, elevation chart, privacy zones per export plus endpoint trim, GPX/GeoJSON/CSV, postcard. Full Android lean-angle/curve metrics, true cinematic 3D replay, saved named zones not yet ported. Export can reveal other sensitive locations; review separately. |
| Weather | Explicit approximate-location Open-Meteo forecast, six upcoming hours, optional TFT card. |
| Local assist | On-device extractive text aid, quick reply templates; Apple Foundation Models when built against compatible SDK and available on an Apple Intelligence device. Android Qwen model/runtime is not ported; Apple generative alternative not available on Fer's iOS 18 iPhone. Cannot read other apps' messages. |
| Garage webhook | Manual opt-in HTTPS POST only, user confirms each request; endpoint/token in device-only Keychain, no redirects/retry, no location-triggered automatic opening or TFT garage actuation. |
| Emergency | User-controlled phone/SMS/location actions only. No automatic crash detection or emergency dispatch; iOS background constraints and SMS confirmation prevent Android eCall equivalence. Use system SOS. |
| Updates | Link to fork releases; IPA sideloading/signing required. No automatic installer. |
| Background | Location explicitly started with visible indicator; optional retain already granted BLE session. iOS can suspend apps, and real lock-screen/reconnection behavior is unverified. |

## Verification

1. Build for simulator to check launch, demo and permission denial. Package checks only ensure metadata and arm64 iPhoneOS binary.
2. On supported iPhone while parked, record the six fields (no unique IDs), then choose **Authorize SAB session**. If a previous session owns the board and this app has no local key, stop. Use only the normal manufacturer pairing process; do not reset the board from this app.
3. If the session is explicitly accepted and Mystery Box capability exists, choose **Enable TFT test**. Verify the board grants mode and a test card appears only in the companion area. Compare the phone mirror with actual TFT. Check that wrong/denied/timeout does not write further frames. Verify disconnect and native controls restored. Then test handlebar input and music when parked.
4. Test phone navigation, off-route/uncertain GPS behavior, foreground/background disconnect, ride log persistence, export privacy, media denied, message cancellation, weather, manual webhook cancellation. Do not test live emergency dispatch or automatic garage actuation; neither exists.
5. Only after physical verification can features move from experimental to validated. Testing while riding is not part of the initial acceptance.

## Build and release

```sh
cd ios
python3 -m unittest discover -s ci
swift test
xcodegen generate
open OpenSAB.xcodeproj
```

The fork's GitHub Actions runs core protocol and route tests, simulator build, device build, and verifies IPA structure/permissions. It publishes a per-SHA prerelease on pushes to `main` or `ios/ipa-preview` after success. `OpenSAB-iOS-unsigned.ipa` must be signed before installing with Feather or a registered Xcode identity. No signing key is stored in GitHub.

The phone companion code uses iOS frameworks and is not compiled by Linux Swift package tests. CI and physical validation are distinct gates. See [the implementation and upstream contribution plan](CONTRIBUTING-UPSTREAM.md). Source is GPL-3.0-or-later; protocol codecs are ports of the original contributors' open-source implementations.
