// SPDX-License-Identifier: GPL-3.0-or-later
import Charts
import CoreLocation
import MapKit
import SwiftUI
import UIKit

@MainActor
final class RideLog: NSObject, ObservableObject, @preconcurrency CLLocationManagerDelegate {
    @Published private(set) var records: [RideRecord] = []
    @Published private(set) var active: RideRecord?
    @Published private(set) var message = "No recording. Start and stop only while parked."
    private let manager = CLLocationManager()
    private var startPending = false
    private var lastSave = Date.distantPast
    private var loadFailed = false

    override init() {
        super.init()
        Self.clearStaleExports()
        manager.delegate = self
        manager.desiredAccuracy = kCLLocationAccuracyBest
        manager.distanceFilter = 5
        manager.activityType = .automotiveNavigation
        do { records = try Self.archive().loadRecords() }
        catch { loadFailed = true; message = "Saved rides could not be loaded. Existing data was not modified." }
    }
    private static func clearStaleExports() {
        let directory = FileManager.default.temporaryDirectory
        guard let items = try? FileManager.default.contentsOfDirectory(at: directory, includingPropertiesForKeys: nil) else { return }
        for item in items {
            let name = item.deletingPathExtension().lastPathComponent
            let isRide = name.hasPrefix("ride-") && ["gpx", "geojson", "csv"].contains(item.pathExtension)
                && UUID(uuidString: String(name.dropFirst(5))) != nil
            let isPostcard = name.hasPrefix("OpenSAB-ride-") && item.pathExtension == "png"
                && UUID(uuidString: String(name.dropFirst(13))) != nil
            if isRide || isPostcard { try? FileManager.default.removeItem(at: item) }
        }
    }
    static func archive() throws -> RideArchive {
        var directory = try FileManager.default.url(for: .applicationSupportDirectory, in: .userDomainMask, appropriateFor: nil, create: true)
        directory.appendPathComponent("OpenSAB", isDirectory: true)
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        var values = URLResourceValues()
        values.isExcludedFromBackup = true
        try directory.setResourceValues(values)
        return RideArchive(directory: directory)
    }
    private func checkpoint() {
        guard let active, !loadFailed else { return }
        do {
            try Self.archive().saveCheckpoint(active)
            lastSave = Date()
        } catch { message = "Unable to checkpoint ride locally: " + error.localizedDescription }
    }
    func start() {
        guard active == nil, !startPending, !loadFailed else { return }
        startPending = true
        switch manager.authorizationStatus {
        case .notDetermined: manager.requestWhenInUseAuthorization()
        case .authorizedWhenInUse, .authorizedAlways: begin()
        default: startPending = false; message = "Location permission is required to record."
        }
    }
    private func begin() {
        guard startPending, active == nil else { return }
        startPending = false
        let ride = RideRecord(start: Date())
        do { try Self.archive().saveCheckpoint(ride) }
        catch { message = "Unable to create ride checkpoint: " + error.localizedDescription; return }
        active = ride
        lastSave = Date()
        // User initiated recording in the foreground; no Always authorization.
        manager.allowsBackgroundLocationUpdates = true
        manager.showsBackgroundLocationIndicator = true
        manager.pausesLocationUpdatesAutomatically = false
        manager.startUpdatingLocation()
        message = "Recording locally. Stop when parked."
    }
    func stop() {
        startPending = false
        manager.stopUpdatingLocation()
        manager.allowsBackgroundLocationUpdates = false
        if var ride = active {
            ride.end = ride.end ?? Date()
            // Retain the in-memory record until its archive write succeeds, so
            // Stop and save can retry even after a storage failure.
            active = ride
            do {
                let archive = try Self.archive()
                try archive.saveCheckpoint(ride)
                let updated = [ride] + records.filter { $0.id != ride.id }
                try archive.saveRecords(updated)
                records = updated
                active = nil
                message = "Ride saved on this device."
                try archive.clearCheckpoint()
            } catch { message = "Unable to finish saving locally: " + error.localizedDescription }
        }
    }
    func delete(_ id: UUID) {
        guard !loadFailed else { return }
        do {
            let archive = try Self.archive()
            if active == nil { try archive.clearCheckpoint() }
            let updated = records.filter { $0.id != id }
            try archive.saveRecords(updated)
            records = updated
        } catch { message = "Unable to delete ride locally: " + error.localizedDescription }
    }
    // Saved-record operations are intentionally disabled during recording.
    private func replaceLibrary(_ updated: [RideRecord]) {
        guard !loadFailed, active == nil, !startPending else { return }
        do {
            let archive = try Self.archive()
            try archive.clearCheckpoint()
            try archive.saveRecords(updated)
            records = updated
            message = "Saved rides updated locally."
        } catch { message = "Unable to update saved rides: " + error.localizedDescription }
    }
    func edit(_ id: UUID, name: String, notes: String) {
        guard let index = records.firstIndex(where: { $0.id == id }) else { return }
        var updated = records
        updated[index].name = name.isEmpty ? nil : String(name.prefix(120))
        updated[index].notes = notes.isEmpty ? nil : String(notes.prefix(4000))
        replaceLibrary(updated)
    }
    func merge(_ ids: Set<UUID>) {
        let selected = records.filter { ids.contains($0.id) }
        guard selected.count == ids.count, let merged = RideRecord.merged(selected) else {
            message = "Merge requires completed, non-overlapping rides with track points (up to 100,000 total)."; return
        }
        replaceLibrary(([merged] + records.filter { !ids.contains($0.id) }).sorted { $0.start > $1.start })
    }
    func oldRideCount(days: Int) -> Int {
        guard days > 0 else { return 0 }
        let cutoff = Date().addingTimeInterval(-Double(days) * 86400)
        return records.filter { ($0.end ?? $0.start) < cutoff }.count
    }
    func removeOldRides(days: Int) {
        guard days > 0 else { return }
        let cutoff = Date().addingTimeInterval(-Double(days) * 86400)
        replaceLibrary(records.filter { ($0.end ?? $0.start) >= cutoff })
    }
    func locationManagerDidChangeAuthorization(_ manager: CLLocationManager) {
        switch manager.authorizationStatus {
        case .authorizedWhenInUse, .authorizedAlways: if startPending { begin() }
        case .denied, .restricted: if active != nil { stop() }; startPending = false; message = "Location permission denied."
        default: break
        }
    }
    func locationManager(_ manager: CLLocationManager, didUpdateLocations locations: [CLLocation]) {
        guard var ride = active, ride.end == nil else { return }
        for loc in locations where loc.horizontalAccuracy >= 0 && loc.horizontalAccuracy <= 65 && abs(loc.timestamp.timeIntervalSinceNow) < 30 {
            _ = ride.append(RidePoint(latitude: loc.coordinate.latitude, longitude: loc.coordinate.longitude,
                                      altitude: loc.verticalAccuracy >= 0 ? loc.altitude : ride.points.last?.altitude ?? 0,
                                      timestamp: loc.timestamp))
        }
        active = ride
        if Date().timeIntervalSince(lastSave) >= 5 { checkpoint() }
        if ride.points.count >= 100_000 { stop(); message = "Recording limit reached; ride saved." }
    }
    func locationManager(_ manager: CLLocationManager, didFailWithError error: Error) {
        message = "Location update unavailable: " + error.localizedDescription
        checkpoint()
    }
}

