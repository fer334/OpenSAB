// SPDX-License-Identifier: GPL-3.0-or-later
import AVFoundation
import SwiftUI

@MainActor
final class WeatherSpeech: ObservableObject {
    private let synthesizer = AVSpeechSynthesizer()
    func speak(_ text: String) {
        synthesizer.stopSpeaking(at: .immediate)
        synthesizer.speak(AVSpeechUtterance(string: text))
    }
    func stop() { synthesizer.stopSpeaking(at: .immediate) }
}

struct EnhancedWeatherView: View {
    @ObservedObject var discovery: ClusterDiscovery
    @StateObject private var weather = LocalWeather()
    @StateObject private var speech = WeatherSpeech()
    @AppStorage("weatherImperial") private var imperial = false

    private func temperature(_ c: Double) -> String {
        imperial ? String(format: "%.0f °F", c * 1.8 + 32) : String(format: "%.0f °C", c)
    }
    private func wind(_ kmh: Double) -> String {
        imperial ? String(format: "%.0f mph", kmh / 1.609344) : String(format: "%.0f km/h", kmh)
    }
    private func rain(_ mm: Double) -> String {
        imperial ? String(format: "%.2f in", mm / 25.4) : String(format: "%.1f mm", mm)
    }
    var body: some View {
        List {
            Toggle("Use Fahrenheit / miles", isOn: $imperial)
            Button("Fetch approximate-location forecast") { weather.fetch() }.disabled(weather.busy)
            Text(weather.message).font(.footnote)
            if weather.busy { ProgressView() }
            if let response = weather.forecast {
                let current = response.current
                let description = WeatherCondition.label(current.weather_code)
                Section("Current conditions") {
                    Text(temperature(current.temperature_2m)).font(.largeTitle.bold())
                    Text(description)
                    Text("Rain \(rain(current.precipitation)) • wind \(wind(current.wind_speed_10m))")
                    Button("Read current forecast aloud") {
                        speech.speak("\(description). \(temperature(current.temperature_2m)). Wind \(wind(current.wind_speed_10m)). Rain \(rain(current.precipitation)).")
                    }
                    if discovery.projectionGranted {
                        Button("Show weather on TFT") {
                            discovery.showInfoCard(header: "Weather", line1: temperature(current.temperature_2m) + " " + description, line2: "Wind " + wind(current.wind_speed_10m))
                        }
                    }
                }
                Section("Next hours") {
                    ForEach(response.hourly.time.indices, id: \.self) { index in
                        VStack(alignment: .leading) {
                            Text(response.hourly.time[index].replacingOccurrences(of: "T", with: " "))
                            if response.hourly.temperature_2m.indices.contains(index), let temp = response.hourly.temperature_2m[index] {
                                Text(temperature(temp))
                            }
                            if response.hourly.precipitation_probability.indices.contains(index), let probability = response.hourly.precipitation_probability[index] {
                                ProgressView(value: Double(min(100, max(0, probability))), total: 100) {
                                    Text("Rain probability \(probability)%")
                                }
                            }
                        }
                    }
                }
            }
            Text("Forecast from Open-Meteo. Not a severe-weather warning or guarantee of riding conditions.").font(.caption)
        }
        .navigationTitle("Weather")
        .onDisappear { speech.stop() }
    }
}
