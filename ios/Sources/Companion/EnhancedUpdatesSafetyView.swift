// SPDX-License-Identifier: GPL-3.0-or-later
import SwiftUI
import MessageUI

@MainActor
final class IOSUpdateCheck: ObservableObject {
    struct Commit: Decodable { let sha: String }
    @Published private(set) var busy = false
    @Published private(set) var status = "Check the current main-branch preview manually."
    @Published private(set) var release: IOSPreviewRelease?
    @Published private(set) var ipa: IOSPreviewRelease.Asset?
    @Published private(set) var checksum: String?

    func check() async {
        guard !busy else { return }
        busy = true; release = nil; ipa = nil; checksum = nil
        defer { busy = false }
        let config = URLSessionConfiguration.ephemeral
        config.httpShouldSetCookies = false
        config.urlCache = nil
        let session = URLSession(configuration: config)
        defer { session.finishTasksAndInvalidate() }
        do {
            let base = "https://api.github.com/repos/" + IOSPreviewRelease.repository
            let commitData = try await fetch(URL(string: base + "/commits/main")!, with: session)
            let commit = try JSONDecoder().decode(Commit.self, from: commitData)
            guard let tag = IOSPreviewRelease.tag(forSHA: commit.sha) else { throw URLError(.cannotParseResponse) }
            let data = try await fetch(URL(string: base + "/releases/tags/" + tag)!, with: session)
            let metadata = try JSONDecoder().decode(IOSPreviewRelease.self, from: data)
            guard let assets = metadata.verifiedAssets(forSHA: commit.sha) else { throw URLError(.cannotParseResponse) }
            let digestData = try await fetch(assets.checksum.browser_download_url, with: session)
            guard let hash = IOSPreviewRelease.checksum(from: digestData) else { throw URLError(.cannotParseResponse) }
            if let digest = assets.ipa.digest, digest.lowercased() != "sha256:" + hash { throw URLError(.cannotParseResponse) }
            release = metadata; ipa = assets.ipa; checksum = hash
            let installed = Bundle.main.object(forInfoDictionaryKey: "OpenSABGitSHA") as? String
            if installed == commit.sha { status = "This build matches the current main preview." }
            else if installed != nil { status = "A different main-branch preview is available." }
            else { status = "Current main-branch preview found. Installed build SHA is not available for comparison." }
        } catch {
            status = "No verified current main preview available yet. Check again after the build finishes, or view releases."
        }
    }
    private func fetch(_ url: URL, with session: URLSession) async throws -> Data {
        var request = URLRequest(url: url, timeoutInterval: 15)
        request.setValue("OpenSAB-iOS", forHTTPHeaderField: "User-Agent")
        let (data, response) = try await session.data(for: request)
        guard let http = response as? HTTPURLResponse, (200..<300).contains(http.statusCode),
              http.url?.scheme == "https", data.count < 2_000_000 else { throw URLError(.badServerResponse) }
        return data
    }
}

private struct HelpMessageComposer: UIViewControllerRepresentable {
    let recipient: String
    let message: String
    @Environment(\.dismiss) private var dismiss
    func makeUIViewController(context: Context) -> MFMessageComposeViewController {
        let controller = MFMessageComposeViewController()
        controller.messageComposeDelegate = context.coordinator
        controller.recipients = recipient.isEmpty ? nil : [recipient]
        controller.body = message
        return controller
    }
    func updateUIViewController(_ uiViewController: MFMessageComposeViewController, context: Context) {}
    func makeCoordinator() -> Coordinator { Coordinator(dismiss: dismiss) }
    final class Coordinator: NSObject, MFMessageComposeViewControllerDelegate {
        var dismiss: DismissAction
        init(dismiss: DismissAction) { self.dismiss = dismiss }
        func messageComposeViewController(_ controller: MFMessageComposeViewController, didFinishWith result: MessageComposeResult) { dismiss() }
    }
}
struct EnhancedUpdatesSafetyView: View {
    @StateObject private var updates = IOSUpdateCheck()
    @State private var showMessage = false
    @State private var recipient = ""
    @State private var message = "I need help. Please call me."
    var body: some View {
        List {
            Section("Updates") {
                Text("Installed version: " + (Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String ?? "Unknown"))
                Button("Check main-branch iOS preview") { Task { await updates.check() } }.disabled(updates.busy)
                if updates.busy { ProgressView() }
                Text(updates.status).font(.caption)
                if let release = updates.release, let ipa = updates.ipa, let checksum = updates.checksum {
                    Text(release.tag_name)
                    Text("Unsigned IPA • " + ByteCountFormatter.string(fromByteCount: Int64(ipa.size), countStyle: .file))
                    Link("Download unsigned IPA", destination: ipa.browser_download_url)
                    Text("Published SHA-256 (metadata only; the IPA has not been downloaded or verified here):").font(.caption)
                    Text(checksum).font(.caption.monospaced()).textSelection(.enabled)
                }
                Link("Browse all iOS releases", destination: URL(string: "https://github.com/fer334/OpenSAB/releases")!)
                Text("Install with your own signing setup. No automatic downloading or installation.").font(.caption)
            }
            Section("Manual help") {
                Text("If you need emergency services, use the iPhone's built-in Emergency SOS. OpenSAB does not detect crashes, automatically call or message anyone, or guarantee emergency assistance.").font(.footnote)
                TextField("Help contact (optional phone number)", text: $recipient).keyboardType(.phonePad)
                TextField("Message", text: $message, axis: .vertical)
                if MFMessageComposeViewController.canSendText() {
                    Button("Open Messages composer…") { showMessage = true }
                        .disabled(message.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                } else {
                    Text("SMS composer unavailable on this device.").font(.caption)
                    if !message.isEmpty { ShareLink(item: message) { Label("Share message manually…", systemImage: "square.and.arrow.up") } }
                }
                Text("Only you can choose the recipient and send using the system screen. Stop in a safe place before using the phone.").font(.caption)
            }
            Section("TFT") {
                Text("Experimental documented SAB pairing and projection. Do not rely on it until hardware-tested; only the granted companion area is used.").font(.footnote)
            }
        }
        .navigationTitle("About & updates")
        .sheet(isPresented: $showMessage) { HelpMessageComposer(recipient: recipient, message: message) }
    }
}
