// SPDX-License-Identifier: GPL-3.0-or-later
import Foundation
import SwiftUI
import CryptoKit
import NaturalLanguage
import Darwin
import os
import LiteRTLM

enum LocalAssistError: LocalizedError {
    case insufficientStorage, modelMissing, badModel, insufficientMemory, busy, unavailable, timedOut, malformed
    var errorDescription: String? {
        switch self {
        case .insufficientStorage: return "At least 1 GB of free space is required for the model and runtime cache."
        case .modelMissing: return "Download the verified model first."
        case .badModel: return "The file did not match the pinned model size and checksum. Delete and download it again."
        case .insufficientMemory: return "Not enough memory is available. Close other apps and try again."
        case .busy: return "Local assist is already working."
        case .unavailable: return "The local runtime is not available in this build."
        case .timedOut: return "Local generation timed out. Try a shorter input."
        case .malformed: return "The model did not return a usable suggestion. Use the manual or extractive alternative."
        }
    }
}

/// One private directory for the pinned weights and native compilation cache.
/// The model is never included in backups or stored in Documents.
enum LocalAssistFiles {
    static func root() throws -> URL {
        var url = try FileManager.default.url(for: .applicationSupportDirectory, in: .userDomainMask,
                                              appropriateFor: nil, create: true).appendingPathComponent("OpenSAB-Assist-v1", isDirectory: true)
        try FileManager.default.createDirectory(at: url, withIntermediateDirectories: true)
        var values = URLResourceValues()
        values.isExcludedFromBackup = true
        try url.setResourceValues(values)
        return url
    }
    static func model() throws -> URL { try root().appendingPathComponent("opensab-assist-0.5b-v1-int8.litertlm") }
    static func isPresent() -> Bool {
        guard let url = try? model(), let values = try? url.resourceValues(forKeys: [.fileSizeKey, .isRegularFileKey]) else { return false }
        return values.isRegularFile == true && Int64(values.fileSize ?? -1) == LocalAssistCodec.modelBytes
    }
    static func verify(_ url: URL) throws {
        let values = try url.resourceValues(forKeys: [.fileSizeKey, .isRegularFileKey])
        guard values.isRegularFile == true, Int64(values.fileSize ?? -1) == LocalAssistCodec.modelBytes else { throw LocalAssistError.badModel }
        let file = try FileHandle(forReadingFrom: url)
        defer { try? file.close() }
        var hasher = SHA256()
        while let bytes = try file.read(upToCount: 1024 * 1024), !bytes.isEmpty {
            try Task.checkCancellation()
            hasher.update(data: bytes)
        }
        let actual = hasher.finalize().map { String(format: "%02x", $0) }.joined()
        guard actual == LocalAssistCodec.modelSHA256 else { throw LocalAssistError.badModel }
    }
}

