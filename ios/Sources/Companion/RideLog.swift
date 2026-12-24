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
        manager.delegate = self
        manager.desiredAccuracy = kCLLocationAccuracyBest
        manager.distanceFilter = 5
        manager.activityType = .automotiveNavigation
        do {
            let url = try fileURL()
            if FileManager.default.fileExists(atPath: url.path) {
                let saved = try JSONDecoder().decode([RideRecord].self, from: Data(contentsOf: url))
                records = saved.map { item in
                    var item = item
                    if item.end == nil { item.end = item.points.last?.timestamp ?? item.start }
                    return item
                }
            }
        } catch { loadFailed = true; message = "Saved rides could not be loaded. Existing data was not modified." }
    }
    private func fileURL() throws -> URL {
        var directory = try FileManager.default.url(for: .applicationSupportDirectory, in: .userDomainMask, appropriateFor: nil, create: true)
        directory.appendPathComponent("OpenSAB", isDirectory: true)
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        var values = URLResourceValues()
        values.isExcludedFromBackup = true
        try directory.setResourceValues(values)
        return directory.appendingPathComponent("rides.json")
    }
    private func save() {
        guard !loadFailed else { return }
        do {
            let data = try JSONEncoder().encode(records + (active.map { [$0] } ?? []))
            try data.write(to: fileURL(), options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
            lastSave = Date()
        } catch { message = "Unable to save ride locally: " + error.localizedDescription }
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
        active = RideRecord(start: Date())
        // User initiated recording in the foreground; no Always authorization.
        manager.allowsBackgroundLocationUpdates = true
        manager.showsBackgroundLocationIndicator = true
        manager.pausesLocationUpdatesAutomatically = false
        manager.startUpdatingLocation()
        message = "Recording locally. Stop when parked."
        save()
    }
    func stop() {
        startPending = false
        manager.stopUpdatingLocation()
        manager.allowsBackgroundLocationUpdates = false
        if var ride = active {
            ride.end = Date()
            records.insert(ride, at: 0)
            active = nil
            message = "Ride saved on this device."
            save()
        }
    }
    func delete(_ id: UUID) {
        records.removeAll { $0.id == id }
        save()
    }
    func locationManagerDidChangeAuthorization(_ manager: CLLocationManager) {
        switch manager.authorizationStatus {
        case .authorizedWhenInUse, .authorizedAlways: if startPending { begin() }
        case .denied, .restricted: if active != nil { stop() }; startPending = false; message = "Location permission denied."
        default: break
        }
    }
    func locationManager(_ manager: CLLocationManager, didUpdateLocations locations: [CLLocation]) {
        guard var ride = active else { return }
        for loc in locations where loc.horizontalAccuracy >= 0 && loc.horizontalAccuracy <= 65 && abs(loc.timestamp.timeIntervalSinceNow) < 30 {
            _ = ride.append(RidePoint(latitude: loc.coordinate.latitude, longitude: loc.coordinate.longitude,
                                      altitude: loc.verticalAccuracy >= 0 ? loc.altitude : ride.points.last?.altitude ?? 0,
                                      timestamp: loc.timestamp))
        }
        active = ride
        if Date().timeIntervalSince(lastSave) >= 15 { save() }
        if ride.points.count >= 100_000 { stop(); message = "Recording limit reached; ride saved." }
    }
    func locationManager(_ manager: CLLocationManager, didFailWithError error: Error) {
        message = "Location update unavailable: " + error.localizedDescription
    }
}

struct RideLogView: View {
    @ObservedObject var log: RideLog
    @ObservedObject var discovery: ClusterDiscovery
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
                        RideDetailView(record: ride, discovery: discovery)
                    } label: {
                        VStack(alignment: .leading) {
                            Text(ride.start, style: .date)
                            Text(String(format: "%.2f km • %.0f min", ride.distanceMeters / 1000, ride.duration / 60)).font(.caption)
                        }
                    }
                }.onDelete { offsets in
                    let ids = offsets.compactMap { log.records.indices.contains($0) ? log.records[$0].id : nil }
                    ids.forEach { log.delete($0) }
                }
            }
        }.navigationTitle("Rides")
    }
}

