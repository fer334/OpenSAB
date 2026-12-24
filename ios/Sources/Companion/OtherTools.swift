// SPDX-License-Identifier: GPL-3.0-or-later
import SwiftUI
import CoreLocation
import Security
import NaturalLanguage
#if canImport(FoundationModels)
import FoundationModels
#endif

@MainActor
final class LocalWeather: NSObject, ObservableObject, @preconcurrency CLLocationManagerDelegate {
    @Published private(set) var message = "Fetch weather only when requested. Sends approximate coordinates to Open-Meteo."
    @Published private(set) var forecast: WeatherResponse?
    @Published private(set) var busy = false
    private let location = CLLocationManager()
    private var requested = false

    override init() { super.init(); location.delegate = self; location.desiredAccuracy = kCLLocationAccuracyKilometer }
    func fetch() {
        guard !busy else { return }
        busy = true; requested = true
        switch location.authorizationStatus {
        case .notDetermined: location.requestWhenInUseAuthorization()
        case .authorizedAlways, .authorizedWhenInUse: location.requestLocation()
        default: requested = false; busy = false; message = "Location permission denied."
        }
    }
    func locationManagerDidChangeAuthorization(_ manager: CLLocationManager) {
        guard requested else { return }
        switch manager.authorizationStatus {
        case .authorizedAlways, .authorizedWhenInUse: manager.requestLocation()
        case .denied, .restricted: requested = false; busy = false; message = "Location permission denied."
        default: break
        }
    }
    func locationManager(_ manager: CLLocationManager, didUpdateLocations locations: [CLLocation]) {
        guard requested, let coordinate = locations.last?.coordinate else { return }
        requested = false
        let lat = (coordinate.latitude * 100).rounded() / 100
        let lon = (coordinate.longitude * 100).rounded() / 100
        var components = URLComponents(string: "https://api.open-meteo.com/v1/forecast")!
        components.queryItems = [
            URLQueryItem(name: "latitude", value: String(lat)),
            URLQueryItem(name: "longitude", value: String(lon)),
            URLQueryItem(name: "current", value: "temperature_2m,weather_code,precipitation,wind_speed_10m"),
            URLQueryItem(name: "hourly", value: "temperature_2m,precipitation_probability"),
            URLQueryItem(name: "forecast_hours", value: "6"),
            URLQueryItem(name: "timezone", value: "auto")
        ]
        guard let url = components.url else { busy = false; return }
        Task {
            defer { busy = false }
            do {
                var request = URLRequest(url: url, timeoutInterval: 20)
                request.cachePolicy = .reloadIgnoringLocalCacheData
                let (data, response) = try await URLSession.shared.data(for: request)
                guard let response = response as? HTTPURLResponse, (200..<300).contains(response.statusCode) else { throw URLError(.badServerResponse) }
                forecast = try JSONDecoder().decode(WeatherResponse.self, from: data)
                message = "Forecast fetched at \(Date().formatted(date: .omitted, time: .shortened))."
            } catch { message = "Weather unavailable: " + error.localizedDescription }
        }
    }
    func locationManager(_ manager: CLLocationManager, didFailWithError error: Error) {
        requested = false; busy = false; message = error.localizedDescription
    }
}
struct WeatherResponse: Decodable {
    struct Current: Decodable {
        let temperature_2m: Double
        let weather_code: Int
        let precipitation: Double
        let wind_speed_10m: Double
    }
    struct Hourly: Decodable {
        let time: [String]
        let temperature_2m: [Double?]
        let precipitation_probability: [Int?]
    }
    let current: Current
    let hourly: Hourly
}
struct WeatherToolView: View {
    @ObservedObject var discovery: ClusterDiscovery
    @StateObject private var weather = LocalWeather()
    var body: some View {
        List {
            Button("Fetch approximate-location forecast") { weather.fetch() }.disabled(weather.busy)
            Text(weather.message).font(.footnote)
            if weather.busy { ProgressView() }
            if let response = weather.forecast {
                Section("Current") {
                    Text(String(format: "%.1f °C", response.current.temperature_2m))
                    Text(String(format: "Rain %.1f mm • wind %.0f km/h", response.current.precipitation, response.current.wind_speed_10m))
                    Text("WMO weather code \(response.current.weather_code)")
                    if discovery.projectionGranted {
                        Button("Show current weather on TFT") {
                            discovery.showInfoCard(header: "Weather", line1: String(format: "%.0f C", response.current.temperature_2m),
                                                   line2: String(format: "Wind %.0f km/h", response.current.wind_speed_10m))
                        }
                    }
                }
                Section("Next hours") {
                    ForEach(response.hourly.time.indices, id: \.self) { index in
                        VStack(alignment: .leading) {
                            Text(response.hourly.time[index].replacingOccurrences(of: "T", with: " "))
                            if response.hourly.temperature_2m.indices.contains(index), let temp = response.hourly.temperature_2m[index] {
                                Text(String(format: "%.1f °C", temp))
                            }
                            if response.hourly.precipitation_probability.indices.contains(index), let rain = response.hourly.precipitation_probability[index] {
                                Text("Rain probability \(rain)%")
                            }
                        }
                    }
                }
            }
        }.navigationTitle("Weather")
    }
}

struct UpdatesAndSafetyView: View {
    var body: some View {
        List {
            Section("Updates") {
                Link("Open OpenSAB iOS releases", destination: URL(string: "https://github.com/fer334/OpenSAB/releases")!)
                Text("Unsigned IPAs require your signing setup. No automatic app installation.").font(.caption)
            }
            Section("Safety") {
                Text("OpenSAB iOS is not an emergency detection or calling system. Use the iPhone’s built-in Emergency SOS where available. Never operate the phone while riding.")
                    .font(.footnote)
            }
            Section("TFT") {
                Text("Experimental documented SAB pairing and projection. Do not rely on it until hardware-tested; only the granted companion area is used.")
                    .font(.footnote)
            }
        }.navigationTitle("About & updates")
    }
}
