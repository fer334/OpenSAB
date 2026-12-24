// SPDX-License-Identifier: GPL-3.0-or-later
import ContactsUI
import CoreLocation
import MediaPlayer
import MessageUI
import SwiftUI
import UIKit

@MainActor
final class AppleMusicControl: ObservableObject {
    @Published private(set) var authorized = false
    @Published private(set) var title = "Nothing playing"
    @Published private(set) var artist = ""
    @Published private(set) var playing = false
    @Published private(set) var message = "Grant access to control Apple Music."
    private let player = MPMusicPlayerController.systemMusicPlayer
    private var observing = false

    func authorize() {
        MPMediaLibrary.requestAuthorization { status in
            Task { @MainActor in
                self.authorized = status == .authorized
                self.message = self.authorized ? "Apple Music controls" : "Media access not granted."
                if self.authorized { self.begin() }
            }
        }
    }
    func begin() {
        authorized = MPMediaLibrary.authorizationStatus() == .authorized
        guard authorized else { return }
        if !observing { player.beginGeneratingPlaybackNotifications(); observing = true }
        refresh()
    }
    func end() {
        if observing { player.endGeneratingPlaybackNotifications(); observing = false }
    }
    func refresh() {
        guard authorized else { return }
        title = player.nowPlayingItem?.title ?? "Nothing playing"
        artist = player.nowPlayingItem?.artist ?? ""
        playing = player.playbackState == .playing
    }
    func toggle() { guard authorized else { return }; if player.playbackState == .playing { player.pause() } else { player.play() }; refresh() }
    func next() { guard authorized else { return }; player.skipToNextItem(); refresh() }
    func previous() { guard authorized else { return }; player.skipToPreviousItem(); refresh() }
}
struct MediaView: View {
    @StateObject private var player = AppleMusicControl()
    var body: some View {
        List {
            if player.authorized {
                Section("Now playing") {
                    Text(player.title).font(.headline)
                    Text(player.artist).foregroundStyle(.secondary)
                    HStack {
                        Button { player.previous() } label: { Image(systemName: "backward.fill") }.accessibilityLabel("Previous")
                        Spacer()
                        Button { player.toggle() } label: { Image(systemName: player.playing ? "pause.fill" : "play.fill") }.accessibilityLabel(player.playing ? "Pause" : "Play")
                        Spacer()
                        Button { player.next() } label: { Image(systemName: "forward.fill") }.accessibilityLabel("Next")
                    }.buttonStyle(.borderless).font(.title2)
                    VolumeSlider().frame(height: 44)
                }
            } else { Button("Authorize Apple Music") { player.authorize() } }
            Text("Apple Music only. Other apps, their metadata and handlebar controls are not available here.").font(.footnote)
        }
        .navigationTitle("Music")
        .onAppear { player.begin() }.onDisappear { player.end() }
        .onReceive(NotificationCenter.default.publisher(for: .MPMusicPlayerControllerNowPlayingItemDidChange)) { _ in player.refresh() }
        .onReceive(NotificationCenter.default.publisher(for: .MPMusicPlayerControllerPlaybackStateDidChange)) { _ in player.refresh() }
    }
}
struct VolumeSlider: UIViewRepresentable {
    func makeUIView(context: Context) -> MPVolumeView { MPVolumeView(frame: .zero) }
    func updateUIView(_ uiView: MPVolumeView, context: Context) {}
}