struct RideLogView: View {
    @ObservedObject var log: RideLog
    @ObservedObject var discovery: ClusterDiscovery
    @AppStorage("rideRetentionDays") private var retentionDays = 0
    @State private var selection: Set<UUID> = []
    @State private var editing: RideRecord?
    @State private var editName = ""
    @State private var editNotes = ""
    @State private var confirmMerge = false
    @State private var confirmCleanup = false
    var body: some View {
        List {
            Section("Record") {
                Text(log.message).font(.footnote)
                if let active = log.active {
                    Text(String(format: "%.2f km • %d points", active.distanceMeters / 1000, active.points.count))
                    Button("Stop and save", role: .destructive) { log.stop() }
                } else { Button("Start ride recording") { log.start() } }
            }
            Section("Saved on iPhone") {
                ForEach(log.records) { ride in
                    NavigationLink {
                        RideDetailView(record: ride, discovery: discovery, onApplyDraft: { title, note in
                            log.edit(ride.id, name: title, notes: note)
                        })
                    } label: {
                        VStack(alignment: .leading) {
                            if let name = ride.name { Text(name).font(.headline) }
                            Text(ride.start, style: .date)
                            Text(String(format: "%.2f km • %.0f min", ride.distanceMeters / 1000, ride.duration / 60)).font(.caption)
                        }
                    }
                    .contextMenu {
                        Button("Edit name and notes") {
                            editName = ride.name ?? ""; editNotes = ride.notes ?? ""; editing = ride
                        }.disabled(log.active != nil)
                        Button(selection.contains(ride.id) ? "Remove from merge selection" : "Select for merge") {
                            if selection.contains(ride.id) { selection.remove(ride.id) } else { selection.insert(ride.id) }
                        }.disabled(log.active != nil)
                    }
                    .listRowBackground(selection.contains(ride.id) ? Color.accentColor.opacity(0.12) : Color.clear)
                }.onDelete { offsets in
                    let ids = offsets.compactMap { log.records.indices.contains($0) ? log.records[$0].id : nil }
                    ids.forEach { log.delete($0); selection.remove($0) }
                }
            }
            Section("Ride library") {
                Text("Touch and hold a saved ride to edit notes or select for merge.").font(.caption)
                Button("Merge selected rides (\(selection.count))") { confirmMerge = true }
                    .disabled(selection.count < 2 || log.active != nil)
                Button("Clear selection") { selection.removeAll() }.disabled(selection.isEmpty)
                Picker("Retention period", selection: $retentionDays) {
                    Text("Keep forever").tag(0)
                    Text("30 days").tag(30)
                    Text("90 days").tag(90)
                    Text("365 days").tag(365)
                }
                Text("Retention is applied only when you approve a cleanup. No silent deletion.").font(.caption)
                Button("Clean up \(log.oldRideCount(days: retentionDays)) old rides", role: .destructive) { confirmCleanup = true }
                    .disabled(retentionDays == 0 || log.oldRideCount(days: retentionDays) == 0 || log.active != nil)
            }
        }.navigationTitle("Rides")
        .sheet(item: $editing) { ride in
            NavigationStack {
                Form {
                    TextField("Ride name", text: $editName)
                    TextField("Notes / weather observations", text: $editNotes, axis: .vertical).lineLimit(4...8)
                }.navigationTitle("Edit ride")
                    .toolbar {
                        ToolbarItem(placement: .cancellationAction) { Button("Cancel") { editing = nil } }
                        ToolbarItem(placement: .confirmationAction) {
                            Button("Save") { log.edit(ride.id, name: editName, notes: editNotes); editing = nil }
                                .disabled(log.active != nil)
                        }
                    }
            }
        }
        .confirmationDialog("Replace selected rides with one merged ride?", isPresented: $confirmMerge, titleVisibility: .visible) {
            Button("Merge and replace originals", role: .destructive) { log.merge(selection); selection.removeAll() }
        } message: {
            Text("GPS points and notes are retained. Unrecorded gaps remain separate. The original ride entries are replaced.")
        }
        .confirmationDialog("Permanently delete old saved rides?", isPresented: $confirmCleanup, titleVisibility: .visible) {
            Button("Delete old rides", role: .destructive) { log.removeOldRides(days: retentionDays); selection.removeAll() }
        } message: {
            Text("Only completed records older than your retention period are removed. This cannot be undone.")
        }
    }
}

