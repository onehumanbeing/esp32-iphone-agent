import CoreBluetooth
import Foundation

/// CoreBluetooth central for the board: scan, connect (bonding happens on the first `net` read), command
/// writes, status / reply / video notifies. Reconnects on its own; restores state when iOS relaunches the app.
@MainActor final class BoardLink: NSObject, ObservableObject, BoardTransport {
    struct Found: Identifiable, Equatable {
        let id: UUID
        let name: String
        let rssi: Int
    }

    @Published private(set) var state: CBManagerState = .unknown
    @Published private(set) var found: [Found] = []
    @Published private(set) var scanning = false
    private(set) var scanStarted = 0.0  // now() when the last scan began (BoardPick.sole waits for others to show)
    @Published private(set) var connected = false  // subscribed and ready for commands
    @Published private(set) var connecting = false
    @Published private(set) var linking = false    // connected over the air, pairing / subscribing
    @Published private(set) var pairedID: UUID?
    @Published private(set) var name = ""
    @Published private(set) var status: BoardStatus? { didSet { if let status { lastStatus = status } } }
    /// The last status the board sent, kept when `status` is dropped with a wireless board's link: a run that ends
    /// because the board went away still says which firmware and input link it was on (run_end `fw`, `transport`).
    private(set) var lastStatus: BoardStatus?
    @Published private(set) var net: NetConfig?
    @Published private(set) var lastError = ""
    @Published private(set) var pairingLost = false  // iOS and the board disagree about their bond: see forgetBoard
    @Published private(set) var signalStrength: Int?

    let commands = CommandChannel()
    var onVideo: ((Data) -> Void)?
    var onStatus: ((BoardStatus) -> Void)?
    var onLinkUp: (() -> Void)?
    var onLinkDown: (() -> Void)?
    private var lastNotify = 0.0  // last notification of any kind, to tell a supervision timeout from a peer drop
    private var statusRevision = 0
    private var revisionAtDisconnect = 0
    private var wirelessBoardID: UUID?
    private var currentStatus: BoardStatus? { statusRevision == revisionAtDisconnect ? nil : status }
    var needsWirelessPointer: Bool {
        if let currentStatus { return currentStatus.isWirelessHID && (!connected || !currentStatus.inputReady) }
        return wirelessBoardID != nil && pairedID == wirelessBoardID
    }
    private var readySince = 0.0
    var log: (String) -> Void = { print($0) }

    private var central: CBCentralManager!
    private var peripheral: CBPeripheral?
    private var chars: [CBUUID: CBCharacteristic] = [:]
    private var subscribed = Set<CBUUID>()
    private var netWaiters: [CheckedContinuation<NetConfig, Error>] = []
    private static let pairedKey = "pairedBoard"
    private var statusReads: Task<Void, Never>?
    private var scanDeadline: Task<Void, Never>?
    private var connectionDeadline: Task<Void, Never>?
    private var retryTask: Task<Void, Never>?
    private var failures = 0  // connect/setup failures in a row, for the retry back-off
    private var candidates: [UUID: CBPeripheral] = [:]
    /// The name each board advertised last. CBPeripheral.name is iOS's cached copy: after a reflash with another
    /// `--name` the app connected as "ESP32 Agent 6AD5" while the board advertised "Manina02 6AD5" (2026-11-26).
    private var advertised: [UUID: String] = [:]
    let mock: Bool  // demo data: no Bluetooth, every command answers ok (MockMode)

    init(mock: Bool = false) {
        self.mock = mock
        super.init()
        commands.boardStatus = { [weak self] in self?.currentStatus }
        pairedID = UserDefaults.standard.string(forKey: Self.pairedKey).flatMap(UUID.init)
        commands.transport = self
        if mock { return }
        central = CBCentralManager(delegate: self, queue: .main, options: [
            CBCentralManagerOptionRestoreIdentifierKey: "iphone-agent-central",
            CBCentralManagerOptionShowPowerAlertKey: true,
        ])
    }