/// All model operations are serialized. No inference can run while a download,
/// verification or deletion is active. No prompt or response is persisted.
actor LocalAssistRuntime {
    static let shared = LocalAssistRuntime()
    private var busy = false

    func download() async throws {
        guard !busy else { throw LocalAssistError.busy }
        busy = true; defer { busy = false }
        let root = try LocalAssistFiles.root()
        let available = try root.resourceValues(forKeys: [.volumeAvailableCapacityForImportantUsageKey]).volumeAvailableCapacityForImportantUsage ?? 0
        guard available >= 1_073_741_824 else { throw LocalAssistError.insufficientStorage }
        let target = try LocalAssistFiles.model()
        let staging = root.appendingPathComponent("model.partial")
        try? FileManager.default.removeItem(at: staging)
        defer { try? FileManager.default.removeItem(at: staging) }
        let configuration = URLSessionConfiguration.ephemeral
        configuration.timeoutIntervalForRequest = 60
        configuration.timeoutIntervalForResource = 1800
        configuration.requestCachePolicy = .reloadIgnoringLocalCacheData
        let session = URLSession(configuration: configuration)
        defer { session.finishTasksAndInvalidate() }
        let (temporary, response) = try await session.download(from: LocalAssistCodec.modelURL)
        guard let http = response as? HTTPURLResponse, http.statusCode == 200,
              http.url?.scheme == "https" else { throw LocalAssistError.badModel }
        try FileManager.default.moveItem(at: temporary, to: staging)
        try LocalAssistFiles.verify(staging)
        try Task.checkCancellation()
        // Publish only a fully verified file.
        if FileManager.default.fileExists(atPath: target.path) {
            _ = try FileManager.default.replaceItemAt(target, withItemAt: staging)
        } else {
            try FileManager.default.moveItem(at: staging, to: target)
        }
    }

    func delete() throws {
        guard !busy else { throw LocalAssistError.busy }
        let directory = try LocalAssistFiles.root()
        try FileManager.default.removeItem(at: directory)
    }

    func generate(prompt: String) async throws -> String {
        guard !busy else { throw LocalAssistError.busy }
        busy = true; defer { busy = false }
        guard ProcessInfo.processInfo.physicalMemory >= 4_000_000_000,
              os_proc_available_memory() >= 1_200_000_000,
              ProcessInfo.processInfo.thermalState.rawValue < ProcessInfo.ThermalState.serious.rawValue else {
            throw LocalAssistError.insufficientMemory
        }
        guard LocalAssistFiles.isPresent() else { throw LocalAssistError.modelMissing }
        let model = try LocalAssistFiles.model()
        try LocalAssistFiles.verify(model)
        try Task.checkCancellation()
        let cache = try LocalAssistFiles.root().appendingPathComponent("runtime-cache", isDirectory: true)
        try FileManager.default.createDirectory(at: cache, withIntermediateDirectories: true)
        // Use only the portable CPU backend, including on A15/iOS 18.
        // Model/session memory is released after every explicit generation.
        let config = try EngineConfig(modelPath: model.path, backend: .cpu(threadCount: 2),
                                      maxNumTokens: 1024, cacheDir: cache.path)
        let engine = Engine(engineConfig: config)
        try await engine.initialize()
        try Task.checkCancellation()
        let sampler = try SamplerConfig(topK: 16, topP: 0.95, temperature: 0.2)
        let conversation = try await engine.createConversation(with: ConversationConfig(samplerConfig: sampler, automaticToolCalling: false))
        defer { conversation.close() }

        // The native cancel API is intended for registered streams, not blocking calls.
        // close() drains callbacks before releasing the native handle; no concurrent
        // session or deletion can race with a previous inference.
        let stream = conversation.sendMessageStream(Message(String(prompt.prefix(1600))), maxOutputTokens: 160)
        let deadline = ContinuousClock.now.advanced(by: .seconds(60))
        let timer = Task.detached {
            do { try await Task.sleep(for: .seconds(60)) } catch { return }
            try? conversation.cancel()
        }
        defer { timer.cancel() }
        return try await withTaskCancellationHandler {
            do {
                try Task.checkCancellation()
                var output = ""
                for try await chunk in stream {
                    try Task.checkCancellation()
                    output += chunk.toString
                    if output.utf8.count > 4096 {
                        try? conversation.cancel()
                        throw LocalAssistError.malformed
                    }
                }
                try Task.checkCancellation()
                guard ContinuousClock.now < deadline else { throw LocalAssistError.timedOut }
                return output
            } catch {
                if ContinuousClock.now >= deadline { throw LocalAssistError.timedOut }
                throw error
            }
        } onCancel: {
            try? conversation.cancel()
        }
    }

    static var isAvailable: Bool { true }
}

@MainActor
final class LocalAssistState: ObservableObject {
    @Published private(set) var installed = LocalAssistFiles.isPresent()
    @Published private(set) var busy = false
    @Published var status = "The model is optional; download only when you choose."
    @Published private(set) var summary = ""
    @Published private(set) var replies: [String] = []
    @Published private(set) var rideSuggestion = ""
    @Published private(set) var rideDraftTitle = ""
    @Published private(set) var rideDraftNote = ""
    private var task: Task<Void, Never>?

