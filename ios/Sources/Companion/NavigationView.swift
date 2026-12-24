// SPDX-License-Identifier: GPL-3.0-or-later
import CoreLocation
import MapKit
import SwiftUI

@MainActor
final class RoutePlanner: NSObject, ObservableObject, @preconcurrency CLLocationManagerDelegate {
    @Published var query = ""
    @Published private(set) var results: [MKMapItem] = []
    @Published private(set) var route: MKRoute?
    @Published private(set) var destination: MKMapItem?
    @Published private(set) var message = "Search for a destination while parked."
    @Published private(set) var busy = false
    @Published private(set) var guiding = false
    @Published private(set) var guidance = ""
    @Published private(set) var remainingDistance = ""
    private var guideLegs: [RouteLeg] = []
    @Published private(set) var tripRemaining = ""
    @Published private(set) var maneuver: RouteProgress.Maneuver = .unknown
    @Published private(set) var rerouting = false
    @Published private(set) var hasReliableGuidance = false
    @Published var autoReroute = UserDefaults.standard.object(forKey: "navigation.autoReroute") as? Bool ?? true {
        didSet { UserDefaults.standard.set(autoReroute, forKey: "navigation.autoReroute") }
    }
    @Published var metricUnits = UserDefaults.standard.object(forKey: "navigation.metricUnits") as? Bool ?? true {
        didSet { UserDefaults.standard.set(metricUnits, forKey: "navigation.metricUnits") }
    }
    @Published var showOnTFT = false
    private var tracker = RouteProgress.Tracker()
    private var lastValidFix = Date.distantPast
    private var lastRerouteRequest = Date.distantPast
    private var watchdog: Task<Void, Never>?
    private var rerouteDirections: MKDirections?
    private var onGuidance: ((String, String) -> Void)?
    private var lastGuidanceTime = Date.distantPast
    private let location = CLLocationManager()
    private var pending: MKMapItem?
    private var directions: MKDirections?
    private var searchRevision = 0

    override init() { super.init(); location.delegate = self; location.desiredAccuracy = kCLLocationAccuracyHundredMeters }
    func search() async {
        let text = query.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !text.isEmpty, !busy, !guiding else { return }
        busy = true; searchRevision += 1
        let revision = searchRevision
        let request = MKLocalSearch.Request()
        request.naturalLanguageQuery = text
        if let l = location.location { request.region = MKCoordinateRegion(center: l.coordinate, latitudinalMeters: 50_000, longitudinalMeters: 50_000) }
        defer { if revision == searchRevision { busy = false } }
        do {
            let response = try await MKLocalSearch(request: request).start()
            guard revision == searchRevision else { return }
            results = response.mapItems; message = results.isEmpty ? "No results." : "Select a destination."
        } catch { guard revision == searchRevision else { return }; message = error.localizedDescription }
    }
    func select(_ item: MKMapItem) {
        guard !busy, !guiding else { return }
        stopGuidance()
        destination = item; route = nil; pending = item; busy = true
        switch location.authorizationStatus {
        case .notDetermined: location.requestWhenInUseAuthorization()
        case .authorizedAlways, .authorizedWhenInUse: location.requestLocation()
        default: pending = nil; busy = false; message = "Allow location for current-position routing, or open Apple Maps."
        }
    }
    func reset() {
        stopGuidance()
        searchRevision += 1
        directions?.cancel(); directions = nil; pending = nil
        route = nil; destination = nil; busy = false; message = "Search for a destination while parked."
    }
    func locationManagerDidChangeAuthorization(_ manager: CLLocationManager) {
        if guiding, manager.authorizationStatus == .denied || manager.authorizationStatus == .restricted {
            publishUncertain("Location permission revoked")
            stopGuidance()
            message = "Location permission revoked. Re-enable it before restarting guidance."
        }
        guard pending != nil else { return }
        switch manager.authorizationStatus {
        case .authorizedAlways, .authorizedWhenInUse: manager.requestLocation()
        case .denied, .restricted: pending = nil; busy = false; message = "Location permission denied."
        default: break
        }
    }
    func locationManager(_ manager: CLLocationManager, didUpdateLocations locations: [CLLocation]) {
        if guiding {
            if let fix = locations.last { updateGuidance(fix) }
            return
        }
        guard let end = pending, let current = locations.last else { return }
        pending = nil
        guard CLLocationCoordinate2DIsValid(current.coordinate),
              current.horizontalAccuracy >= 0, current.horizontalAccuracy <= 100,
              abs(current.timestamp.timeIntervalSinceNow) <= 30 else {
            busy = false; message = "Current location is uncertain. Try again outdoors."
            return
        }
        let request = MKDirections.Request()
        request.source = MKMapItem(placemark: MKPlacemark(coordinate: current.coordinate))
        request.destination = end; request.transportType = .automobile
        let task = MKDirections(request: request); directions = task
        message = "Calculating driving route…"
        Task {
            do {
                let response = try await task.calculate()
                guard directions === task else { return }
                route = response.routes.first
                message = route == nil ? "No route available." : "Route preview. Start OpenSAB guidance or open Apple Maps."
            } catch { if directions === task { message = error.localizedDescription } }
            if directions === task { busy = false; directions = nil }
        }
    }
    func locationManager(_ manager: CLLocationManager, didFailWithError error: Error) {
        if guiding { publishUncertain("GPS unavailable") }
        pending = nil; busy = false; message = error.localizedDescription
    }

