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
    private var currentLeg = 0
    private var onGuidance: ((String, String) -> Void)?
    private var lastGuidanceTime = Date.distantPast
    private let location = CLLocationManager()
    private var pending: MKMapItem?
    private var directions: MKDirections?
    private var searchRevision = 0

    override init() { super.init(); location.delegate = self; location.desiredAccuracy = kCLLocationAccuracyHundredMeters }
    func search() async {
        let text = query.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !text.isEmpty, !busy else { return }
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
        guard !busy else { return }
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
                message = route == nil ? "No route available." : "Route preview. Use Apple Maps for live guidance."
            } catch { if directions === task { message = error.localizedDescription } }
            if directions === task { busy = false; directions = nil }
        }
    }
    func locationManager(_ manager: CLLocationManager, didFailWithError error: Error) {
        if guiding { guidance = "GPS unavailable"; remainingDistance = ""; onGuidance?(guidance, remainingDistance) }
        pending = nil; busy = false; message = error.localizedDescription
    }

    func startGuidance(backgroundEnabled: Bool, onUpdate: @escaping (String, String) -> Void) {
        guard let route, !guiding, location.authorizationStatus == .authorizedAlways || location.authorizationStatus == .authorizedWhenInUse else { return }
        guideLegs = route.steps.compactMap { step in
            let count = step.polyline.pointCount
            guard count > 1 else { return nil }
            var coordinates = [CLLocationCoordinate2D](repeating: kCLLocationCoordinate2DInvalid, count: count)
            step.polyline.getCoordinates(&coordinates, range: NSRange(location: 0, length: count))
            return RouteLeg(instruction: step.instructions, path: coordinates.map { RouteCoordinate(latitude: $0.latitude, longitude: $0.longitude) })
        }
        guard !guideLegs.isEmpty else { message = "Route has no usable geometry."; return }
        currentLeg = 0; onGuidance = onUpdate; guiding = true
        location.desiredAccuracy = kCLLocationAccuracyBest
        location.distanceFilter = 5
        location.activityType = .automotiveNavigation
        location.allowsBackgroundLocationUpdates = backgroundEnabled
        if backgroundEnabled { location.showsBackgroundLocationIndicator = true }
        location.startUpdatingLocation()
        guidance = "Waiting for GPS"; remainingDistance = ""
    }
    func stopGuidance() {
        if guiding { location.stopUpdatingLocation(); location.allowsBackgroundLocationUpdates = false }
        guiding = false; onGuidance = nil; guidance = ""; remainingDistance = ""
    }
    private func updateGuidance(_ fix: CLLocation) {
        guard Date().timeIntervalSince(lastGuidanceTime) >= 1.5 else { return }
        lastGuidanceTime = Date()
        guard abs(fix.timestamp.timeIntervalSinceNow) < 15,
              fix.horizontalAccuracy >= 0, fix.horizontalAccuracy <= 40,
              let match = RouteProgress.nearest(to: RouteCoordinate(latitude: fix.coordinate.latitude, longitude: fix.coordinate.longitude),
                                                legs: guideLegs, startingAt: currentLeg), match.crossTrack < 45 else {
            guidance = "Off route / GPS uncertain"; remainingDistance = ""; onGuidance?(guidance, remainingDistance); return
        }
        currentLeg = match.leg
        if currentLeg == guideLegs.count - 1 {
            guidance = match.distanceToEnd < 25 ? "Near destination" : "Continue to destination"
        } else {
            let next = guideLegs[currentLeg+1].instruction
            guidance = next.isEmpty ? "Continue" : next
        }
        remainingDistance = match.distanceToEnd >= 1000 ? String(format: "%.1f km", match.distanceToEnd / 1000) : "\(Int(match.distanceToEnd.rounded())) m"
        onGuidance?(guidance, remainingDistance)
    }
    func openMaps() {
        destination?.openInMaps(launchOptions: [MKLaunchOptionsDirectionsModeKey: MKLaunchOptionsDirectionsModeDriving])
    }
}

struct RoutePlannerView: View {
    @ObservedObject var planner: RoutePlanner
    @ObservedObject var discovery: ClusterDiscovery
    let backgroundEnabled: Bool
    var body: some View {
        List {
            Section("Destination") {
                TextField("Place or address", text: $planner.query).submitLabel(.search)
                    .onSubmit { Task { await planner.search() } }
                Button("Find places") { Task { await planner.search() } }.disabled(planner.busy)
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
                        }.disabled(planner.busy)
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
                        Text(planner.guidance).font(.headline)
                        Text(planner.remainingDistance)
                        Button("Stop guidance") { planner.stopGuidance(); discovery.stopNavigationCard() }
                    } else {
                        Button("Start experimental guidance") {
                            planner.startGuidance(backgroundEnabled: backgroundEnabled) { instruction, distance in
                                discovery.showNavigationCard(instruction: instruction, distance: distance)
                            }
                        }
                    }
                    Text("Route geometry estimate; does not reroute automatically. Not a substitute for a navigation app. If the TFT is granted, cards are shown there.").font(.caption)
                }
            }
            if planner.destination != nil {
                Button("Start live guidance in Apple Maps") { planner.openMaps() }
                Button("Clear route", role: .cancel) { planner.reset(); discovery.stopNavigationCard() }
            }
            Text("No access to another app’s navigation. Apple Maps handoff is separate from experimental OpenSAB guidance.").font(.footnote)
        }.navigationTitle("Navigation")
    }
}
