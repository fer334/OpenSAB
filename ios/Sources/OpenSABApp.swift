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
                        Text("Experimental preview. Connect while parked to read available vehicle information. No projection, control, or firmware operations.")
                        Toggle("Demo mode", isOn: $demo)
                        if demo {
                            Text("Simulated results. Bluetooth is not used.")
                        } else if discovery.hasConnectionAttempt {
                            Button("Disconnect") { discovery.disconnect() }
                            Text(discovery.message).foregroundStyle(.secondary)
                        } else {
                            Button(discovery.isScanning ? "Stop scanning" : "Find nearby clusters") {
                                if discovery.isScanning { discovery.stop() }
                                else { discovery.start() }
                            }
                            Text(discovery.message).foregroundStyle(.secondary)
                        }
                    }
                    if !demo && discovery.hasConnectionAttempt {
                        Section("Vehicle information (read only)") {
                            ForEach(VehicleField.allCases) { field in
                                VStack(alignment: .leading) {
                                    Text(field.title)
                                    Text(discovery.vehicleValues[field] ?? "Not read")
                                        .foregroundStyle(.secondary)
                                }
                            }
                        }
                    }
                    Section("Discovered clusters") {
                        ForEach(demo ? [DiscoveredCluster.demo] : discovery.clusters) { device in
                            if demo {
                                ClusterRow(device: device)
                            } else {
                                Button {
                                    discovery.connect(to: device.id)
                                } label: {
                                    ClusterRow(device: device)
                                }
                                .disabled(discovery.hasConnectionAttempt)
                            }
                        }
                    }
                }
                .navigationTitle("OpenSAB")
                .onChange(of: demo) { _, enabled in
                    if enabled { discovery.stop(); discovery.disconnect() }
                }
            }
            .onChange(of: scenePhase) { _, phase in
                if phase == .background { discovery.stop(); discovery.disconnect() }
            }
        }
    }
}

private struct ClusterRow: View {
    let device: DiscoveredCluster