    private func legs(for route: MKRoute) -> [RouteLeg] {
        route.steps.compactMap { step in
            let count = step.polyline.pointCount
            guard count > 1 else { return nil }
            var coordinates = [CLLocationCoordinate2D](repeating: kCLLocationCoordinate2DInvalid, count: count)
            step.polyline.getCoordinates(&coordinates, range: NSRange(location: 0, length: count))
            guard coordinates.allSatisfy({ CLLocationCoordinate2DIsValid($0) }) else { return nil }
            let leg = RouteLeg(instruction: step.instructions, path: coordinates.map {
                RouteCoordinate(latitude: $0.latitude, longitude: $0.longitude)
            })
            return leg.length >= 1 ? leg : nil
        }
    }

    func startGuidance(backgroundEnabled: Bool, onUpdate: @escaping (String, String) -> Void) {
        guard let route, !guiding, !busy,
              location.authorizationStatus == .authorizedAlways || location.authorizationStatus == .authorizedWhenInUse else { return }
        guideLegs = legs(for: route)
        guard !guideLegs.isEmpty else { message = "Route has no usable geometry."; return }
        tracker = RouteProgress.Tracker()
        lastGuidanceTime = .distantPast; lastValidFix = .distantPast; lastRerouteRequest = .distantPast
        onGuidance = onUpdate; guiding = true
        location.desiredAccuracy = kCLLocationAccuracyBest
        location.distanceFilter = 5
        location.activityType = .automotiveNavigation
        location.allowsBackgroundLocationUpdates = backgroundEnabled
        location.showsBackgroundLocationIndicator = backgroundEnabled
        location.pausesLocationUpdatesAutomatically = false
        publishUncertain("Waiting for GPS")
        location.startUpdatingLocation()
        watchdog = Task { [weak self] in
            while !Task.isCancelled {
                try? await Task.sleep(for: .seconds(5))
                guard !Task.isCancelled, let self, self.guiding else { return }
                if Date().timeIntervalSince(self.lastValidFix) > 15, self.hasReliableGuidance {
                    self.publishUncertain("GPS signal lost")
                }
            }
        }
    }

    func stopGuidance() {
        watchdog?.cancel(); watchdog = nil
        rerouteDirections?.cancel(); rerouteDirections = nil; rerouting = false
        if guiding {
            location.stopUpdatingLocation()
            location.allowsBackgroundLocationUpdates = false
            location.showsBackgroundLocationIndicator = false
            location.pausesLocationUpdatesAutomatically = true
            location.desiredAccuracy = kCLLocationAccuracyHundredMeters
            location.distanceFilter = kCLDistanceFilterNone
        }
        guiding = false; hasReliableGuidance = false; onGuidance = nil
        guidance = ""; remainingDistance = ""; tripRemaining = ""; maneuver = .unknown
    }