    var isConnected: Bool { connected }
    var mtu: Int { peripheral.map { $0.maximumWriteValueLength(for: .withoutResponse) + 3 } ?? 0 }

    // MARK: - scan / pair

    /// Refresh readiness without forgetting pairing or changing streaming/gesture state.
    func refreshStatus() async throws {
        if mock { return }
        guard state == .poweredOn else {
            throw DeviceError(message: String(localized: "Turn on Bluetooth to refresh the board status."))
        }
        if !connected {
            if pairedID != nil { reconnect() }
            else if !scanning { scan() }
            let deadline = now() + 8
            while !connected && now() < deadline && (connecting || linking || scanning) {
                try await Task.sleep(for: .milliseconds(200))
            }
        }
        guard connected, let peripheral, let characteristic = chars[BoardUUID.status] else {
            let message = !lastError.isEmpty ? lastError : pairedID == nil
                ? String(localized: "Tap Board to choose a device.")
                : String(localized: "Still reconnecting. Keep the board nearby.")
            throw DeviceError(message: message)
        }
        let revision = statusRevision
        peripheral.readValue(for: characteristic)
        peripheral.readRSSI()
        let deadline = now() + 3
        while connected && revision == statusRevision && now() < deadline {
            try await Task.sleep(for: .milliseconds(100))
        }
        guard connected, statusRevision != revision else {
            throw DeviceError(message: String(localized: "No fresh board status received. Try again."))
        }
    }

    func scan() {
        guard state == .poweredOn, !mock, !connected, !connecting, !linking else { return }
        found = []
        lastError = ""
        scanning = true
        scanStarted = now()
        central.scanForPeripherals(withServices: [BoardUUID.service], options: nil)
        log("BLE scanning for board service")
        scanDeadline?.cancel()
        scanDeadline = Task { [weak self] in
            guard (try? await Task.sleep(nanoseconds: 12_000_000_000)) != nil, let self, self.scanning else { return }
            self.stopScan()
            if self.found.isEmpty {
                self.lastError = String(localized: "No board found. Check its power, keep it nearby, and scan again.")
            }
        }
        // A board already connected by another app may no longer advertise.
        for p in central.retrieveConnectedPeripherals(withServices: [BoardUUID.service]) {
            discovered(p, name: p.name ?? BoardName.current, rssi: 0)
        }
    }

    func stopScan() {
        scanDeadline?.cancel()
        central?.stopScan()
        scanning = false
    }

    /// Connect to a board and remember it; reading `net` then triggers the iOS pairing prompt.
    func pair(_ id: UUID) {
        if id != pairedID { status = nil; lastStatus = nil; wirelessBoardID = nil }
        if mock { return mockPair(id) }
        stopScan()
        pairedID = id
        lastError = ""
        if let previous = peripheral, previous.identifier != id {
            peripheral = nil
            central.cancelPeripheralConnection(previous)
            setDisconnected()
        }
        peripheral = candidates[id]
        reconnect()
    }

    /// Ask the board to erase its bonds, then forget it here. iOS keeps its own bond: the user removes
    /// "ESP32 Agent" in Settings > Bluetooth (apps cannot do that).
    func unpair() async {
        _ = try? await commands.send("unpair")
        forget()
    }

    /// Forget the board in the app only.
    func forget() {
        retryTask?.cancel()
        connectionDeadline?.cancel()
        let previous = peripheral
        peripheral = nil
        if let previous { central?.cancelPeripheralConnection(previous) }
        pairedID = nil
        status = nil
        lastStatus = nil
        wirelessBoardID = nil
        signalStrength = nil
        UserDefaults.standard.removeObject(forKey: Self.pairedKey)
        setDisconnected()
    }

    func retryDiscovery() {
        forget()
        lastError = ""
        scan()
    }

