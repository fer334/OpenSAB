# OpenSAB iOS companion, parity preview (0.4, iOS 18+)

Native SwiftUI port in the fer334 fork. Reference for Android behavior: commit `5bba87a3b2b4d8e6f153a059d7d2754bfe5ec83a`. Android source is unchanged. The 0.3 iOS IPA at commit `92c5bd283acb2814ff6eb850de49938fd69319b3` passed compilation; Android CI also passed unit tests and assembled its debug APK. The tester confirmed 0.1 BLE discovery on the real TFT, not SAB projection or feature parity.

This iteration closes implementable gaps, but **not every Android capability has an equivalent in iOS and the TFT needs physical verification**. No system notification interception, pairing bypass, hidden commands, firmware operations or native vehicle control. Park before any setup, new pairing, test, screen interaction or safety/garage operation. No claim of fitness as a navigation or emergency system.

## Capability matrix

| Android capability | iOS implementation and remaining gate |
| --- | --- |
| Connect, authentication and vehicle identity | CoreBluetooth, six documented vehicle fields, explicit SAB pairing/validated local Keychain key. BLE connect confirmed in 0.1; exact fields and full session pending device verification. |
| TFT display and handlebar | Documented 27-record assignment with correlated ACKs, explicit mode handover and native-mode return, bounded backpressure queue, newest-card coalescing. TFT menu with navigation/music/weather/messages categories, slot-aware icons and phone mirror. Refuses projection without grant or capability; requires fresh handover when native mode resumes. Real TFT and segment display support not verified. |
| WhatsApp and incoming notifications | Voluntary direct ANCS accessory authorization test: indicates authorization and positive solicitation hint. Does **not** give the phone app notification contents; test the native TFT display with harmless notification while parked. External ANCS/AMS bridge possible only with separately paired physical accessory and explicit user permission. No proprietary/private notification APIs or silent harvesting. |
| Navigation | Native MapKit destination search, system keyboard dictation, route preview, optional own-app guidance/progression, bounded automatic rerouting after confirmed off-route samples, distance/ETA/trip metrics and safe maneuver icon fallback. Hard GPS uncertainty suppresses guide, explicit TFT opt-in, metric/imperial, Apple Maps handoff. Does not import other apps' turn feeds; exact maneuver quality and screen-lock behavior still unverified. |
| Media and audio | Apple Music library picker, track/artist and playback, previous/next/play-pause from granted handlebar mode; system volume. Apple Music authorization required. No public universal Spotify/Tidal/YouTube Music app control. AMS accessory bridge would require separate verified hardware; no fictional support. |
| Calls and messages | User-picked contacts, saved favorites, confirmed Phone/SMS/WhatsApp drafts/click-to-chat, ShareLink and location attachment, quick replies; optional foreground CallKit active-call status without caller identity. No answer/hang-up control of another app's calls, call history, auto send or background reading of messages. |
| Ride log | Opt-in authenticated-session or manual recording, checkpoint/recovery, separate active and saved state, background location indicator, saved ride editing and non-overlapping merge, explicit cleanup/retention, persistent private export zones and endpoint trim, GPX/GeoJSON/CSV and trimmed share postcard, map/satellite/terrain tilt, point replay/elevation chart, observed moving-time/speed/distance/km splits/heading changes. GPS estimates are not motorcycle lean or true road curve telemetry. No guarantee of offline map tiles or cinematic 3D replay. |
| Offline AI | Same Android OpenSAB Assist 0.5B v1 Apache-2.0 model, Qwen-based, exact 509,804,544-byte HTTPS download verified with pinned SHA-256. Google LiteRT-LM 0.21.0 CPU backend (iOS 15+ native framework; app iOS18+), opt-in, cancellation, bounded output, isolated cache/delete, no cloud inference. Summary, reply draft and ride title/notes based on actual measured metrics. Model drafts can hallucinate despite measured input; user reviews and explicitly applies them, never auto-saved. CPU inference with this exact model and runtime was exercised in Linux against synthetic data, not iPhone. No access to other apps' incoming messages; A15 memory/speed/runtime test still required, and model not included in IPA. |
| Weather | Explicit approximate-location Open-Meteo, WMO labels, imperial/metric, spoken forecast on request and optional TFT card. |
| Garage/webhooks | Manual HTTPS webhook with Keychain endpoint/token, no redirect/retry. Optional local saved geofence and conservative foreground proximity prompt; never auto-actuate or silently track. iOS background proximity/automatic TFT triggering not claimed. |
| Safety / eCall | Manual help/location draft in native composer and system SOS guidance; no automatic external calls/SMS, impact detection or claims of emergency-system equivalence. |
| Updates | Explicit exact main commit/release check and checksum metadata validation, version comparison and canonical direct IPA link. Manual signing/install via Feather; no silent automatic updater. |
| Background | Opt-in retain already granted BLE session, explicit recording with location indicator; system suspension/lock, interruption and reconnect behaviors not validated. |

