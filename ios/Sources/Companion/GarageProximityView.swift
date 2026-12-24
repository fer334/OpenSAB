// SPDX-License-Identifier: GPL-3.0-or-later
import CoreLocation
import SwiftUI

@MainActor
final class GarageProximityMonitor: NSObject, ObservableObject, @preconcurrency CLLocationManagerDelegate {
    private let manager = CLLocationManager()
    private let defaults = UserDefaults.standard
    private var mode: Mode?
    private enum Mode { case save, watch }
    @Published private(set) var watching = false
    @Published private(set) var nearby = false
    @Published private(set) var status = ""
    @Published private(set) var hasSavedLocation = false
    @Published var radius: Double = 100 {
        didSet { defaults.set(radius, forKey: "garage.proximity.radius"); nearby = false }
    }
    override init() {
        super.init()
        manager.delegate = self
        manager.desiredAccuracy = kCLLocationAccuracyNearestTenMeters
        manager.distanceFilter = 20
        let stored = defaults.double(forKey: "garage.proximity.radius")
        radius = (50...500).contains(stored) ? stored : 100
        hasSavedLocation = saved != nil
    }
    private var saved: CLLocation? {
        guard let latitude = defaults.object(forKey: "garage.proximity.latitude") as? Double,
              let longitude = defaults.object(forKey: "garage.proximity.longitude") as? Double,
              CLLocationCoordinate2DIsValid(CLLocationCoordinate2D(latitude: latitude, longitude: longitude))
        else { return nil }
        return CLLocation(latitude: latitude, longitude: longitude)
    }
    func saveCurrentLocation() {
        stop()
        mode = .save
        status = "Locating…"
        request()
    }
    func watch() {
        guard saved != nil else { return }
        stop()
        mode = .watch
        watching = true
        status = "Checking proximity in this screen only…"
        request()
    }
    func forget() {
        stop()
        defaults.removeObject(forKey: "garage.proximity.latitude")
        defaults.removeObject(forKey: "garage.proximity.longitude")
        hasSavedLocation = false
        status = "Saved location removed."
    }
    func stop() {
        manager.stopUpdatingLocation()
        mode = nil
        watching = false
        nearby = false
    }
    private func request() {
        guard mode != nil else { return }
        switch manager.authorizationStatus {
        case .notDetermined: manager.requestWhenInUseAuthorization()
        case .authorizedAlways, .authorizedWhenInUse:
            if mode == .watch { manager.startUpdatingLocation() }
            else { manager.requestLocation() }
        default: stop(); status = "Location permission unavailable."
        }
    }
    func locationManagerDidChangeAuthorization(_ manager: CLLocationManager) { request() }
    func locationManager(_ manager: CLLocationManager, didUpdateLocations locations: [CLLocation]) {
        guard let mode, let point = locations.last,
              point.horizontalAccuracy >= 0, abs(point.timestamp.timeIntervalSinceNow) < 30 else { return }
        if mode == .save {
            stop()
            guard point.horizontalAccuracy <= 50 else { status = "Location too approximate. Try again outdoors."; return }
            defaults.set(point.coordinate.latitude, forKey: "garage.proximity.latitude")
            defaults.set(point.coordinate.longitude, forKey: "garage.proximity.longitude")
            hasSavedLocation = true
            status = "Saved location on this device."
        } else if let saved {
            nearby = GarageProximity.isNear(distance: point.distance(from: saved), accuracy: point.horizontalAccuracy, radius: radius)
            status = nearby ? "Near saved garage. If parked and safe, you can request the webhook below." : "Not confirmed within the saved radius."
        }
    }
    func locationManager(_ manager: CLLocationManager, didFailWithError error: Error) {
        stop(); status = "Location unavailable. Try again."
    }
}