    private func publishUncertain(_ text: String) {
        let changed = hasReliableGuidance || guidance != text
        hasReliableGuidance = false
        guidance = text; remainingDistance = ""; tripRemaining = ""; maneuver = .unknown
        if changed { onGuidance?(guidance, "") }
    }

    private func formatDistance(_ meters: Double) -> String {
        guard meters.isFinite, meters >= 0 else { return "" }
        if metricUnits {
            return meters >= 1000 ? String(format: "%.1f km", meters / 1000) : "\(Int((meters / 10).rounded() * 10)) m"
        }
        return meters >= 1609.344 ? String(format: "%.1f mi", meters / 1609.344) : "\(Int((meters * 3.28084 / 25).rounded() * 25)) ft"
    }

    private func reroute(from fix: CLLocation) {
        guard guiding, autoReroute, rerouteDirections == nil, let destination,
              Date().timeIntervalSince(lastRerouteRequest) >= 30 else { return }
        lastRerouteRequest = Date()
        let request = MKDirections.Request()
        request.source = MKMapItem(placemark: MKPlacemark(coordinate: fix.coordinate))
        request.destination = destination; request.transportType = .automobile
        let task = MKDirections(request: request); rerouteDirections = task; rerouting = true
        publishUncertain("Recalculating route…")
        Task {
            defer { if rerouteDirections === task { rerouteDirections = nil; rerouting = false } }
            do {
                let response = try await task.calculate()
                guard guiding, rerouteDirections === task else { return }
                guard let replacement = response.routes.first else {
                    publishUncertain("No new route available")
                    return
                }
                let newLegs = legs(for: replacement)
                guard !newLegs.isEmpty else { publishUncertain("No usable new route"); return }
                guideLegs = newLegs; tracker = RouteProgress.Tracker(); route = replacement
                publishUncertain("New route ready. Waiting for GPS")
            } catch {
                guard guiding, rerouteDirections === task else { return }
                publishUncertain("Cannot reroute. Check connection")
            }
        }
    }

    private func updateGuidance(_ fix: CLLocation) {
        let now = Date()
        guard now.timeIntervalSince(lastGuidanceTime) >= 1.5, !rerouting else { return }
        lastGuidanceTime = now
        let coordinate = RouteCoordinate(latitude: fix.coordinate.latitude, longitude: fix.coordinate.longitude)
        switch tracker.update(fix: coordinate, accuracy: fix.horizontalAccuracy, timestamp: fix.timestamp, now: now, legs: guideLegs) {
        case .uncertain:
            publishUncertain("GPS / route uncertain")
        case .offRoute(let shouldReroute):
            publishUncertain("Off route")
            if shouldReroute { reroute(from: fix) }
        case .arrived:
            publishUncertain("Destination reached")
            stopGuidance()
            message = "Destination reached (GPS estimate)."
        case .tracking(let match, let total):
            lastValidFix = now; hasReliableGuidance = true
            if match.leg == guideLegs.count - 1 {
                guidance = match.distanceToEnd < 25 ? "Near destination" : "Continue to destination"
            } else {
                let next = guideLegs[match.leg + 1].instruction
                guidance = next.isEmpty ? "Continue" : next
            }
            maneuver = RouteProgress.maneuver(at: match.leg, legs: guideLegs)
            remainingDistance = formatDistance(match.distanceToEnd)
            tripRemaining = formatDistance(total)
            onGuidance?(guidance, remainingDistance)
        }
    }
    func openMaps() {
        stopGuidance()
        destination?.openInMaps(launchOptions: [MKLaunchOptionsDirectionsModeKey: MKLaunchOptionsDirectionsModeDriving])
    }
}

