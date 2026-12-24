// SPDX-License-Identifier: GPL-3.0-or-later
import CallKit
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
    func playSelection(_ items: MPMediaItemCollection) {
        guard authorized, !items.items.isEmpty else { return }
        player.setQueue(with: items)
        player.play()
        refresh()
    }
}
struct MediaView: View {
    @StateObject private var player = AppleMusicControl()
    @State private var chooseMusic = false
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
                    Button("Choose songs from my library") { chooseMusic = true }
                }
            } else { Button("Authorize Apple Music") { player.authorize() } }
            Text("These controls use the authorized Apple Music player. Third-party music apps and their metadata are unavailable to this screen.").font(.footnote)
            Text("Park before selecting music or changing settings.").font(.footnote)
        }
        .navigationTitle("Music")
        .sheet(isPresented: $chooseMusic) {
            MusicLibraryPicker { items in
                chooseMusic = false
                if let items { player.playSelection(items) }
            }
        }
        .onAppear { player.begin() }.onDisappear { player.end() }
        .onReceive(NotificationCenter.default.publisher(for: .MPMusicPlayerControllerNowPlayingItemDidChange)) { _ in player.refresh() }
        .onReceive(NotificationCenter.default.publisher(for: .MPMusicPlayerControllerPlaybackStateDidChange)) { _ in player.refresh() }
    }
}
struct MusicLibraryPicker: UIViewControllerRepresentable {
    let finish: (MPMediaItemCollection?) -> Void
    func makeCoordinator() -> Coordinator { Coordinator(finish) }
    func makeUIViewController(context: Context) -> MPMediaPickerController {
        let picker = MPMediaPickerController(mediaTypes: .music)
        picker.delegate = context.coordinator
        picker.allowsPickingMultipleItems = true
        picker.prompt = "Choose songs to play"
        return picker
    }
    func updateUIViewController(_ uiView: MPMediaPickerController, context: Context) {}
    final class Coordinator: NSObject, MPMediaPickerControllerDelegate {
        let finish: (MPMediaItemCollection?) -> Void
        init(_ finish: @escaping (MPMediaItemCollection?) -> Void) { self.finish = finish }
        func mediaPicker(_ mediaPicker: MPMediaPickerController, didPickMediaItems mediaItemCollection: MPMediaItemCollection) {
            finish(mediaItemCollection)
        }
        func mediaPickerDidCancel(_ mediaPicker: MPMediaPickerController) { finish(nil) }
    }
}

struct VolumeSlider: UIViewRepresentable {
    func makeUIView(context: Context) -> MPVolumeView { MPVolumeView(frame: .zero) }
    func updateUIView(_ uiView: MPVolumeView, context: Context) {}
}

/// Foreground-only, opt-in indicator. It never reads caller identity, records
/// call history or attempts to modify calls managed by other apps.
@MainActor
final class ActiveCallStatus: NSObject, ObservableObject, @preconcurrency CXCallObserverDelegate {
    @Published private(set) var status = "Call status not observed"
    private var observer: CXCallObserver?
    func start() {
        guard observer == nil else { return }
        let observer = CXCallObserver()
        self.observer = observer
        observer.setDelegate(self, queue: .main)
        update(observer)
    }
    func stop() {
        observer?.setDelegate(nil, queue: nil)
        observer = nil
        status = "Call status not observed"
    }
    private func update(_ observer: CXCallObserver) {
        guard self.observer === observer else { return }
        let active = observer.calls.filter { !$0.hasEnded }
        if active.contains(where: { !$0.hasConnected && !$0.isOutgoing }) { status = "Incoming call" }
        else if active.contains(where: { !$0.hasConnected && $0.isOutgoing }) { status = "Outgoing call" }
        else if active.contains(where: { $0.hasConnected && !$0.isOnHold }) { status = "Call in progress" }
        else if active.contains(where: { $0.isOnHold }) { status = "Call on hold" }
        else { status = "No active call" }
    }
    func callObserver(_ callObserver: CXCallObserver, callChanged call: CXCall) { update(callObserver) }
}