    var body: some View {
        VStack(alignment: .leading) {
            Text(device.name)
            if device.rssi != 127 {
                Text("\(device.rssi) dBm").foregroundStyle(.secondary)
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
final class ClusterDiscovery: NSObject, ObservableObject, @preconcurrency CBCentralManagerDelegate, @preconcurrency CBPeripheralDelegate {
    // The upstream BLE Transport documentation identifies this advertised service.
    private let vehicleInfo = CBUUID(string: "4D87B1EA-528B-4798-B002-E2E1442A2E86")
    private var manager: CBCentralManager?
    private var peripherals: [UUID: CBPeripheral] = [:]
    private var selected: CBPeripheral?
    private var disconnecting = false
    private var disconnectMessage = "Disconnected. Tap a cluster to retry."
    private var connectionTimeout: Task<Void, Never>?
    private var requested = false
    private var vehicleCharacteristics: [VehicleField: CBCharacteristic] = [:]
    private var readQueue: [VehicleField] = []
    private var activeRead: VehicleField?
    @Published private(set) var vehicleValues: [VehicleField: String] = [:]
    @Published private(set) var hasConnectionAttempt = false
    private var timeout: Task<Void, Never>?
    @Published private(set) var clusters: [DiscoveredCluster] = []
    @Published private(set) var isScanning = false
    @Published private(set) var message = "Scan while your motorcycle is parked."

    func start() {
        guard !requested, !hasConnectionAttempt else { return }
        clusters = []
        peripherals = [:]
        requested = true
        message = "Checking Bluetooth…"
        if let manager { update(manager) }
        else { manager = CBCentralManager(delegate: self, queue: .main, options: [CBCentralManagerOptionShowPowerAlertKey: false]) }
    }

    func stop() {
        finish("Scan stopped.")
    }

    func connect(to id: UUID) {
        guard let central = manager, central.state == .poweredOn,
              let peripheral = peripherals[id], selected == nil else { return }
        finish("Scan stopped.")
        selected = peripheral
        vehicleValues = [:]
        hasConnectionAttempt = true
        disconnecting = false
        message = "Connecting…"
        central.connect(peripheral)
        connectionTimeout = Task { [weak self] in
            do { try await Task.sleep(for: .seconds(15)) }
            catch { return }
            self?.cancelConnection("Connection or service check timed out. Tap to retry.")
        }
    }

    func disconnect() {
        cancelConnection("Disconnected. Tap a cluster to retry.")
    }

    private func cancelConnection(_ status: String) {
        guard let selected, !disconnecting else { return }
        connectionTimeout?.cancel()
        disconnecting = true
        disconnectMessage = status
        message = "Disconnecting…"
        manager?.cancelPeripheralConnection(selected)
    }

    private func clearConnection(_ status: String) {
        connectionTimeout?.cancel()
        connectionTimeout = nil
        activeRead = nil
        readQueue.removeAll()
        vehicleCharacteristics.removeAll()
        vehicleValues = [:]
        selected?.delegate = nil
        selected = nil
        disconnecting = false
        hasConnectionAttempt = false
        message = status
    }

    func centralManager(_ central: CBCentralManager, didConnect peripheral: CBPeripheral) {
        guard peripheral === selected, !disconnecting else { return }
        peripheral.delegate = self
        message = "Connected. Checking the Vehicle Information service…"
        peripheral.discoverServices([vehicleInfo])
    }

    func centralManager(_ central: CBCentralManager, didFailToConnect peripheral: CBPeripheral, error: Error?) {
        guard peripheral === selected else { return }
        clearConnection(disconnecting ? disconnectMessage : "Connection failed. Tap a cluster to retry.")
    }

    func centralManager(_ central: CBCentralManager, didDisconnectPeripheral peripheral: CBPeripheral, error: Error?) {
        guard peripheral === selected else { return }
        clearConnection(disconnecting ? disconnectMessage : "Bluetooth connection lost. Tap a cluster to retry.")
    }

    func peripheral(_ peripheral: CBPeripheral, didDiscoverServices error: Error?) {
        guard peripheral === selected, !disconnecting else { return }
        guard error == nil, let service = peripheral.services?.first(where: { $0.uuid == vehicleInfo }) else {
            cancelConnection("Vehicle Information service could not be verified.")
            return
        }
        message = "Connected. Discovering vehicle information…"
        peripheral.discoverCharacteristics(VehicleField.allCases.map { CBUUID(string: $0.uuid) }, for: service)
    }

    func peripheral(_ peripheral: CBPeripheral, didDiscoverCharacteristicsFor service: CBService, error: Error?) {
        guard peripheral === selected, !disconnecting, service.uuid == vehicleInfo else { return }
        connectionTimeout?.cancel()
        connectionTimeout = nil
        guard error == nil else {
            message = "Connected, but vehicle information is unavailable."
            return
        }
        for field in VehicleField.allCases {
            if let characteristic = service.characteristics?.first(where: { $0.uuid == CBUUID(string: field.uuid) }),
               characteristic.properties.contains(.read) {
                vehicleCharacteristics[field] = characteristic
                readQueue.append(field)
            } else {
                vehicleValues[field] = "Not offered for reading"
            }
        }
        readNext(peripheral)
    }

    private func readNext(_ peripheral: CBPeripheral) {
        guard peripheral === selected, !disconnecting, activeRead == nil else { return }
        guard !readQueue.isEmpty else {
            message = "Connected. Vehicle information check finished."
            return
        }
        let field = readQueue.removeFirst()
        guard let characteristic = vehicleCharacteristics[field] else { return }
        activeRead = field
        message = "Reading " + field.title + "…"
        connectionTimeout = Task { [weak self] in
            do { try await Task.sleep(for: .seconds(8)) }
            catch { return }
            self?.cancelConnection("Information read timed out. Tap to reconnect.")
        }
        peripheral.readValue(for: characteristic)
    }

    func peripheral(_ peripheral: CBPeripheral, didUpdateValueFor characteristic: CBCharacteristic, error: Error?) {
        guard peripheral === selected, !disconnecting, let field = activeRead,
              characteristic === vehicleCharacteristics[field] else { return }
        connectionTimeout?.cancel()
        connectionTimeout = nil
        activeRead = nil
        if let error {
            vehicleValues[field] = "Unavailable"
            // Respect operating-system or peripheral authorization. Stop rather than retrying
            // or attempting to change the security state; keep successful results visible.
            readQueue.removeAll()
            message = "Connected. Read stopped: " + error.localizedDescription
            return
        }
        vehicleValues[field] = characteristic.value.flatMap { field.decode($0) } ?? "Invalid or empty value"
        readNext(peripheral)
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
        if central.state != .poweredOn, selected != nil {
            clearConnection("Bluetooth is unavailable. Scan again when it is ready.")
            clusters = []
            peripherals = [:]
        }
        update(central)
    }

    func centralManager(
        _ central: CBCentralManager,
        didDiscover peripheral: CBPeripheral,
        advertisementData: [String: Any],
        rssi RSSI: NSNumber
    ) {
        guard requested, isScanning else { return }
        peripherals[peripheral.identifier] = peripheral
        let name = advertisementData[CBAdvertisementDataLocalNameKey] as? String
        let item = DiscoveredCluster(id: peripheral.identifier, name: name ?? peripheral.name ?? "Compatible cluster", rssi: RSSI.intValue)
        if let i = clusters.firstIndex(where: { $0.id == item.id }) { clusters[i] = item }
        else { clusters.append(item) }
    }
}