    private func discovered(_ p: CBPeripheral, name: String, rssi: Int) {
        candidates[p.identifier] = p
        if rssi < 0, p.identifier == pairedID { signalStrength = rssi }  // another board's signal is not ours
        let item = Found(id: p.identifier, name: name, rssi: rssi)
        if let i = found.firstIndex(where: { $0.id == item.id }) { found[i] = item } else { found.append(item) }
        log("BLE found \(name), RSSI \(rssi)")
        // Developer launch flag (devicectl ... -pair-first): pair the first board found, no taps needed.
        if pairedID == nil && ProcessInfo.processInfo.arguments.contains("-pair-first") { return pair(p.identifier) }
        if p.identifier == pairedID && !connected && !linking && !connecting {
            stopScan()
            peripheral = p
            reconnect()
        }
    }

    /// A failed connect or setup. A paired board is tried again (a timeout or failed encryption is often a busy
    /// radio, e.g. right as Screen Mirroring starts: 2026-10-19), backing off to 30 s; firmware problems are not.
    private var encryptFailures = 0

    /// The board takes new phones only in the 3 minutes after power-on (ble_link.cpp PAIR_WINDOW_MS); outside them
    /// it drops a new bond, and iOS then keeps a bond the board no longer has. Fix: replug the board, forget it on
    /// the phone, pair again. Apps cannot forget a bond themselves.
    static var forgetBoard: String {
        String(localized: "Pairing failed. Replug the board, then forget \(BoardName.current) in Settings › Bluetooth.")
    }

    /// iOS says "Peer removed pairing information" when the board was reflashed or refused a new bond.
    private func describe(_ error: Error?) -> String {
        if (error as? CBError)?.code == .peerRemovedPairingInformation { pairingLost = true; return Self.forgetBoard }
        return error?.localizedDescription ?? "connect failed"
    }

    private func failConnection(_ message: String, retry: Bool = true) {
        retryTask?.cancel()
        // The board no longer knows this phone's pairing keys (e.g. it was reflashed or paired with other
        // devices): iOS keeps failing to encrypt until the phone forgets the board, so say how.
        encryptFailures = message.localizedCaseInsensitiveContains("encrypt") ? encryptFailures + 1 : 0
        if encryptFailures >= 2 { pairingLost = true }
        lastError = pairingLost ? Self.forgetBoard : message
        log("BLE setup failed: \(message)")
        let previous = peripheral
        peripheral = nil
        setDisconnected()
        stopScan()
        if let previous { central.cancelPeripheralConnection(previous) }
        guard retry, pairedID != nil else { return }
        failures += 1
        let delay = min(30, 3 * Double(failures))
        retryTask = Task { [weak self] in
            guard (try? await Task.sleep(nanoseconds: UInt64(delay * 1e9))) != nil else { return }
            self?.reconnect()
        }
    }

    private func reconnect() {
        guard state == .poweredOn, !mock, !connected, !connecting, !linking, let id = pairedID else { return }
        if peripheral?.identifier != id {
            peripheral = central.retrievePeripherals(withIdentifiers: [id]).first
        }
        guard let peripheral else {  // iOS does not know it (yet): find it by scanning, then connect
            lastError = "board not found; scanning"
            if !scanning { scan() }
            return
        }
        peripheral.delegate = self
        name = advertised[peripheral.identifier] ?? peripheral.name ?? name
        BoardName.seen(name)
        connecting = true
        log("BLE connecting to \(name)")
        connectionDeadline?.cancel()
        connectionDeadline = Task { [weak self] in
            guard (try? await Task.sleep(nanoseconds: 30_000_000_000)) != nil, let self, !self.connected else { return }
            self.failConnection(String(localized: "Connection timed out. Keep the board nearby and try again."))
        }
        if peripheral.state == .connected {
            connecting = false
            linking = true
            peripheral.discoverServices([BoardUUID.service])
        } else { central.connect(peripheral, options: nil) }
    }

    // MARK: - net