struct RideDetailView: View {
    let record: RideRecord
    @ObservedObject var discovery: ClusterDiscovery
    @State private var trim: Double = 500
    @State private var format: RideRecord.Format = .gpx
    @State private var shareURL: URL?
    @State private var error = ""
    @State private var satellite = false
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
                Map {
                    MapPolyline(coordinates: record.points.map { CLLocationCoordinate2D(latitude: $0.latitude, longitude: $0.longitude) })
                        .stroke(.blue, lineWidth: 4)
                    if record.points.indices.contains(replay) {
                        let point = record.points[replay]
                        Marker("Replay", coordinate: CLLocationCoordinate2D(latitude: point.latitude, longitude: point.longitude)).tint(.orange)
                    }
                }.mapStyle(satellite ? .hybrid(elevation: .realistic) : .standard(elevation: .realistic)).frame(height: 260)
                Toggle("Satellite map", isOn: $satellite)
                HStack {
                    Button(replaying ? "Pause replay" : "Play replay") { replaying.toggle() }
                    Slider(value: Binding(get: { Double(replay) }, set: { replay = Int($0) }), in: 0...Double(record.points.count - 1), step: 1)
                }
                Text("Replay is a point-by-point visual preview, not recorded video.").font(.caption)
                Chart(Array(record.points.enumerated()).filter { $0.offset % max(1, record.points.count / 500) == 0 }, id: \.offset) { sample in
                    LineMark(x: .value("Point", sample.offset), y: .value("Elevation (m)", sample.element.altitude))
                }.frame(height: 160)
            }
            Section("Ride summary") {
                Text(String(format: "%.2f km", record.distanceMeters / 1000))
                Text(String(format: "%.0f minutes", record.duration / 60))
                Text(String(format: "Approximate elevation gain %.0f m", record.elevationGain))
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
            Section("Export privacy zones (this export)") {
                TextField("Latitude", text: $zoneLat).keyboardType(.numbersAndPunctuation)
                TextField("Longitude", text: $zoneLon).keyboardType(.numbersAndPunctuation)
                Stepper("Radius \(Int(zoneRadius)) m", value: $zoneRadius, in: 100...3000, step: 100)
                Button("Add zone") {
                    guard let lat = Double(zoneLat), let lon = Double(zoneLon), (-90...90).contains(lat), (-180...180).contains(lon) else { error = "Invalid coordinate."; return }
                    privacyZones.append(.init(center: RidePoint(latitude: lat, longitude: lon, altitude: 0, timestamp: record.start), radiusMeters: zoneRadius))
                    zoneLat = ""; zoneLon = ""; removeShare()
                }
                ForEach(Array(privacyZones.enumerated()), id: \.offset) { item in
                    Text("Zone \(item.offset + 1): \(Int(item.element.radiusMeters)) m")
                }.onDelete { privacyZones.remove(atOffsets: $0); removeShare() }
            }
            Section("Export") {
                Picker("Format", selection: $format) {
                    ForEach(RideRecord.Format.allCases, id: \.self) { Text($0.rawValue.uppercased()).tag($0) }
                }
                Stepper("Hide points within \(Int(trim)) m of endpoints", value: $trim, in: 0...3000, step: 100)
                Text("Endpoint trimming does not guarantee anonymity. Review exported locations before sharing.").font(.caption)
                Button("Prepare export") {
                    do {
                        let url = FileManager.default.temporaryDirectory.appendingPathComponent("ride-\(UUID().uuidString).\(format.rawValue)")
                        try record.export(format, trimMeters: trim, zones: privacyZones).write(to: url, options: .atomic)
                        shareURL = url; error = ""
                    } catch { self.error = error.localizedDescription }
                }
                if let shareURL { ShareLink(item: shareURL) { Label("Share prepared file", systemImage: "square.and.arrow.up") } }
                Button("Prepare private-trimmed ride postcard") {
                    let segments = record.exportSegments(trimMeters: trim, zones: privacyZones)
                    let renderer = ImageRenderer(content: RidePostcard(segments: segments, distance: record.distanceMeters, duration: record.duration))
                    renderer.scale = 2
                    if let data = renderer.uiImage?.pngData() {
                        do {
                            if let postcardURL { try? FileManager.default.removeItem(at: postcardURL) }
                            let url = FileManager.default.temporaryDirectory.appendingPathComponent("OpenSAB-ride-\(UUID().uuidString).png")
                            try data.write(to: url, options: .atomic)
                            postcardURL = url
                        } catch { self.error = error.localizedDescription }
                    }
                }
                if let postcardURL { ShareLink(item: postcardURL) { Label("Share postcard", systemImage: "photo") } }
                if !error.isEmpty { Text(error).foregroundStyle(.red) }
            }
        }.navigationTitle("Ride")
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
            Text("Schematic route • endpoints / selected zones removed").font(.caption)
        }.padding(24).frame(width: 360).foregroundStyle(.white).background(Color.black)
    }
}
