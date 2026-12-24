// SPDX-License-Identifier: GPL-3.0-or-later
import Foundation
import Security
import SwiftUI

enum GarageSecrets {
    static let service = "org.opensab.ios.garage"
    enum Failure: Error { case keychain(OSStatus) }
    static func read(_ name: String) -> String {
        let query: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service,
            kSecAttrAccount as String: name,
            kSecReturnData as String: true,
            kSecMatchLimit as String: kSecMatchLimitOne
        ]
        var result: CFTypeRef?
        guard SecItemCopyMatching(query as CFDictionary, &result) == errSecSuccess, let data = result as? Data else { return "" }
        return String(data: data, encoding: .utf8) ?? ""
    }
    static func write(_ name: String, value: String) throws {
        let query: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service,
            kSecAttrAccount as String: name
        ]
        if value.isEmpty {
            let status = SecItemDelete(query as CFDictionary)
            if status != errSecSuccess && status != errSecItemNotFound { throw Failure.keychain(status) }
            return
        }
        let data = Data(value.utf8)
        let status = SecItemUpdate(query as CFDictionary, [kSecValueData as String: data] as CFDictionary)
        if status == errSecItemNotFound {
            var inserted = query
            inserted[kSecValueData as String] = data
            inserted[kSecAttrAccessible as String] = kSecAttrAccessibleWhenUnlockedThisDeviceOnly
            let add = SecItemAdd(inserted as CFDictionary, nil)
            if add != errSecSuccess { throw Failure.keychain(add) }
        } else if status != errSecSuccess { throw Failure.keychain(status) }
    }
}
final class NoWebhookRedirect: NSObject, URLSessionTaskDelegate {
    func urlSession(_ session: URLSession, task: URLSessionTask,
                    willPerformHTTPRedirection response: HTTPURLResponse, newRequest request: URLRequest,
                    completionHandler: @escaping (URLRequest?) -> Void) {
        completionHandler(nil)
    }
}
struct GarageWebhookView: View {
    @AppStorage("garageEnabled") private var enabled = false
    @State private var endpoint = ""
    @State private var token = ""
    @State private var status = ""
    @State private var confirm = false
    @State private var busy = false
    @StateObject private var proximity = GarageProximityMonitor()
    @Environment(\.scenePhase) private var phase
    private var target: URL? {
        guard let url = URL(string: endpoint.trimmingCharacters(in: .whitespacesAndNewlines)),
              url.scheme?.lowercased() == "https", let host = url.host,
              !host.isEmpty, url.user == nil, url.password == nil, url.fragment == nil else { return nil }
        return url
    }
    var body: some View {
        Form {
            Toggle("Enable manual garage webhook", isOn: $enabled)
            if enabled {
                Section("HTTPS endpoint") {
                    SecureField("Webhook URL", text: $endpoint).textContentType(.URL).keyboardType(.URL).autocorrectionDisabled()
                    SecureField("Optional Bearer token", text: $token).autocorrectionDisabled()
                    Button("Save securely") {
                        guard target != nil else { status = "Enter a valid HTTPS URL."; return }
                        do { try GarageSecrets.write("endpoint", value: endpoint); try GarageSecrets.write("token", value: token); status = "Saved on this device." }
                        catch { status = "Unable to update Keychain." }
                    }
                    Button("Forget saved endpoint", role: .destructive) {
                        do { try GarageSecrets.write("endpoint", value: ""); try GarageSecrets.write("token", value: ""); endpoint = ""; token = ""; enabled = false; status = "Cleared." }
                        catch { status = "Unable to clear Keychain." }
                    }
                }
                Section("Garage proximity prompt") {
                    Text("Optional. Save your garage location while parked. The app only checks proximity while this screen is open, on this device; proximity never sends a request.")
                        .font(.footnote)
                    Button("Save current location") { proximity.saveCurrentLocation() }
                    if proximity.hasSavedLocation {
                        Stepper("Radius: \(Int(proximity.radius)) m", value: $proximity.radius, in: 50...500, step: 50)
                        Button(proximity.watching ? "Stop checking" : "Check while this screen is open") {
                            if proximity.watching { proximity.stop() } else { proximity.watch() }
                        }
                        Button("Forget location", role: .destructive) { proximity.forget() }
                    }
                    if proximity.nearby { Label("Garage is nearby", systemImage: "location.fill") }
                    if !proximity.status.isEmpty { Text(proximity.status).font(.caption) }
                }
                Section {
                    Button("Trigger webhook…") { confirm = true }.disabled(target == nil || busy)
                    Text("Only trigger when parked, with the garage door in view. No automatic webhook or TFT control.").font(.footnote)
                }
            }
            if !status.isEmpty { Text(status).font(.caption) }
        }.navigationTitle("Garage")
        .onAppear { endpoint = GarageSecrets.read("endpoint"); token = GarageSecrets.read("token") }
        .onDisappear { proximity.stop() }
        .onChange(of: enabled) { _, enabled in if !enabled { proximity.stop() } }
        .onChange(of: phase) { _, newPhase in if newPhase != .active { proximity.stop() } }
        .confirmationDialog("Send one HTTPS POST to \(target?.host ?? "configured host")?", isPresented: $confirm, titleVisibility: .visible) {
            Button("Send webhook", role: .destructive) { Task { await send() } }
            Button("Cancel", role: .cancel) {}
        }
    }
    @MainActor private func send() async {
        guard enabled, !busy, let target else { return }
        guard !token.contains("\r"), !token.contains("\n") else { status = "Invalid token."; return }
        busy = true; defer { busy = false }
        let configuration = URLSessionConfiguration.ephemeral
        configuration.httpShouldSetCookies = false
        configuration.urlCache = nil
        let delegate = NoWebhookRedirect()
        let session = URLSession(configuration: configuration, delegate: delegate, delegateQueue: nil)
        defer { session.finishTasksAndInvalidate() }
        var request = URLRequest(url: target, timeoutInterval: 10)
        request.httpMethod = "POST"; request.httpBody = Data("{}".utf8)
        request.setValue("application/json", forHTTPHeaderField: "Content-Type")
        if !token.isEmpty { request.setValue("Bearer " + token, forHTTPHeaderField: "Authorization") }
        do {
            let (_, response) = try await session.data(for: request)
            if let response = response as? HTTPURLResponse {
                status = (200..<300).contains(response.statusCode) ? "Request accepted (HTTP \(response.statusCode)); verify the door yourself." : "HTTP \(response.statusCode); not retried."
            } else { status = "Unexpected response. Not retried." }
        } catch { status = "Request not confirmed. Check before retrying." }
    }
}