struct CommunicationView: View {
    @Environment(\.openURL) private var openURL
    @Environment(\.scenePhase) private var scenePhase
    @StateObject private var callStatus = ActiveCallStatus()
    @State private var observeCallStatus = false
    @State private var number = ""
    @State private var bodyText = ""
    @State private var showComposer = false
    @State private var callConfirmation = false
    @State private var message = ""
    @State private var showContacts = false
    @State private var contactLabel = ""
    @AppStorage("communication.favorites.v1") private var favoriteData = Data()
    @State private var whatsAppConfirmation = false
    @StateObject private var locationHelper = LocationShareHelper()
    private var sanitized: String { CommunicationDraft.dialNumber(number) ?? "" }
    private var favorites: [FavoriteContact] {
        (try? JSONDecoder().decode([FavoriteContact].self, from: favoriteData)) ?? []
    }
    private func saveFavorites(_ values: [FavoriteContact]) {
        if let data = try? JSONEncoder().encode(values) { favoriteData = data }
    }
    var body: some View {
        Form {
            Section("Phone") {
                Toggle("Show active call status while on this screen", isOn: $observeCallStatus)
                if observeCallStatus {
                    Text(callStatus.status)
                }
                Text("Call status only; no caller name, number or other-app call controls.")
                    .font(.caption).foregroundStyle(.secondary)
                TextField("Number", text: $number).keyboardType(.phonePad)
                Button("Choose a contact") { showContacts = true }
                TextField("Favorite label (optional)", text: $contactLabel)
                Button("Save as my OpenSAB favorite") {
                    let label = contactLabel.trimmingCharacters(in: .whitespacesAndNewlines)
                    let updated = favorites.filter { $0.number != sanitized } +
                        [FavoriteContact(label: label.isEmpty ? sanitized : label, number: sanitized)]
                    saveFavorites(updated)
                }.disabled(sanitized.isEmpty)
                Button("Open phone call") { callConfirmation = true }.disabled(sanitized.isEmpty)
            }
            if !favorites.isEmpty {
                Section("OpenSAB favorites (stored on this phone)") {
                    ForEach(favorites) { favorite in
                        Button {
                            number = favorite.number
                            contactLabel = favorite.label
                        } label: {
                            VStack(alignment: .leading) {
                                Text(favorite.label)
                                if favorite.label != favorite.number {
                                    Text(favorite.number).font(.caption).foregroundStyle(.secondary)
                                }
                            }
                        }
                    }.onDelete { offsets in
                        var updated = favorites
                        updated.remove(atOffsets: offsets)
                        saveFavorites(updated)
                    }
                }
            }
            Section("Compose message") {
                TextField("Message", text: $bodyText, axis: .vertical)
                Menu("Quick reply templates") {
                    ForEach(CommunicationDraft.quickReplies, id: \.self) { reply in
                        Button(reply) { bodyText = reply }
                    }
                }
                Button("Add my current location") {
                    locationHelper.request { link in bodyText += (bodyText.isEmpty ? "" : "\n") + link }
                }
                if !locationHelper.status.isEmpty { Text(locationHelper.status).font(.caption) }
                Button("Open Messages composer") {
                    if MFMessageComposeViewController.canSendText() { showComposer = true }
                    else { message = "Messages not available on this device." }
                }.disabled(!number.isEmpty && sanitized.isEmpty)
                Button("Open WhatsApp chat & draft") { whatsAppConfirmation = true }
                    .disabled(CommunicationDraft.whatsAppURL(recipient: number, text: bodyText) == nil)
                Text("Use +country code for WhatsApp. You review and send the draft inside WhatsApp.")
                    .font(.caption).foregroundStyle(.secondary)
                if !bodyText.isEmpty { ShareLink(item: bodyText) { Label("Share draft to another app", systemImage: "square.and.arrow.up") } }
            }
            if !message.isEmpty { Text(message) }
            Text("Park before using this screen. iOS does not give OpenSAB access to caller identity or other apps' private messages. Calls and messages require your confirmation in the system UI.").font(.footnote)
        }.navigationTitle("Calls & messages")
         .onChange(of: observeCallStatus) { _, enabled in
             if enabled && scenePhase == .active { callStatus.start() } else { callStatus.stop() }
         }
         .onChange(of: scenePhase) { _, phase in
             if phase == .active && observeCallStatus { callStatus.start() } else { callStatus.stop() }
         }
         .onAppear { if observeCallStatus && scenePhase == .active { callStatus.start() } }
         .onDisappear { callStatus.stop() }
         .confirmationDialog("Call \(sanitized)?", isPresented: $callConfirmation, titleVisibility: .visible) {
            Button("Open Phone") {
                if let url = URL(string: "tel:\(sanitized)") { openURL(url) { if !$0 { message = "Phone unavailable." } } }
            }
            Button("Cancel", role: .cancel) {}
        }
        .confirmationDialog("Open WhatsApp with this number and draft?", isPresented: $whatsAppConfirmation, titleVisibility: .visible) {
            Button("Open WhatsApp") {
                if let url = CommunicationDraft.whatsAppURL(recipient: number, text: bodyText) {
                    // Universal-links-only does not fall back to a web request containing the draft.
                    UIApplication.shared.open(url, options: [.universalLinksOnly: true]) { success in
                        if !success { message = "WhatsApp could not be opened. Use Share draft instead." }
                    }
                }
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