struct RideDetailView: View {
    let record: RideRecord
    @ObservedObject var discovery: ClusterDiscovery
    var onApplyDraft: ((String, String) -> Void)? = nil
    @State private var trim: Double = 500
    @State private var format: RideRecord.Format = .gpx
    @State private var shareURL: URL?
    @State private var error = ""
    @State private var satellite = false
    @State private var terrain = false
    @State private var camera: MapCameraPosition = .automatic
    @State private var zonesLoaded = false
    @State private var replay = 0
    @State private var replaying = false
    @State private var privacyZones: [RideRecord.PrivacyZone] = []
    @State private var zoneLat = ""
    @State private var zoneLon = ""
    @State private var zoneRadius = 300.0
    @State private var postcardURL: URL?
    var body: some View {
        List {
            if record.points.count > 1 {
                Map(position: $camera) {
                    ForEach(Array(record.trackSegments.enumerated()), id: \.offset) { item in
                        if item.element.count > 1 {
                            MapPolyline(coordinates: item.element.map { CLLocationCoordinate2D(latitude: $0.latitude, longitude: $0.longitude) })
                                .stroke(.blue, lineWidth: 4)
                        }
                    }
                    if record.points.indices.contains(replay) {
                        let point = record.points[replay]
                        Marker("Replay", coordinate: CLLocationCoordinate2D(latitude: point.latitude, longitude: point.longitude)).tint(.orange)
                    }
                }.mapStyle(satellite ? .hybrid(elevation: .realistic) : .standard(elevation: .realistic)).frame(height: 260)
                Toggle("Satellite map", isOn: $satellite)
                Toggle("Tilted terrain (map coverage varies)", isOn: $terrain)
                    .onChange(of: terrain) { _, enabled in
                        guard enabled, let point = record.points.first else { camera = .automatic; return }
                        camera = .camera(MapCamera(centerCoordinate: CLLocationCoordinate2D(latitude: point.latitude, longitude: point.longitude),
                                                   distance: 1800, heading: 0, pitch: 60))
                    }
                Button("Fit entire route") { terrain = false; camera = .automatic }
                HStack {
                    Button(replaying ? "Pause replay" : "Play replay") {
                        if !replaying && replay == record.points.count - 1 { replay = 0 }
                        replaying.toggle()
                    }
                    Slider(value: Binding(get: { Double(replay) }, set: { replay = Int($0) }), in: 0...Double(record.points.count - 1), step: 1)
                }
                Text("Replay is a point-by-point visual preview, not recorded video.").font(.caption)
                if record.points.indices.contains(replay) {
                    Text(record.points[replay].timestamp, style: .time).font(.caption.monospacedDigit())
                }
                Chart(Array(record.points.enumerated()).filter { $0.offset % max(1, record.points.count / 500) == 0 }, id: \.offset) { sample in
                    LineMark(x: .value("Point", sample.offset), y: .value("Elevation (m)", sample.element.altitude))
                }.frame(height: 160)
            }
            Section("Ride summary") {
                NavigationLink("Draft title and notes with local AI") {
                    LocalAssistView(rideRecord: record, onApplyRideDraft: onApplyDraft)
                }
                if let name = record.name { Text(name).font(.headline) }
                if let notes = record.notes, !notes.isEmpty { Text(notes).font(.caption) }
                if record.excludedGapSeconds != nil { Text("Combined ride; unrecorded gaps excluded from duration and distance.").font(.caption) }
                Text(String(format: "%.2f km", record.distanceMeters / 1000))
                Text(String(format: "%.0f minutes", record.duration / 60))
                Text(String(format: "Approximate elevation gain %.0f m", record.elevationGain))
                let moving = record.movingStatistics
                if let average = moving.averageKmh, let fastest = moving.fastestKmh {
                    Text(String(format: "Observed moving time %.1f min", moving.seconds / 60))
                    Text(String(format: "Estimated moving average %.1f km/h", average))
                    Text(String(format: "Estimated fastest interval %.1f km/h", fastest))
                    Text("GPS interval estimates exclude long gaps. Not vehicle speed, lean telemetry or safety measurements.").font(.caption)
                }
                Text("Observed GPS direction changes ≥45°: \(record.observedDirectionChanges)")
                Text("A coarse route estimate, not a count of actual road curves or measured lean.").font(.caption)
                if discovery.projectionGranted {
                    Button("Show summary on TFT while parked") {
                        discovery.showInfoCard(header: "Ride", line1: String(format: "%.1f km", record.distanceMeters / 1000), line2: String(format: "%.0f min", record.duration / 60))
                    }
                }
            }
            if !record.kilometerSplits.isEmpty {
                Section("Kilometre splits") {
                    ForEach(record.kilometerSplits) { split in
                        Text(String(format: "%.2f km • %02d:%02d", split.distanceKm, Int(split.seconds)/60, Int(split.seconds)%60))
                    }
                }
            }
            Section("Saved privacy zones (all exports)") {
                TextField("Latitude", text: $zoneLat).keyboardType(.numbersAndPunctuation)
                TextField("Longitude", text: $zoneLon).keyboardType(.numbersAndPunctuation)
                Stepper("Radius \(Int(zoneRadius)) m", value: $zoneRadius, in: 100...3000, step: 100)
                Button("Add zone") {
                    guard let lat = Double(zoneLat), let lon = Double(zoneLon), (-90...90).contains(lat), (-180...180).contains(lon) else { error = "Invalid coordinate."; return }
                    let next = privacyZones + [.init(center: RidePoint(latitude: lat, longitude: lon, altitude: 0, timestamp: record.start), radiusMeters: zoneRadius)]
                    if saveZones(next) { zoneLat = ""; zoneLon = "" }
                }
                .disabled(!zonesLoaded)
                ForEach(Array(privacyZones.enumerated()), id: \.offset) { item in
                    Text("Zone \(item.offset + 1): \(Int(item.element.radiusMeters)) m")
                }.onDelete { offsets in
                    var next = privacyZones
                    next.remove(atOffsets: offsets)
                    _ = saveZones(next)
                }
                if !zonesLoaded { Text("Exports disabled until saved privacy settings can be loaded.") }
            }
            Section("Export") {
                Picker("Format", selection: $format) {
                    ForEach(RideRecord.Format.allCases, id: \.self) { Text($0.rawValue.uppercased()).tag($0) }
                }
                Stepper("Hide points within \(Int(trim)) m of endpoints", value: $trim, in: 0...3000, step: 100)
                Text("Endpoint trimming does not guarantee anonymity. Review exported locations before sharing.").font(.caption)
                Button("Prepare export") {
                    guard zonesLoaded else { return }
                    removeShare()
                    do {
                        let selected = record.exportSegments(trimMeters: trim, zones: privacyZones)
                        guard !selected.isEmpty else { error = "No route points remain after privacy trimming."; return }
                        let url = FileManager.default.temporaryDirectory.appendingPathComponent("ride-\(UUID().uuidString).\(format.rawValue)")
                        try record.export(format, trimMeters: trim, zones: privacyZones).write(to: url, options: [.atomic, .completeFileProtection])
                        shareURL = url; error = ""
                    } catch { self.error = error.localizedDescription }
                }
                .disabled(!zonesLoaded)
                if let shareURL { ShareLink(item: shareURL) { Label("Share prepared file", systemImage: "square.and.arrow.up") } }
                Button("Prepare private-trimmed ride postcard") {
                    let segments = record.exportSegments(trimMeters: trim, zones: privacyZones)
                    guard zonesLoaded, !segments.isEmpty else { error = "No route points remain after privacy trimming."; return }
                    removeShare()
                    let visibleDistance = segments.reduce(0.0) { distance, points in
                        distance + zip(points, points.dropFirst()).reduce(0.0) { $0 + $1.0.distance(to: $1.1) }
                    }
                    let visibleDuration = segments.reduce(0.0) { duration, points in
                        duration + (points.last?.timestamp.timeIntervalSince(points.first?.timestamp ?? record.start) ?? 0)
                    }
                    let renderer = ImageRenderer(content: RidePostcard(segments: segments, distance: visibleDistance, duration: visibleDuration))
                    renderer.scale = 2
                    if let data = renderer.uiImage?.pngData() {
                        do {
                            if let postcardURL { try? FileManager.default.removeItem(at: postcardURL) }
                            let url = FileManager.default.temporaryDirectory.appendingPathComponent("OpenSAB-ride-\(UUID().uuidString).png")
                            try data.write(to: url, options: [.atomic, .completeFileProtection])
                            postcardURL = url
                        } catch { self.error = error.localizedDescription }
                    }
                }
                .disabled(!zonesLoaded)
                if let postcardURL { ShareLink(item: postcardURL) { Label("Share postcard", systemImage: "photo") } }
                if !error.isEmpty { Text(error).foregroundStyle(.red) }
            }
        }.navigationTitle("Ride")
        .task {
            do { privacyZones = try RideLog.archive().loadZones(); zonesLoaded = true }
            catch { zonesLoaded = false; error = "Unable to load saved privacy zones; no export was prepared." }
        }
        .onChange(of: trim) { _, _ in removeShare() }
        .onChange(of: format) { _, _ in removeShare() }
        .onDisappear { replaying = false; removeShare() }
        .task(id: replaying) {
            while replaying && !Task.isCancelled {
                guard replay < record.points.count - 1 else { replaying = false; return }
                do { try await Task.sleep(for: .milliseconds(250)) } catch { return }
                replay += 1
            }
        }
    }
    private func saveZones(_ zones: [RideRecord.PrivacyZone]) -> Bool {
        guard zonesLoaded else { return false }
        removeShare()
        do {
            try RideLog.archive().saveZones(zones)
            privacyZones = zones
            error = ""
            return true
        } catch { self.error = error.localizedDescription; return false }
    }
    private func removeShare() {
        if let shareURL { try? FileManager.default.removeItem(at: shareURL) }
        shareURL = nil
        if let postcardURL { try? FileManager.default.removeItem(at: postcardURL) }
        postcardURL = nil
    }
}