    /// Read the network config (the first read pairs the phone with the board). `fresh`: read it again, e.g. for
    /// the board's address: read while it was still joining Wi-Fi after power-on it stays empty (2026-11-06).
    func readNet(fresh: Bool = false) async throws -> NetConfig {
        if !fresh, connected, let net { return net }
        guard let peripheral, let c = chars[BoardUUID.net] else { throw DeviceError(message: "board not connected") }
        return try await withCheckedThrowingContinuation { cont in
            netWaiters.append(cont)
            peripheral.readValue(for: c)
        }
    }

    func writeNet(_ config: NetConfig) throws {
        guard let peripheral, let c = chars[BoardUUID.net] else { throw DeviceError(message: "board not connected") }
        peripheral.writeValue(try JSONEncoder().encode(config), for: c, type: .withResponse)
    }

    // MARK: - BoardTransport

    func write(_ line: String) throws {
        if mock, connected { return mockReply(line) }
        guard let peripheral, let c = chars[BoardUUID.cmd], connected else {
            throw DeviceError(message: "board not connected")
        }
        let data = Data(line.utf8)
        let fast = data.count <= peripheral.maximumWriteValueLength(for: .withoutResponse)
            && c.properties.contains(.writeWithoutResponse) && peripheral.canSendWriteWithoutResponse
        peripheral.writeValue(data, for: c, type: fast ? .withoutResponse : .withResponse)  // long writes need a response
    }

    var maxWrite: Int { peripheral?.maximumWriteValueLength(for: .withoutResponse) ?? 20 }

    func writeIfIdle(_ line: String) -> Bool {
        guard !mock, let peripheral, let c = chars[BoardUUID.cmd], connected,
              c.properties.contains(.writeWithoutResponse), peripheral.canSendWriteWithoutResponse else { return false }
        let data = Data(line.utf8)
        guard data.count <= peripheral.maximumWriteValueLength(for: .withoutResponse) else { return false }
        peripheral.writeValue(data, for: c, type: .withoutResponse)
        return true
    }

    func dropLink() {
        guard let peripheral, !mock else { return }
        central.cancelPeripheralConnection(peripheral)  // didDisconnect reconnects
    }

    // MARK: - demo data

    /// Demo onboarding: Bluetooth is on and one board is nearby, not paired yet.
    func mockFound() {
        state = .poweredOn
        pairedID = nil
        found = [Found(id: UUID(), name: "\(AppName.current) 7C3E", rssi: -58)]
    }

    private func mockPair(_ id: UUID) {
        scanning = true
        Task { @MainActor in
            try? await Task.sleep(nanoseconds: 1_200_000_000)
            scanning = false
            mockConnect(name: "\(AppName.current) 7C3E",
                        net: NetConfig(mode: "ap", ssid: "ESP32Agent-7C3E", pass: "demo-pass", ip: "192.168.4.1"))
        }
    }

    /// Pretend a board is paired and connected (MockMode).
    func mockConnect(name: String, net: NetConfig) {
        state = .poweredOn
        self.name = name
        self.net = net
        pairedID = pairedID ?? UUID()
        found = [Found(id: UUID(), name: "\(AppName.current) 7C3E", rssi: -71)]
        status = currentStatus
        connected = true
        commands.linkUp()
        onLinkUp?()
    }

    func updateStatus(_ s: BoardStatus) {
        let merged = (currentStatus?.merged(with: s) ?? s).seen(by: DeviceInfo.model)
        // Either transport: the pointer the app tracked is gone (Bluetooth dropped, USB unplugged or asleep), so
        // in-flight moves and the known position no longer hold.
        if status?.inputReady == true && !merged.inputReady { commands.inputLinkLost() }
        wirelessBoardID = merged.isWirelessHID ? (peripheral?.identifier ?? pairedID) : nil
        // The board's own name beats both iOS's cache and an advertisement seen before a restart.
        if let board = merged.name, !board.isEmpty, board != name {
            log("board name: \(board) (was \(name.isEmpty ? "–" : name))")
            name = board
            BoardName.seen(board)
            if let id = peripheral?.identifier { advertised[id] = board }
        }
        statusRevision += 1
        status = merged
        onStatus?(merged)
        commands.flushUI()  // StopWatchUI: nothing for other boards
    }