    func start(_ operation: @escaping @MainActor () async throws -> Void) {
        guard !busy else { return }
        busy = true
        task = Task {
            defer { installed = LocalAssistFiles.isPresent(); busy = false; task = nil }
            do { try await operation() }
            catch is CancellationError { status = "Cancelled." }
            catch {
                // Native error strings might include model response data. Do not display or log them.
                status = Task.isCancelled ? "Cancelled." : (error as? LocalAssistError)?.errorDescription ?? "Local operation failed. Try again when parked."
            }
        }
    }
    func download() {
        guard LocalAssistRuntime.isAvailable else { status = "Runtime unavailable."; return }
        start {
            self.status = "Downloading and verifying the 510 MB model…"
            try await LocalAssistRuntime.shared.download()
            self.status = "Verified. Ready to use in airplane mode."
        }
    }
    func delete() {
        start {
            try await LocalAssistRuntime.shared.delete()
            self.summary = ""; self.replies = []; self.rideSuggestion = ""; self.rideDraftTitle = ""; self.rideDraftNote = ""
            self.status = "Local model, cache and suggestions deleted."
        }
    }
    func cancel() { task?.cancel(); if busy { status = "Cancelling; waiting for native work to stop…" } }
    func run(_ kind: LocalAssistCodec.TaskKind, prompt: String) {
        guard !busy else { return }
        switch kind {
        case .summary: summary = ""
        case .replies: replies = []
        case .ride: rideSuggestion = ""; rideDraftTitle = ""; rideDraftNote = ""
        }
        start {
            self.status = "Loading verified model and generating locally…"
            let raw = try await LocalAssistRuntime.shared.generate(prompt: prompt)
            try Task.checkCancellation()
            switch kind {
            case .summary:
                guard let value = LocalAssistCodec.summary(raw) else { throw LocalAssistError.malformed }
                self.summary = value
            case .replies:
                let values = LocalAssistCodec.replies(raw)
                guard !values.isEmpty else { throw LocalAssistError.malformed }
                self.replies = values
            case .ride:
                guard let value = LocalAssistCodec.ride(raw) else { throw LocalAssistError.malformed }
                self.rideDraftTitle = value.title; self.rideDraftNote = value.note
                self.rideSuggestion = value.title + "\n" + value.note
            }
            self.status = "Generated on-device. Review before sharing; suggestions may be inaccurate."
        }
    }
    func extract(_ input: String) { summary = LocalTextAid.summarize(input); status = "Extractive summary (not AI)." }
}

struct LocalAssistView: View {
    @StateObject private var state = LocalAssistState()
    @Environment(\.scenePhase) private var phase
    @State private var input = ""
    @State private var sender = ""
    @State private var distanceKm = ""
    @State private var movingMinutes = ""
    @State private var reply = ""
    @State private var confirmDownload = false
    @State private var confirmDelete = false
    @State private var confirmApplyRide = false
    private let recordedRide: Bool
    private let onApplyRideDraft: ((String, String) -> Void)?