struct CommunicationView: View {
    @Environment(\.openURL) private var openURL
    @State private var number = ""
    @State private var bodyText = ""
    @State private var showComposer = false
    @State private var callConfirmation = false
    @State private var message = ""
    @State private var showContacts = false
    @StateObject private var locationHelper = LocationShareHelper()
    private var sanitized: String { number.filter { $0.isASCII && ($0.isNumber || $0 == "+") } }
    var body: some View {
        Form {
            Section("Phone") {
                TextField("Number", text: $number).keyboardType(.phonePad)
                Button("Choose a contact") { showContacts = true }
                Button("Open phone call") { callConfirmation = true }.disabled(sanitized.isEmpty)
            }
            Section("Compose message") {
                TextField("Message", text: $bodyText, axis: .vertical)
                Button("Add my current location") {
                    locationHelper.request { link in bodyText += (bodyText.isEmpty ? "" : "\n") + link }
                }
                if !locationHelper.status.isEmpty { Text(locationHelper.status).font(.caption) }
                Button("Open Messages composer") {
                    if MFMessageComposeViewController.canSendText() { showComposer = true }
                    else { message = "Messages not available on this device." }
                }
            }
            if !message.isEmpty { Text(message) }
            Text("Park before using this screen. iOS does not give OpenSAB access to incoming calls or other apps' private messages. Calls and messages require your confirmation in the system UI.").font(.footnote)
        }.navigationTitle("Calls & messages")
         .confirmationDialog("Call \(sanitized)?", isPresented: $callConfirmation, titleVisibility: .visible) {
            Button("Open Phone") {
                if let url = URL(string: "tel:\(sanitized)") { openURL(url) { if !$0 { message = "Phone unavailable." } } }
            }
            Button("Cancel", role: .cancel) {}
        }
        .sheet(isPresented: $showContacts) {
            PhoneContactPicker { selected in
                if let selected { number = selected }
                showContacts = false
            }
        }
        .sheet(isPresented: $showComposer) {
            MessageComposer(recipient: sanitized, text: bodyText) { result in
                message = result
                showComposer = false
            }
        }
    }
}
struct MessageComposer: UIViewControllerRepresentable {
    let recipient: String
    let text: String
    let finish: (String) -> Void
    func makeCoordinator() -> Coordinator { Coordinator(finish) }
    func makeUIViewController(context: Context) -> MFMessageComposeViewController {
        let controller = MFMessageComposeViewController()
        controller.messageComposeDelegate = context.coordinator
        controller.body = text
        if !recipient.isEmpty { controller.recipients = [recipient] }
        return controller
    }
    func updateUIViewController(_ controller: MFMessageComposeViewController, context: Context) {}
    final class Coordinator: NSObject, MFMessageComposeViewControllerDelegate {
        let finish: (String) -> Void
        init(_ finish: @escaping (String) -> Void) { self.finish = finish }
        func messageComposeViewController(_ controller: MFMessageComposeViewController, didFinishWith result: MessageComposeResult) {
            switch result {
            case .sent: finish("Message handed to Messages.")
            case .cancelled: finish("Cancelled.")
            default: finish("Message failed.")
            }
        }
    }
}

struct PhoneContactPicker: UIViewControllerRepresentable {
    let finish: (String?) -> Void
    func makeCoordinator() -> Coordinator { Coordinator(finish) }
    func makeUIViewController(context: Context) -> CNContactPickerViewController {
        let controller = CNContactPickerViewController()
        controller.delegate = context.coordinator
        controller.displayedPropertyKeys = [CNContactPhoneNumbersKey]
        controller.predicateForEnablingContact = NSPredicate(format: "phoneNumbers.@count > 0")
        controller.predicateForSelectionOfProperty = NSPredicate(format: "key == %@", CNContactPhoneNumbersKey)
        return controller
    }
    func updateUIViewController(_ controller: CNContactPickerViewController, context: Context) {}
    final class Coordinator: NSObject, CNContactPickerDelegate {
        let finish: (String?) -> Void
        init(_ finish: @escaping (String?) -> Void) { self.finish = finish }
        func contactPicker(_ picker: CNContactPickerViewController, didSelect contactProperty: CNContactProperty) {
            finish((contactProperty.value as? CNPhoneNumber)?.stringValue)
        }
        func contactPickerDidCancel(_ picker: CNContactPickerViewController) { finish(nil) }
    }
}
@MainActor
final class LocationShareHelper: NSObject, ObservableObject, @preconcurrency CLLocationManagerDelegate {
    @Published private(set) var status = ""
    private let manager = CLLocationManager()
    private var complete: ((String) -> Void)?
    override init() { super.init(); manager.delegate = self; manager.desiredAccuracy = kCLLocationAccuracyHundredMeters }
    func request(_ completion: @escaping (String) -> Void) {
        guard complete == nil else { return }
        complete = completion; status = "Getting location… not sending anything."
        switch manager.authorizationStatus {
        case .authorizedWhenInUse, .authorizedAlways: manager.requestLocation()
        case .notDetermined: manager.requestWhenInUseAuthorization()
        default: status = "Location permission unavailable."; complete = nil
        }
    }
    func locationManagerDidChangeAuthorization(_ manager: CLLocationManager) {
        guard complete != nil else { return }
        switch manager.authorizationStatus {
        case .authorizedWhenInUse, .authorizedAlways: manager.requestLocation()
        case .denied, .restricted: status = "Permission denied."; complete = nil
        default: break
        }
    }
    func locationManager(_ manager: CLLocationManager, didUpdateLocations locations: [CLLocation]) {
        guard let fix = locations.last, let complete else { return }
        self.complete = nil
        complete("https://maps.apple.com/?ll=\(fix.coordinate.latitude),\(fix.coordinate.longitude)")
        status = "Location added to the message draft. You decide if it is sent."
    }
    func locationManager(_ manager: CLLocationManager, didFailWithError error: Error) {
        complete = nil; status = "Could not find your location."
    }
}