    private func mockReply(_ line: String) {
        let parts = line.split(separator: " ").map(String.init)
        let extra = parts.count > 1 && parts[1] == "bench" ? " 6400" : ""
        Task { @MainActor in
            try? await Task.sleep(nanoseconds: 40_000_000)
            commands.handleReply("\(parts[0]) ok" + extra)
        }
    }

    /// Notifies may be shortened on a small MTU; read the full status every 5 s and merge it. The board notifies
    /// its status every second, so 5 s of silence (while this loop kept running) means it was unplugged: drop the
    /// link now instead of waiting for the Bluetooth timeout; the pending connect picks it up when it is back.
    private func startFullStatusReads() {
        statusReads?.cancel()
        statusReads = Task { [weak self] in
            var tick = 0, lastTick = now()
            while !Task.isCancelled {
                guard let self, self.connected, let p = self.peripheral, let c = self.chars[BoardUUID.status] else { return }
                if tick % 5 == 0 { p.readValue(for: c); p.readRSSI() }
                if now() - lastTick < 2 && now() - self.lastNotify > 5 {
                    DebugLog.write(String(format: "BLE: no notification for %.0f s; dropping the link", now() - self.lastNotify))
                    return self.dropLink()
                }
                tick += 1
                lastTick = now()
                try? await Task.sleep(nanoseconds: 1_000_000_000)
            }
        }
    }

    func setDisconnected() {
        statusReads?.cancel()
        connectionDeadline?.cancel()
        connecting = false
        net = nil
        revisionAtDisconnect = statusRevision
        if status?.isWirelessHID == true { status = nil }
        let was = connected
        connected = false
        linking = false
        chars = [:]
        subscribed = []
        commands.linkDown()
        netWaiters.forEach { $0.resume(throwing: DeviceError(message: "board disconnected")) }
        netWaiters = []
        if was {
            log("board disconnected")
            onLinkDown?()
        }
    }
}

extension BoardLink: CBCentralManagerDelegate {
    nonisolated func centralManagerDidUpdateState(_ central: CBCentralManager) {
        MainActor.assumeIsolated {
            state = central.state
            log("BLE state \(central.state.rawValue)")
            if central.state == .poweredOn {
                if pairedID == nil && ProcessInfo.processInfo.arguments.contains("-pair-first") { scan() } else { reconnect() }
            } else { stopScan(); setDisconnected() }
        }
    }

    nonisolated func centralManager(_ central: CBCentralManager, willRestoreState dict: [String: Any]) {
        MainActor.assumeIsolated {
            if let restored = (dict[CBCentralManagerRestoredStatePeripheralsKey] as? [CBPeripheral])?.first {
                peripheral = restored
                restored.delegate = self
                log("restored board link after relaunch")
            }
        }
    }

    nonisolated func centralManager(_ central: CBCentralManager, didDiscover p: CBPeripheral,
                                    advertisementData: [String: Any], rssi: NSNumber) {
        MainActor.assumeIsolated {
            let local = advertisementData[CBAdvertisementDataLocalNameKey] as? String
            if let local { advertised[p.identifier] = local }
            let name = local ?? advertised[p.identifier] ?? p.name ?? BoardName.current
            BoardName.seen(name)
            discovered(p, name: name, rssi: rssi.intValue)
        }
    }

    nonisolated func centralManager(_ central: CBCentralManager, didConnect p: CBPeripheral) {
        MainActor.assumeIsolated {
            guard p === peripheral else { return }
            connecting = false
            name = advertised[p.identifier] ?? p.name ?? name
            BoardName.seen(name)
            linking = true
            log("board connected, discovering")
            p.discoverServices([BoardUUID.service])
        }
    }