    init(rideRecord: RideRecord? = nil, onApplyRideDraft: ((String, String) -> Void)? = nil) {
        recordedRide = rideRecord != nil
        self.onApplyRideDraft = onApplyRideDraft
        if let ride = rideRecord {
            _distanceKm = State(initialValue: String(format: "%.2f", ride.distanceMeters / 1000))
            _movingMinutes = State(initialValue: String(Int((ride.movingStatistics.seconds / 60).rounded())))
        }
    }
    var body: some View {
        Form {
            Section("OpenSAB Assist 0.5B v1") {
                Text("The same Apache-2.0 Qwen-based model as Android, running in LiteRT-LM locally on the CPU. No Apple Intelligence required. Download is optional; no prompt is sent to any service.").font(.footnote)
                Text(state.installed ? "Model file present (checksum checked before use)." : "Model not downloaded.")
                if state.installed {
                    Button("Delete model and cache", role: .destructive) { confirmDelete = true }.disabled(state.busy)
                } else {
                    Button("Download verified model (510 MB)") { confirmDownload = true }.disabled(state.busy || !LocalAssistRuntime.isAvailable)
                }
                if !LocalAssistRuntime.isAvailable { Text("This build has no LiteRT-LM runtime. Only extractive assistance is available.").font(.caption) }
                if state.busy {
                    ProgressView()
                    Button("Cancel", role: .cancel) { state.cancel() }
                }
                Text(state.status).font(.caption)
                Link("Model release and license", destination: URL(string: "https://github.com/subenoeva/OpenSAB/releases/tag/assist-model-v1")!)
                Link("Google LiteRT-LM 0.21.0 (Apache-2.0)", destination: URL(string: "https://github.com/google-ai-edge/LiteRT-LM/tree/v0.21.0")!)
            }
            Section("Message assistance") {
                Text("Enter or paste text yourself while parked. At most the first 600 characters are used by the model; other apps' notifications are never read.").font(.caption)
                TextField("Sender (optional)", text: $sender)
                TextEditor(text: $input).frame(minHeight: 100)
                Button("Summarize with local model") { state.run(.summary, prompt: LocalAssistCodec.messagePrompt(.summary, sender: sender, body: input)) }
                    .disabled(!canGenerate || input.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                Button("Suggest quick replies locally") { state.run(.replies, prompt: LocalAssistCodec.messagePrompt(.replies, sender: sender, body: input)) }
                    .disabled(!canGenerate || input.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                Button("Extract key sentences (no model)") { state.extract(input) }.disabled(input.isEmpty || state.busy)
                if !state.summary.isEmpty { Text(state.summary).textSelection(.enabled) }
                ForEach(state.replies, id: \.self) { value in Button(value) { reply = value } }
                Button("I’m riding; I’ll reply when parked.") { reply = "I’m riding; I’ll reply when parked." }
                if !reply.isEmpty { ShareLink(item: reply) { Label("Share selected reply yourself", systemImage: "square.and.arrow.up") } }
            }
            Section("Ride log draft") {
                Text(recordedRide ? "Distance and estimated moving time are filled from this recorded ride. Review the draft before applying it: the model may invent details." : "Enter actual recorded distance and moving time. Review the generated title and note; the model may invent details and never automatically edits your log.").font(.caption)
                TextField("Distance (km)", text: $distanceKm).keyboardType(.decimalPad).disabled(recordedRide)
                TextField("Moving time (minutes)", text: $movingMinutes).keyboardType(.numberPad).disabled(recordedRide)
                Button("Draft ride title and note") {
                    guard let prompt = ridePrompt else { return }
                    state.run(.ride, prompt: prompt)
                }.disabled(!canGenerate || ridePrompt == nil)
                if !state.rideSuggestion.isEmpty {
                    Text(state.rideSuggestion).textSelection(.enabled)
                    if onApplyRideDraft != nil {
                        Button("Apply reviewed title and note…") { confirmApplyRide = true }.disabled(state.busy)
                    }
                }
            }
        }
        .navigationTitle("Local assist")
        .confirmationDialog("Download the 510 MB model from the official OpenSAB release?", isPresented: $confirmDownload, titleVisibility: .visible) {
            Button("Download model") { state.download() }
            Button("Cancel", role: .cancel) {}
        } message: { Text("Use Wi-Fi if your mobile data is limited. Inference after download is fully offline.") }
        .confirmationDialog("Delete downloaded model and cache?", isPresented: $confirmDelete, titleVisibility: .visible) {
            Button("Delete", role: .destructive) { state.delete() }
            Button("Cancel", role: .cancel) {}
        }
        .confirmationDialog("Replace this ride's current title and note with the generated draft?", isPresented: $confirmApplyRide, titleVisibility: .visible) {
            Button("Replace title and note", role: .destructive) { onApplyRideDraft?(state.rideDraftTitle, state.rideDraftNote) }
            Button("Cancel", role: .cancel) {}
        }
        .onChange(of: input) { _, _ in reply = "" }
        .onDisappear { if state.busy { state.cancel() } }
        .onChange(of: phase) { _, newPhase in if newPhase == .background, state.busy { state.cancel() } }
    }
    private var canGenerate: Bool { state.installed && !state.busy && LocalAssistRuntime.isAvailable }
    private var ridePrompt: String? {
        guard let distance = Double(distanceKm.replacingOccurrences(of: ",", with: ".")), let duration = Int(movingMinutes) else { return nil }
        return LocalAssistCodec.ridePrompt(distanceKm: distance, movingMinutes: duration, language: Locale.current.language.languageCode?.identifier ?? "en")
    }
}

enum LocalTextAid {
    static func summarize(_ input: String) -> String {
        let text = String(input.prefix(12_000))
        let tokenizer = NLTokenizer(unit: .sentence); tokenizer.string = text
        var sentences: [String] = []
        tokenizer.enumerateTokens(in: text.startIndex..<text.endIndex) { range, _ in
            let sentence = text[range].trimmingCharacters(in: .whitespacesAndNewlines)
            if !sentence.isEmpty { sentences.append(sentence) }
            return sentences.count < 3
        }
        return sentences.joined(separator: " ")
    }
}