struct RoutePlannerView: View {
    @ObservedObject var planner: RoutePlanner
    @ObservedObject var discovery: ClusterDiscovery
    let backgroundEnabled: Bool
    private var maneuverSymbol: String {
        switch planner.maneuver {
        case .left: "arrow.turn.up.left"
        case .right: "arrow.turn.up.right"
        case .straight: "arrow.up"
        case .uTurn: "arrow.uturn.down"
        case .destination: "flag.checkered"
        case .unknown: "location"
        }
    }
    private var maneuverIcon: TFTContentIcon? {
        switch planner.maneuver {
        case .left: .turnLeft
        case .right: .turnRight
        case .straight: .straight
        case .destination: .arrive
        // Orientation cannot be determined from a geometry-only U-turn estimate.
        case .uTurn, .unknown: nil
        }
    }
    var body: some View {
        List {
            Section("Destination") {
                TextField("Place or address", text: $planner.query).submitLabel(.search)
                    .onSubmit { Task { await planner.search() } }.disabled(planner.guiding)
                Text("Use the keyboard microphone for destination dictation, if enabled on your iPhone. Confirm a search result before starting.").font(.caption)
                Button("Find places") { Task { await planner.search() } }.disabled(planner.busy || planner.guiding)
                if planner.busy { ProgressView() }
                Text(planner.message).font(.caption)
            }
            if !planner.results.isEmpty {
                Section("Results") {
                    ForEach(Array(planner.results.enumerated()), id: \.offset) { item in
                        Button { planner.select(item.element) } label: {
                            VStack(alignment: .leading) {
                                Text(item.element.name ?? "Destination")
                                Text(item.element.placemark.title ?? "").font(.caption)
                            }
                        }.disabled(planner.busy || planner.guiding)
                    }
                }
            }
            if let route = planner.route {
                Section("Preview") {
                    Map {
                        MapPolyline(route.polyline).stroke(.blue, lineWidth: 4)
                    }.frame(height: 260)
                    Text(String(format: "%.1f km • %.0f min", route.distance / 1000, route.expectedTravelTime / 60))
                    ForEach(Array(route.steps.enumerated()), id: \.offset) { item in
                        if !item.element.instructions.isEmpty {
                            VStack(alignment: .leading) {
                                Text(item.element.instructions)
                                Text(String(format: "%.0f m", item.element.distance)).font(.caption)
                            }
                        }
                    }
                }
            }
            if planner.route != nil {
                Section("Experimental OpenSAB guidance") {
                    if planner.guiding {
                        Label(planner.guidance, systemImage: maneuverSymbol).font(.headline)
                        if planner.rerouting { ProgressView() }
                        if !planner.remainingDistance.isEmpty {
                            Text("Next maneuver: " + planner.remainingDistance)
                            Text("Trip remaining: " + planner.tripRemaining).font(.caption)
                        }
                        Button("Stop guidance") {
                            planner.stopGuidance()
                            if planner.showOnTFT { discovery.stopNavigationCard() }
                        }
                    } else {
                        Button("Start experimental guidance") {
                            planner.startGuidance(backgroundEnabled: backgroundEnabled) { instruction, distance in
                                guard planner.showOnTFT else { return }
                                if planner.hasReliableGuidance {
                                    discovery.showNavigationCard(instruction: instruction, distance: distance, maneuver: maneuverIcon)
                                } else {
                                    discovery.stopNavigationCard()
                                }
                            }
                        }.disabled(planner.busy)
                    }
                    Toggle("Show route on connected TFT", isOn: $planner.showOnTFT)
                        .disabled(planner.guiding)
                    Toggle("Automatically recalculate off route", isOn: $planner.autoReroute)
                        .disabled(planner.guiding)
                    Toggle("Metric distances", isOn: $planner.metricUnits)
                    Text("Experimental route geometry estimates with optional online rerouting. Maneuver arrows are estimates, not lane or roundabout guidance. No stale instructions are sent when GPS is uncertain. TFT cards require a granted session. Set up while parked; use a dedicated navigation app for road guidance.").font(.caption)
                }
            }
            if planner.destination != nil {
                Button("Start live guidance in Apple Maps") {
                    if planner.guiding, planner.showOnTFT { discovery.stopNavigationCard() }
                    planner.openMaps()
                }
                Button("Clear route", role: .cancel) {
                    if planner.guiding, planner.showOnTFT { discovery.stopNavigationCard() }
                    planner.reset()
                }
            }
            Text("No access to another app’s navigation. Apple Maps handoff is separate from experimental OpenSAB guidance.").font(.footnote)
        }.navigationTitle("Navigation")
    }
}