    nonisolated func centralManager(_ central: CBCentralManager, didFailToConnect p: CBPeripheral, error: Error?) {
        MainActor.assumeIsolated {
            guard p === peripheral else { return }
            lastError = describe(error)
            let e = error as NSError?
            DebugLog.write("BLE connect failed: \(e?.domain ?? "-") \(e?.code ?? 0): \(lastError)")
            failConnection(lastError)
        }
    }

    nonisolated func centralManager(_ central: CBCentralManager, didDisconnectPeripheral p: CBPeripheral,
                                    error: Error?) {
        MainActor.assumeIsolated {
            guard p === peripheral else { return }
            let e = error as NSError?
            DebugLog.write(String(format: "BLE disconnect: %@ %d: %@; last notification %.1f s ago; link up %.0f s",
                                  e?.domain ?? "no error", e?.code ?? 0, e?.localizedDescription ?? "-",
                                  lastNotify > 0 ? now() - lastNotify : -1, readySince > 0 ? now() - readySince : -1))
            // Dropped while pairing (before the encrypted read): the board refused this phone, outside its window.
            if linking && (error as? CBError)?.code == .peripheralDisconnected { pairingLost = true }
            setDisconnected()
            if let error { lastError = pairingLost ? Self.forgetBoard : describe(error) }
            retryTask?.cancel()
            retryTask = Task { [weak self] in
                guard (try? await Task.sleep(nanoseconds: 2_000_000_000)) != nil else { return }
                self?.reconnect()
            }
        }
    }
}

extension BoardLink: CBPeripheralDelegate {
    nonisolated func peripheral(_ p: CBPeripheral, didReadRSSI RSSI: NSNumber, error: Error?) {
        MainActor.assumeIsolated {
            guard p === peripheral, error == nil else { return }
            signalStrength = RSSI.intValue
            log("BLE signal \(RSSI.intValue) dBm")
        }
    }

    nonisolated func peripheral(_ p: CBPeripheral, didDiscoverServices error: Error?) {
        MainActor.assumeIsolated {
            guard p === peripheral else { return }
            if let error { failConnection(error.localizedDescription); return }
            guard let service = p.services?.first(where: { $0.uuid == BoardUUID.service }) else {
                failConnection(String(localized: "Board service missing. Check the board firmware."), retry: false)
                return
            }
            p.discoverCharacteristics(BoardUUID.all, for: service)
        }
    }

    nonisolated func peripheral(_ p: CBPeripheral, didDiscoverCharacteristicsFor service: CBService, error: Error?) {
        MainActor.assumeIsolated {
            guard p === peripheral else { return }
            if let error { failConnection(error.localizedDescription); return }
            let available = Set((service.characteristics ?? []).map(\.uuid))
            guard available.isSuperset(of: BoardUUID.all) else {
                failConnection(String(localized: "Board firmware is missing required features. Update the firmware."), retry: false); return
            }
            for c in service.characteristics ?? [] {
                chars[c.uuid] = c
                if [BoardUUID.reply, BoardUUID.status, BoardUUID.video].contains(c.uuid) { p.setNotifyValue(true, for: c) }
            }
        }
    }

    nonisolated func peripheral(_ p: CBPeripheral, didUpdateNotificationStateFor c: CBCharacteristic, error: Error?) {
        MainActor.assumeIsolated {
            guard p === peripheral else { return }
            if let error { failConnection("subscribe \(c.uuid): \(error.localizedDescription)"); return }
            guard c.isNotifying else { return }
            subscribed.insert(c.uuid)
            if !connected && subscribed.isSuperset(of: [BoardUUID.reply, BoardUUID.status, BoardUUID.video]) {
                // Reading the encrypted characteristic triggers pairing before setup is marked ready.
                if let netChar = chars[BoardUUID.net] { p.readValue(for: netChar) }
            }
        }
    }

