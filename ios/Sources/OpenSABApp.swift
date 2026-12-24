import CoreBluetooth
import Security
import MediaPlayer
import SwiftUI

@main
struct OpenSABApp: App {
    @Environment(\.scenePhase) private var scenePhase
    @StateObject private var discovery = ClusterDiscovery()
    @StateObject private var rideLog = RideLog()
    @StateObject private var routePlanner = RoutePlanner()
    @State private var demo = false
    @State private var confirmSession = false
    @State private var confirmProjection = false
    @AppStorage("experimentalBackgroundTFT") private var backgroundTFT = false
    @AppStorage("autoRecordOnSession") private var autoRecord = false
    @State private var autoStartedRide = false

    var body: some Scene {
        WindowGroup {
            NavigationStack {
                List {
                    Section {
                        Text("Experimental preview. Connect while parked. Read vehicle information or explicitly authorize an SAB session. No firmware operations.")
                        Toggle("Demo mode", isOn: $demo)
                        if demo {
                            Text("Simulated results. Bluetooth is not used.")
                        } else if discovery.hasConnectionAttempt {
                            Button("Disconnect") { discovery.disconnect() }
                            Text(discovery.message).foregroundStyle(.secondary)
                            if discovery.canStartSession {
                                Button("Authorize SAB session…") { confirmSession = true }
                            }
                            if discovery.sessionValidated {
                                Label("SAB session validated", systemImage: "checkmark.shield")
                            }
                            if discovery.canStartProjection {
                                Button("Enable TFT test…") { confirmProjection = true }
                            }
                            if discovery.projectionGranted {
                                Section {
                                    Text(discovery.mirrorTitle).font(.headline)
                                    Text(discovery.mirrorLine)
                                    Text(discovery.lastHandlebarEvent).font(.caption)
                                    Button("Show test card on TFT") { discovery.showTestCard() }
                                    Button("Link Apple Music to TFT") { discovery.linkAppleMusic() }
                                    Button("Disconnect TFT", role: .destructive) { discovery.disconnect() }
                                }
                            }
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
                    Section("Phone features") {
                        Toggle("Record when SAB session is authorized", isOn: $autoRecord)
                        Toggle("Allow experimental background TFT session", isOn: $backgroundTFT)
                        Text("Only keeps an already granted session; iOS may suspend or interrupt it. Location requires separate explicit permission.").font(.caption)
                        NavigationLink { RoutePlannerView(planner: routePlanner, discovery: discovery, backgroundEnabled: backgroundTFT) } label: { Label("Navigation", systemImage: "map") }
                        NavigationLink { MediaView() } label: { Label("Music", systemImage: "music.note") }
                        NavigationLink { CommunicationView() } label: { Label("Calls & messages", systemImage: "phone") }
                        NavigationLink { RideLogView(log: rideLog, discovery: discovery) } label: { Label("Ride log", systemImage: "location") }
                        NavigationLink { WeatherToolView(discovery: discovery) } label: { Label("Weather", systemImage: "cloud.sun") }
                        NavigationLink { GarageWebhookView() } label: { Label("Garage", systemImage: "door.garage.closed") }
                        NavigationLink { LocalAssistView() } label: { Label("Local assist", systemImage: "text.quote") }
                        NavigationLink { UpdatesAndSafetyView() } label: { Label("About & updates", systemImage: "info.circle") }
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
                .confirmationDialog("Start the documented SAB pairing exchange? Motorcycle must be parked.", isPresented: $confirmSession, titleVisibility: .visible) {
                    Button("Authorize session") { discovery.beginAuthorizedSession() }
                    Button("Cancel", role: .cancel) {}
                }
                .confirmationDialog("The TFT may enter its companion display mode. Start only while parked.", isPresented: $confirmProjection, titleVisibility: .visible) {
                    Button("Start TFT test") { discovery.beginProjection() }
                    Button("Cancel", role: .cancel) {}
                }
                .onChange(of: discovery.sessionValidated) { _, validated in
                    if validated && autoRecord && rideLog.active == nil {
                        autoStartedRide = true
                        rideLog.start()
                    } else if !validated && autoStartedRide {
                        rideLog.stop(); autoStartedRide = false
                    }
                }
                .onChange(of: autoRecord) { _, enabled in
                    if !enabled && autoStartedRide { rideLog.stop(); autoStartedRide = false }
                }
                .onChange(of: demo) { _, enabled in
                    if enabled { discovery.stop(); discovery.disconnect() }
                }
            }
            .onChange(of: scenePhase) { _, phase in
                if phase == .background {
                    discovery.stop()
                    if !backgroundTFT || !discovery.projectionGranted {
                        routePlanner.stopGuidance()
                        discovery.disconnect()
                    }
                }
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
    private let assignmentService = CBUUID(string: "F0746E98-61D6-4570-BE7E-7635C65C21CB")
    private let assignmentID = CBUUID(string: "4F5FBE6B-474B-4820-833F-95BFBF525D9F")
    private let dataService = CBUUID(string: "8536E103-6771-4D4B-9702-287CB5E1340F")
    private let controlID = CBUUID(string: "D2E23443-F1AD-4293-A70B-A9FD163F7B00")
    private let functionID = CBUUID(string: "6C060578-D1D9-460A-B86F-EB97F01B2227")
    private enum ProjectionStep { case idle, services, characteristics, arm, assigning, mode, ready, frame }
    private var projectionStep: ProjectionStep = .idle
    private var assignmentChar: CBCharacteristic?
    private var controlChar: CBCharacteristic?
    private var functionChar: CBCharacteristic?
    private var armed = Set<CBUUID>()
    private var assignmentIndex = 0
    private let records = SABProjectionCodec.assignments
    private var commandID: UInt8 = 0
    private var modeReceipt = false
    private var modeGrant = false
    private var displayCapable = false
    private var musicLinked = false
    private var musicUpdates: Task<Void, Never>?
    private var pendingCard: (String, String, String)?
    private var lastNavigationCard = ""
    @Published private(set) var canStartProjection = false
    @Published private(set) var projectionGranted = false
    @Published private(set) var mirrorTitle = "No TFT card confirmed"
    @Published private(set) var mirrorLine = ""
    @Published private(set) var lastHandlebarEvent = "No handlebar event"
    private let securityService = CBUUID(string: "592C1017-9C7B-4A35-ABA6-F268592FB8FC")
    private let securityStatusID = CBUUID(string: "A65B7152-589E-4933-A426-8F729BFAD439")
    private let securityControlID = CBUUID(string: "4FA28B27-6938-48F8-980E-7C7C9ACC6C1E")
    private let securityDataID = CBUUID(string: "EBB3656F-03A5-44CE-A22C-70CFCCF5E247")
    private enum SecurityStep { case idle, services, characteristics, status, exchangeWrite, exchangeRead, validationWrite, validationRead, validated }
    private var securityStep: SecurityStep = .idle
    private var securityControl: CBCharacteristic?
    private var securityData: CBCharacteristic?
    private var privateKey: SecKey?
    private var candidateKey: Data?
    @Published private(set) var canStartSession = false
    @Published private(set) var sessionValidated = false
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
        securityStep = .idle
        securityControl = nil; securityData = nil; privateKey = nil; candidateKey = nil
        canStartSession = false; sessionValidated = false
        stopProjectionState()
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
        if projectionStep == .services {
            guard error == nil,
                  let a = peripheral.services?.first(where: { $0.uuid == assignmentService }),
                  let d = peripheral.services?.first(where: { $0.uuid == dataService }) else {
                failProjection("Projection services unavailable."); return
            }
            projectionStep = .characteristics; resetProjectionTimeout()
            peripheral.discoverCharacteristics([assignmentID], for: a)
            peripheral.discoverCharacteristics([controlID, functionID], for: d)
            return
        }
        if securityStep == .services {
            guard error == nil, let service = peripheral.services?.first(where: { $0.uuid == securityService }) else {
                stopSecurity("SAB Security service unavailable."); return
            }
            securityStep = .characteristics; resetSecurityTimeout()
            peripheral.discoverCharacteristics([securityStatusID, securityControlID, securityDataID], for: service)
            return
        }
        guard error == nil, let service = peripheral.services?.first(where: { $0.uuid == vehicleInfo }) else {
            cancelConnection("Vehicle Information service could not be verified.")
            return
        }
        message = "Connected. Discovering vehicle information…"
        peripheral.discoverCharacteristics(VehicleField.allCases.map { CBUUID(string: $0.uuid) }, for: service)
    }

    func peripheral(_ peripheral: CBPeripheral, didDiscoverCharacteristicsFor service: CBService, error: Error?) {
        guard peripheral === selected, !disconnecting else { return }
        if projectionStep == .characteristics && (service.uuid == assignmentService || service.uuid == dataService) {
            guard error == nil else { failProjection("Projection characteristic discovery failed."); return }
            if service.uuid == assignmentService {
                assignmentChar = service.characteristics?.first(where: {
                    $0.uuid == assignmentID && $0.properties.contains(.writeWithoutResponse) &&
                    ($0.properties.contains(.notify) || $0.properties.contains(.indicate)) })
                guard assignmentChar != nil else { failProjection("Assignment channel not supported."); return }
            } else {
                controlChar = service.characteristics?.first(where: {
                    $0.uuid == controlID && $0.properties.contains(.writeWithoutResponse) &&
                    ($0.properties.contains(.notify) || $0.properties.contains(.indicate)) })
                functionChar = service.characteristics?.first(where: {
                    $0.uuid == functionID && ($0.properties.contains(.notify) || $0.properties.contains(.indicate)) })
                guard controlChar != nil, functionChar != nil else { failProjection("Data or handlebar channel not supported."); return }
            }
            if let assignmentChar, let controlChar, let functionChar {
                projectionStep = .arm; armed.removeAll(); resetProjectionTimeout()
                for c in [assignmentChar, controlChar, functionChar] { peripheral.setNotifyValue(true, for: c) }
            }
            return
        }
        if service.uuid == securityService && securityStep == .characteristics {
            guard error == nil,
                  let status = service.characteristics?.first(where: { $0.uuid == securityStatusID && $0.properties.contains(.read) }),
                  let control = service.characteristics?.first(where: { $0.uuid == securityControlID && $0.properties.contains(.write) }),
                  let data = service.characteristics?.first(where: { $0.uuid == securityDataID && $0.properties.contains(.read) }) else {
                stopSecurity("Required security characteristics not available."); return
            }
            securityControl = control; securityData = data
            securityStep = .status; resetSecurityTimeout(); peripheral.readValue(for: status)
            return
        }
        guard service.uuid == vehicleInfo else { return }
        connectionTimeout?.cancel()
        connectionTimeout = nil
        guard error == nil else {
            message = "Connected, but vehicle information is unavailable."
            canStartSession = !sessionValidated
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
            canStartSession = !sessionValidated
            canStartProjection = sessionValidated && displayCapable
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
        guard peripheral === selected, !disconnecting else { return }
        if characteristic.uuid == assignmentID || characteristic.uuid == controlID || characteristic.uuid == functionID {
            receiveProjection(peripheral, characteristic: characteristic, error: error); return
        }
        if characteristic.uuid == securityStatusID || characteristic.uuid == securityDataID {
            receiveSecurity(peripheral, characteristic: characteristic, error: error)
            return
        }
        guard let field = activeRead, characteristic === vehicleCharacteristics[field] else { return }
        connectionTimeout?.cancel()
        connectionTimeout = nil
        activeRead = nil
        if let error {
            vehicleValues[field] = "Unavailable"
            // Respect operating-system or peripheral authorization. Stop rather than retrying
            // or attempting to change the security state; keep successful results visible.
            readQueue.removeAll()
            message = "Connected. Read stopped: " + error.localizedDescription
            canStartSession = !sessionValidated
            return
        }
        if field == .displayCapability { displayCapable = (characteristic.value?.first ?? 0) & 0x04 != 0 }
        vehicleValues[field] = characteristic.value.flatMap { field.decode($0) } ?? "Invalid or empty value"
        readNext(peripheral)
    }

    func beginAuthorizedSession() {
        guard canStartSession, securityStep == .idle, let peripheral = selected,
              peripheral.state == .connected, !disconnecting else { return }
        canStartSession = false
        securityStep = .services
        message = "Discovering documented SAB Security service…"
        resetSecurityTimeout()
        peripheral.discoverServices([securityService])
    }

    private func resetSecurityTimeout() {
        connectionTimeout?.cancel()
        connectionTimeout = Task { [weak self] in
            do { try await Task.sleep(for: .seconds(10)) }
            catch { return }
            self?.stopSecurity("SAB authorization timed out. No automatic retry.")
        }
    }
    private func stopSecurity(_ message: String) {
        securityStep = .idle
        privateKey = nil; candidateKey = nil; canStartSession = false
        cancelConnection(message)
    }
    private func writeSecurity(_ peripheral: CBPeripheral, payload: Data, step: SecurityStep) {
        guard let control = securityControl,
              peripheral.maximumWriteValueLength(for: .withResponse) >= payload.count else {
            stopSecurity("Negotiated BLE write length is too small."); return
        }
        securityStep = step; resetSecurityTimeout()
        peripheral.writeValue(payload, for: control, type: .withResponse)
    }
    private func sendValidation(_ peripheral: CBPeripheral, key: Data) throws {
        candidateKey = key
        let encrypted = try SABSessionCrypto.aes(SABSessionCodec.validationPlaintext, key: key, encrypt: true)
        message = "Validating session with the TFT…"
        writeSecurity(peripheral, payload: Data([1, 0]) + encrypted, step: .validationWrite)
    }
    func peripheral(_ peripheral: CBPeripheral, didWriteValueFor characteristic: CBCharacteristic, error: Error?) {
        guard peripheral === selected, !disconnecting, characteristic === securityControl else { return }
        guard securityStep == .exchangeWrite || securityStep == .validationWrite else { return }
        guard error == nil, let data = securityData else { stopSecurity("TFT refused the authorization write."); return }
        securityStep = securityStep == .exchangeWrite ? .exchangeRead : .validationRead
        resetSecurityTimeout()
        peripheral.readValue(for: data)
    }
    private func receiveSecurity(_ peripheral: CBPeripheral, characteristic: CBCharacteristic, error: Error?) {
        guard securityStep == .status || securityStep == .exchangeRead || securityStep == .validationRead else { return }
        guard error == nil, let value = characteristic.value else { stopSecurity("Security read unavailable; authorization stopped."); return }
        do {
            switch securityStep {
            case .status:
                guard characteristic.uuid == securityStatusID else { return }
                if value == Data([1]) {
                    guard let key = SABSessionCrypto.load(peripheral.identifier) else {
                        stopSecurity("TFT is secured by another session. No local key; use the normal pairing process."); return
                    }
                    try sendValidation(peripheral, key: key)
                } else if value == Data([0]) {
                    let keys = try SABSessionCrypto.generateKey()
                    privateKey = keys.privateKey
                    message = "Negotiating a new session key…"
                    writeSecurity(peripheral, payload: Data([2]) + keys.modulus, step: .exchangeWrite)
                } else { stopSecurity("Unrecognized security status."); return }
            case .exchangeRead:
                guard characteristic === securityData, let privateKey else { return }
                let key = try SABSessionCrypto.decryptExchange(value, using: privateKey)
                self.privateKey = nil
                try sendValidation(peripheral, key: key)
            case .validationRead:
                guard characteristic === securityData, let key = candidateKey, value.count > 2 else {
                    stopSecurity("Invalid validation response."); return
                }
                let plain = try SABSessionCrypto.aes(Data(value.dropFirst(2)), key: key, encrypt: false)
                guard SABSessionCodec.acceptedCounter(plain) != nil else {
                    stopSecurity("TFT did not accept the session key."); return
                }
                try SABSessionCrypto.store(key, for: peripheral.identifier)
                candidateKey = nil; privateKey = nil
                connectionTimeout?.cancel(); connectionTimeout = nil
                securityStep = .validated; sessionValidated = true
                message = "SAB session accepted. Re-reading vehicle capabilities…"
                vehicleCharacteristics.removeAll(); readQueue.removeAll(); vehicleValues.removeAll(); displayCapable = false
                peripheral.discoverServices([vehicleInfo])
                resetSecurityTimeout()
            default: return
            }
        } catch { stopSecurity("SAB session could not be validated or stored. No automatic retry.") }
    }

    func beginProjection() {
        guard canStartProjection, sessionValidated, projectionStep == .idle,
              let peripheral = selected, peripheral.state == .connected else { return }
        canStartProjection = false; projectionStep = .services
        message = "Discovering SAB projection and assignment services…"
        resetProjectionTimeout()
        peripheral.discoverServices([assignmentService, dataService])
    }

    private func stopProjectionState() {
        musicUpdates?.cancel(); musicUpdates = nil; musicLinked = false
        projectionStep = .idle; projectionGranted = false; canStartProjection = false
        assignmentChar = nil; controlChar = nil; functionChar = nil; armed.removeAll()
        modeReceipt = false; modeGrant = false; displayCapable = false
        pendingCard = nil; commandID = 0; assignmentIndex = 0; lastNavigationCard = ""
        mirrorTitle = "No TFT card confirmed"; mirrorLine = ""; lastHandlebarEvent = "No handlebar event"
    }
    private func failProjection(_ message: String) {
        stopProjectionState()
        cancelConnection(message)
    }
    private func resetProjectionTimeout() {
        connectionTimeout?.cancel()
        connectionTimeout = Task { [weak self] in
            do { try await Task.sleep(for: .seconds(5)) }
            catch { return }
            self?.failProjection("No confirmed TFT response. Projection stopped.")
        }
    }
    private func permittedWrite(_ peripheral: CBPeripheral, characteristic: CBCharacteristic, payload: Data) -> Bool {
        guard peripheral === selected, sessionValidated, !disconnecting,
              peripheral.canSendWriteWithoutResponse,
              payload.count <= peripheral.maximumWriteValueLength(for: .withoutResponse) else {
            failProjection("BLE write not available; projection stopped."); return false
        }
        peripheral.writeValue(payload, for: characteristic, type: .withoutResponse)
        return true
    }
    func peripheral(_ peripheral: CBPeripheral, didUpdateNotificationStateFor characteristic: CBCharacteristic, error: Error?) {
        guard peripheral === selected, !disconnecting,
              projectionStep == .arm, [assignmentID, controlID, functionID].contains(characteristic.uuid) else { return }
        guard error == nil, characteristic.isNotifying else { failProjection("TFT notification channel not armed."); return }
        armed.insert(characteristic.uuid)
        if armed.count == 3 {
            assignmentIndex = 0; projectionStep = .assigning
            sendAssignment(peripheral)
        }
    }
    private func sendAssignment(_ peripheral: CBPeripheral) {
        guard let assignmentChar else { failProjection("Missing assignment channel."); return }
        if assignmentIndex < records.count {
            message = "TFT assignment \(assignmentIndex + 1)/\(records.count)…"
            resetProjectionTimeout()
            _ = permittedWrite(peripheral, characteristic: assignmentChar, payload: records[assignmentIndex])
        } else {
            guard permittedWrite(peripheral, characteristic: assignmentChar, payload: Data([3])), let controlChar else { return }
            projectionStep = .mode; modeReceipt = false; modeGrant = false
            commandID = 1; resetProjectionTimeout()
            message = "Waiting for the TFT to grant companion display mode…"
            _ = permittedWrite(peripheral, characteristic: controlChar, payload: SABProjectionCodec.requestMode(id: commandID))
        }
    }
    private func receiveProjection(_ peripheral: CBPeripheral, characteristic: CBCharacteristic, error: Error?) {
        guard projectionStep != .idle else { return }
        guard error == nil, let value = characteristic.value else { failProjection("TFT notification failed."); return }
        switch characteristic.uuid {
        case assignmentID:
            guard projectionStep == .assigning, assignmentIndex < records.count else { return }
            switch SABProjectionCodec.assignmentAnswer(value, to: records[assignmentIndex]) {
            case .accepted: assignmentIndex += 1; sendAssignment(peripheral)
            case .rejected: failProjection("TFT rejected an assignment. No blind projection.")
            case .unrelated: break
            }
        case controlID:
            if projectionStep == .mode {
                switch SABProjectionCodec.receipt(value, command: 0x0a, id: commandID) {
                case .accepted: modeReceipt = true; confirmGrant()
                case .rejected: failProjection("TFT rejected companion mode.")
                case .unrelated: break
                }
            } else if projectionStep == .frame {
                switch SABProjectionCodec.receipt(value, command: 1, id: commandID) {
                case .accepted:
                    connectionTimeout?.cancel(); connectionTimeout = nil
                    if let card = pendingCard { mirrorTitle = card.0; mirrorLine = [card.1, card.2].filter { !$0.isEmpty }.joined(separator: " • ") }
                    pendingCard = nil; projectionStep = .ready
                    message = "TFT accepted the display card."
                case .rejected: failProjection("TFT rejected the display card.")
                case .unrelated: break
                }
            }
        case functionID:
            guard let code = value.first else { return }
            if code == 9, projectionStep == .mode { modeGrant = true; confirmGrant(); return }
            if code == 10 {
                if projectionGranted { failProjection("TFT returned to native display; projection disconnected.") }
                else { modeGrant = false }
                return
            }
            guard projectionGranted, (1...8).contains(code) else { return }
            let names = ["Previous", "Next", "Back", "Select", "Volume up", "Volume down", "Mute", "Menu"]
            lastHandlebarEvent = names[Int(code)-1]
            if musicLinked && MPMediaLibrary.authorizationStatus() == .authorized {
                let p = MPMusicPlayerController.systemMusicPlayer
                switch code {
                case 1: p.skipToPreviousItem()
                case 2: p.skipToNextItem()
                case 4: if p.playbackState == .playing { p.pause() } else { p.play() }
                default: break
                }
            }
        default: break
        }
    }
    private func confirmGrant() {
        guard projectionStep == .mode, modeReceipt, modeGrant else { return }
        connectionTimeout?.cancel(); connectionTimeout = nil
        projectionStep = .ready; projectionGranted = true
        message = "TFT explicitly granted companion mode."
    }
    func showTestCard() {
        musicUpdates?.cancel(); musicUpdates = nil; musicLinked = false
        sendCard("OpenSAB", "iOS connected", "Parked test")
    }
    private func sendCard(_ header: String, _ line1: String, _ line2: String) {
        guard projectionGranted, modeGrant, projectionStep == .ready,
              let peripheral = selected, let controlChar else { return }
        commandID = commandID == 255 ? 1 : commandID + 1
        pendingCard = (header,line1,line2)
        projectionStep = .frame; resetProjectionTimeout()
        _ = permittedWrite(peripheral, characteristic: controlChar, payload: SABProjectionCodec.liveCard(id: commandID, header: header, line1: line1, line2: line2))
    }
    func showInfoCard(header: String, line1: String, line2: String) {
        guard projectionGranted, projectionStep == .ready else { return }
        musicUpdates?.cancel(); musicUpdates = nil; musicLinked = false
        sendCard(header, line1, line2)
    }
    func showNavigationCard(instruction: String, distance: String) {
        guard projectionGranted, projectionStep == .ready else { return }
        let unique = instruction + "|" + distance
        guard unique != lastNavigationCard else { return }
        musicUpdates?.cancel(); musicUpdates = nil; musicLinked = false
        lastNavigationCard = unique
        sendCard("Navigation", instruction, distance)
    }
    func stopNavigationCard() {
        lastNavigationCard = ""
        if projectionGranted && projectionStep == .ready { showTestCard() }
    }
    func linkAppleMusic() {
        guard projectionGranted, MPMediaLibrary.authorizationStatus() == .authorized else {
            message = "Open the Music screen and authorize Apple Music first."; return
        }
        musicLinked = true; musicUpdates?.cancel()
        musicUpdates = Task { [weak self] in
            var last = ""
            while !Task.isCancelled {
                guard let self, self.projectionGranted, self.musicLinked else { return }
                let player = MPMusicPlayerController.systemMusicPlayer
                let track = player.nowPlayingItem?.title ?? "Nothing playing"
                let artist = player.nowPlayingItem?.artist ?? ""
                let identity = track + "|" + artist
                if identity != last && self.projectionStep == .ready {
                    self.sendCard("Music", track, artist); last = identity
                }
                do { try await Task.sleep(for: .seconds(2)) } catch { return }
            }
        }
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