struct RidePostcard: View {
    let segments: [[RidePoint]]
    let distance: Double
    let duration: Double
    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            Text("OpenSAB • Ride").font(.title.bold())
            Canvas { context, size in
                let points = segments.flatMap { $0 }
                guard let minLat = points.map(\.latitude).min(), let maxLat = points.map(\.latitude).max(),
                      let minLon = points.map(\.longitude).min(), let maxLon = points.map(\.longitude).max() else { return }
                // Fit a schematic trace, without map labels or exact coordinates.
                let range = max(0.000001, max(maxLat-minLat, maxLon-minLon))
                let scale = Double(min(size.width-20, size.height-20)) / range
                for segment in segments {
                    var path = Path()
                    for (i, point) in segment.enumerated() {
                        let position = CGPoint(x: CGFloat(10 + (point.longitude-minLon)*scale),
                                               y: CGFloat(10 + (maxLat-point.latitude)*scale))
                        if i == 0 { path.move(to: position) } else { path.addLine(to: position) }
                    }
                    context.stroke(path, with: .color(.cyan), style: StrokeStyle(lineWidth: 3, lineCap: .round, lineJoin: .round))
                }
            }.frame(width: 300, height: 240)
            Text(String(format: "%.1f km   •   %.0f min", distance / 1000, duration / 60)).font(.title2.monospacedDigit())
            Text("Visible route estimate • endpoints / selected zones removed").font(.caption)
        }.padding(24).frame(width: 360).foregroundStyle(.white).background(Color.black)
    }
}
