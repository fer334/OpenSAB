import CoreBluetooth
import SwiftUI

@main
struct OpenSABApp: App {
    @Environment(\.scenePhase) private var scenePhase
    @StateObject private var discovery = ClusterDiscovery()
    @State private var demo = false

    var body: some Scene {
        WindowGroup {
            NavigationStack {
                List {
                    Section {
                        Text("Preview only. Detects compatible Bluetooth advertisements; does not connect to the cluster or display content on it.")
                        Toggle("Demo mode", isOn: $demo)
                        if demo {
                            Text("Simulated results. Bluetooth is not used.")
                        } else {
                            Button(discovery.isScanning ? "Stop scanning" : "Find nearby clusters") {
                                if discovery.isScanning { discovery.stop() }
                                else { discovery.start() }
                            }
                            Text(discovery.message).foregroundStyle(.secondary)
                        }
                    }
                    Section("Discovered clusters") {
                        ForEach(demo ? [DiscoveredCluster.demo] : discovery.clusters) { device in
                            VStack(alignment: .leading) {
                                Text(device.name)
                                Text("\(device.rssi) dBm").foregroundStyle(.secondary)
                            }
                        }
                    }
                }
                .navigationTitle("OpenSAB")
                .onChange(of: demo) { _, enabled in
                    if enabled { discovery.stop() }
                }
            }
            .onChange(of: scenePhase) { _, phase in
                if phase == .background { discovery.stop() }
            }
        }
    }
}

struct DiscoveredCluster: Identifiable {
    let id: UUID
    let name: String
    let rssi: Int
    static let demo = DiscoveredCluster(
        id: UUID(), name: "Simulated Honda TFT", rssi: -55
    )
}

@MainActor
final class ClusterDiscovery: NSObject, ObservableObject, @preconcurrency CBCentralManagerDelegate {
    // The upstream BLE Transport documentation identifies this advertised service.
    private let vehicleInfo = CBUUID(string: "4D87B1EA-528B-4798-B002-E2E1442A2E86")
    private var manager: CBCentralManager?
    private var requested = false
    private var timeout: Task<Void, Never>?
    @Published private(set) var clusters: [DiscoveredCluster] = []
    @Published private(set) var isScanning = false
    @Published private(set) var message = "Scan while your motorcycle is parked."

    func start() {
        guard !requested else { return }
        clusters = []
        requested = true
        message = "Checking Bluetooth…"
        if let manager { update(manager) }
        else { manager = CBCentralManager(delegate: self, queue: .main, options: [CBCentralManagerOptionShowPowerAlertKey: false]) }
    }

    func stop() {
        finish("Scan stopped.")
    }

    private func finish(_ status: String) {
        guard requested || isScanning else { return }
        requested = false
        timeout?.cancel()
        timeout = nil
        manager?.stopScan()
        isScanning = false
        message = status
    }

    private func update(_ central: CBCentralManager) {
        guard requested else { return }
        switch central.state {
        case .poweredOn:
            guard !isScanning else { return }
            central.scanForPeripherals(withServices: [vehicleInfo])
            isScanning = true
            message = "Scanning for 15 seconds…"
            timeout = Task { [weak self] in
                do { try await Task.sleep(for: .seconds(15)) }
                catch { return }
                guard let self else { return }
                self.finish(self.clusters.isEmpty ? "No compatible advertisements detected." : "Scan complete.")
            }
        case .poweredOff: finish("Turn Bluetooth on and try again.")
        case .unauthorized: finish("Allow Bluetooth access in Settings and try again.")
        case .unsupported: finish("Bluetooth LE is unavailable on this device.")
        case .resetting, .unknown: break
        @unknown default: finish("Bluetooth is unavailable.")
        }
    }

    func centralManagerDidUpdateState(_ central: CBCentralManager) {
        update(central)
    }

    func centralManager(
        _ central: CBCentralManager,
        didDiscover peripheral: CBPeripheral,
        advertisementData: [String: Any],
        rssi RSSI: NSNumber
    ) {
        guard requested, isScanning else { return }
        let name = advertisementData[CBAdvertisementDataLocalNameKey] as? String
        let item = DiscoveredCluster(id: peripheral.identifier, name: name ?? peripheral.name ?? "Compatible cluster", rssi: RSSI.intValue)
        if let i = clusters.firstIndex(where: { $0.id == item.id }) { clusters[i] = item }
        else { clusters.append(item) }
    }
}