    nonisolated func peripheral(_ p: CBPeripheral, didUpdateValueFor c: CBCharacteristic, error: Error?) {
        MainActor.assumeIsolated {
            guard p === peripheral else { return }
            lastNotify = now()
            if c.uuid == BoardUUID.net {
                let waiters = netWaiters
                netWaiters = []
                if let error {
                    waiters.forEach { $0.resume(throwing: error) }
                    if linking { failConnection(error.localizedDescription) }
                } else if let v = c.value, let config = try? JSONDecoder().decode(NetConfig.self, from: v) {
                    net = config
                    if linking && subscribed.isSuperset(of: [BoardUUID.reply, BoardUUID.status, BoardUUID.video]) {
                        connectionDeadline?.cancel()
                        stopScan()
                        // Keep offline diagnostics until reconnect; a status may already have arrived during pairing.
                        status = currentStatus
                        connected = true
                        linking = false
                        lastError = ""
                        pairingLost = false
                        pairedID = p.identifier
                        UserDefaults.standard.set(p.identifier.uuidString, forKey: Self.pairedKey)
                        readySince = now()
                        commands.linkUp()
                        startFullStatusReads()
                        onLinkUp?()
                        log("board ready, encrypted configuration read (MTU \(mtu))")
                        failures = 0; encryptFailures = 0
                    }
                    waiters.forEach { $0.resume(returning: config) }
                } else {
                    waiters.forEach { $0.resume(throwing: DeviceError(message: "bad net config")) }
                }
                return
            }
            guard error == nil, let v = c.value else { return }
            switch c.uuid {
            case BoardUUID.video: onVideo?(v)
            case BoardUUID.reply: commands.handleReply(String(decoding: v, as: UTF8.self))
            case BoardUUID.status:
                if let s = BoardStatus.decode(v) { updateStatus(s) }
            default: break
            }
        }
    }
}

/// The name the board shows in Screen Mirroring and Bluetooth, without its " 1A2B" suffix. Texts that point at it
/// use the board last seen (kept across launches): firmware builds can carry different names. Before any board
/// was seen it is the app's own name, which a board on this build's firmware carries too.
enum BoardName {
    static let key = "boardFamilyName"
    /// Before any board was seen: the firmware's own default, not the app's name (a store build is "Manina AI",
    /// its board still "ESP32 Agent").
    nonisolated static var current: String { UserDefaults.standard.string(forKey: key) ?? "ESP32 Agent" }

    /// "ESP32 Agent 7C3E" → "ESP32 Agent"; a name without the suffix is kept whole.
    nonisolated static func family(_ name: String) -> String? {
        let parts = name.split(separator: " ")
        let suffixed = parts.count > 1 && parts.last!.count == 4 && parts.last!.allSatisfy(\.isHexDigit)
        let family = (suffixed ? parts.dropLast() : parts[...]).joined(separator: " ")
        return family.isEmpty ? nil : family
    }

    nonisolated static func seen(_ name: String) {
        guard let family = family(name), family != UserDefaults.standard.string(forKey: key) else { return }
        UserDefaults.standard.set(family, forKey: key)
    }
}

/// Which board to pair when several are nearby. Boards show up one by one as the scan hears them, and one already
/// connected to this iPhone (as its keyboard, from an earlier pairing) is listed the moment the scan starts: pairing
/// "the only one found" at once paired whichever came first, not necessarily the one the user meant.
enum BoardPick {
    /// Seconds a scan listens before a lone board counts as the only one nearby.
    static let settle = 4.0

    /// Nearest first (strongest signal); a board whose signal is not known yet (0) last.
    static func ordered(_ found: [BoardLink.Found]) -> [BoardLink.Found] {
        found.enumerated().sorted { a, b in
            let (x, y) = (a.element.rssi < 0 ? a.element.rssi : Int.min, b.element.rssi < 0 ? b.element.rssi : Int.min)
            return x != y ? x > y : a.offset < b.offset
        }.map(\.element)
    }

    /// The board to pair without asking: the only one found once the scan has listened `settle` seconds. nil while
    /// others may still show up, and when there are several (the user picks one by name).
    static func sole(_ found: [BoardLink.Found], scanAge: Double) -> BoardLink.Found? {
        found.count == 1 && scanAge >= settle ? found.first : nil
    }
}