### ANCS direct test

The iPhone is the ANCS provider; the authorized Bluetooth accessory is the consumer, not the OpenSAB iPhone app. [Apple ANCS specification](https://developer.apple.com/library/archive/documentation/CoreBluetooth/Reference/AppleNotificationCenterServiceSpecification/), [authorization API](https://developer.apple.com/documentation/corebluetooth/cbconnectperipheraloptionrequiresancs).

While parked, scan and choose **Connect with ANCS permission** for your own Honda. iOS may share personal previews from more than WhatsApp; grant only if you want that. Authorization status and advertisement solicitation are hints, not evidence of rendering. With previews enabled for a harmless test message, verify whether native TFT displays it, first without SAB projection. Revoke sharing in iOS Bluetooth device settings when no longer desired. No notification payload is read/stored by the phone app.

The possible ESP32/nRF accessory path is independent; [ESP-IDF ANCS example](https://github.com/espressif/esp-idf/tree/master/examples/bluetooth/nimble/ble_ancs) and [AMS example](https://github.com/espressif/esp-idf/tree/master/examples/bluetooth/bluedroid/ble/ble_ams) document the physical accessory role, not a phone-local notification listener. No external bridge is shipped or required for direct testing.

### On-device model

[OpenSAB Assist v1 model release](https://github.com/subenoeva/OpenSAB/releases/tag/assist-model-v1), Qwen model contributors, Apache-2.0. [LiteRT-LM 0.21.0 source and license](https://github.com/google-ai-edge/LiteRT-LM/tree/v0.21.0) pinned as a Swift Package; binary dependency hashes are specified in its manifest. Model digest: `bc3345ed3654528238a155bd715dad83f0a13e2fbdb59f6257746a32e1d95e75`. Inference uses CPU, bounded context/output and does not contact network services; after installation test airplane mode. Apple Intelligence not required. The dynamic framework is bundled with its license and third-party notices; model downloaded separately on opt-in.

## Test and installation

```sh
cd ios
python3 -m unittest discover -s ci
swift test
xcodegen generate
open OpenSAB.xcodeproj
```

GitHub Actions separately runs protocol/route/storage/privacy/AI codec tests and Apple crypto fixtures, compiles simulator, runs UI smoke checks, builds arm64 device app and validates bundle metadata, native runtime binary, licenses and SHA. Per-SHA prerelease is published only when successful. All device tests are separate from simulated build and UI checks. Bundle is unsigned; install via Feather after signing. No signing secrets in repo.

**Parked acceptance sequence:** connect and check identity; authorize SAB; wait for explicit display grant; show test card and menu; verify native mode returns and no writes on rejection; next/previous/select and music metadata; route preview, simulated off-route/poor GPS and safe camera display; weather; ANCS grant and benign notification; optional model download then airplane-mode summary/reply/ride draft; ride record/stop/relaunch/export; cancellation of messages and webhook. Separately check background/lock/disconnect recovery. Verify actual TFT output and note which features work, not notification contents or personal identifiers. No safety/garage automation tests requiring external actuation.

For upstream contributions, see [plan](CONTRIBUTING-UPSTREAM.md). Do not claim verified parity before testing these gates; do not contact upstream until explicitly authorized.
