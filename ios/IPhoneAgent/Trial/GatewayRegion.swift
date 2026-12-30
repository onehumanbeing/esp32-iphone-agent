import Foundation
import Network

/// The gateway's two regions (2026-12-06): `sg.llm.…` (Singapore) and `us.llm.…` (United States). `llm.…` itself is
/// GeoDNS, which goes by where the DNS resolver sits, not by how fast the phone reaches each one (behind a proxy, the
/// resolver may sit in the other region). So the app measures both and keeps the faster (Henry 2026-12-06: free line and
/// Manina AI key alike). Each region keeps its own device enrollment, so Trial keeps one device token per region.
enum GatewayRegion: String, CaseIterable, Codable, Sendable {
    case sg, us
    var other: GatewayRegion { self == .sg ? .us : .sg }
    var title: String { self == .sg ? String(localized: "Singapore") : String(localized: "United States") }
}

/// Which region the gateway's calls go to. Thread-safe: LLMClient reads it off the main actor.
final class GatewayRouter: @unchecked Sendable {
    static let shared = GatewayRouter(origin: Trial.origin)

    /// Switch only when the other region is clearly faster: both by this share and by this many ms.
    nonisolated static let switchShare = 0.3, switchMs = 40.0
    /// A new probe when the app comes to the front this long after the last one (network changes probe at once).
    nonisolated static let probeEvery: TimeInterval = 10 * 60
    /// Network changes probe again at once, but not within this long of the last probe (a flapping link).
    nonisolated static let probeGap: TimeInterval = 60

    let origin: String
    /// Region hosts exist only for the `llm.…` gateway origins; any other origin (a dev host) is used as it is.
    let regional: Bool
    private let lock = NSLock()
    private let defaults: UserDefaults
    private var chosen: GatewayRegion?
    private var pinned: GatewayRegion?
    private(set) var lastMs: [GatewayRegion: Double] = [:]
    private(set) var probedAt: Date?
    private var probing = false
    private var monitor: NWPathMonitor?
    private var lastPath: String?

    init(origin: String, defaults: UserDefaults = .standard) {
        self.origin = origin
        self.defaults = defaults
        regional = URL(string: origin)?.host?.lowercased().hasPrefix("llm.") == true
        // until the first probe: the last choice, else Singapore
        chosen = regional ? (defaults.string(forKey: Self.storeKey).flatMap(GatewayRegion.init) ?? .sg) : nil
    }
    private static let storeKey = "gatewayRegion"

    /// The region calls go to now: the run's own while one is pinned, else the measured choice. nil: no regions.
    var region: GatewayRegion? { lock.withLock { pinned ?? chosen } }
    var liveOrigin: String { origin(for: region) }

    func origin(for region: GatewayRegion?) -> String {
        guard let region, var parts = URLComponents(string: origin), let host = parts.host else { return origin }
        parts.host = region.rawValue + "." + host
        return parts.string ?? origin
    }

    /// The same URL on the region now in use (a URL on the free line's host, saved before or built from `origin`).
    func routed(_ url: URL) -> URL {
        guard let region, let host = url.host, AIConsent.service(host) == AIConsent.service(URL(string: origin)?.host ?? ""),
              var parts = URLComponents(url: url, resolvingAgainstBaseURL: false),
              let base = URL(string: origin)?.host else { return url }
        parts.host = region.rawValue + "." + base
        return parts.url ?? url
    }

    /// A run keeps its region from its first call to its last (lease, key run, keep-alive and model calls).
    func pin(_ region: GatewayRegion?) { lock.withLock { pinned = region } }
    func unpin() { lock.withLock { pinned = nil } }

    /// The region to use after a probe: the fastest when the current one didn't answer, else the current one unless
    /// the other is faster by both `switchShare` and `switchMs`.
    nonisolated static func pick(current: GatewayRegion?, ms: [GatewayRegion: Double]) -> GatewayRegion? {
        guard let best = ms.min(by: { $0.value < $1.value }) else { return current }
        guard let current, let mine = ms[current] else { return best.key }
        let clearlyFaster = mine - best.value >= switchMs && best.value <= mine * (1 - switchShare)
        return best.key != current && clearlyFaster ? best.key : current
    }

    /// Measure both regions (one GET /v1/status each, in parallel: free, no key, no model, a few dozen bytes) and
    /// switch when the other is clearly faster. Returns whether the region changed. `busy`: a run is under way, nothing is switched (its region stays to its end).
    @discardableResult func probe(busy: Bool = false) async -> Bool {
        guard regional, !busy else { return false }
        let start = lock.withLock { () -> Bool in
            if probing { return false }
            probing = true
            return true
        }
        guard start else { return false }
        defer { lock.withLock { probing = false } }
        let ms = await withTaskGroup(of: (GatewayRegion, Double?).self) { group in
            for region in GatewayRegion.allCases {
                let url = URL(string: origin(for: region) + "/v1/status")
                group.addTask { (region, await Self.roundTrip(url)) }
            }
            var got: [GatewayRegion: Double] = [:]
            for await (region, value) in group { if let value { got[region] = value } }
            return got
        }
        return lock.withLock {
            lastMs = ms
            probedAt = Date()
            let before = chosen, after = Self.pick(current: chosen, ms: ms)
            let line = GatewayRegion.allCases.map { "\($0.rawValue) \(ms[$0].map { String(Int($0)) + " ms" } ?? "-")" }
            DebugLog.write("gateway region: \(line.joined(separator: " / ")) → \(after?.rawValue ?? "-")"
                           + (pinned != nil ? " (run under way: from the next run)" : ""))
            guard after != before, let after else { return false }
            chosen = after
            defaults.set(after.rawValue, forKey: Self.storeKey)
            return true
        }
    }

    /// The current region didn't answer: switch to the other at once when it does. Not during a run (its lease and
    /// enrollment live in its region). Returns whether it switched.
    func failover() async -> Bool {
        guard regional, lock.withLock({ pinned == nil }), let current = region else { return false }
        guard let ms = await Self.roundTrip(URL(string: origin(for: current.other) + "/v1/status")) else { return false }
        return lock.withLock {
            guard chosen == current, pinned == nil else { return false }
            chosen = current.other
            lastMs[current.other] = ms
            defaults.set(current.other.rawValue, forKey: Self.storeKey)
            DebugLog.write("gateway region: \(current.rawValue) unreachable → \(current.other.rawValue) (\(Int(ms)) ms)")
            return true
        }
    }

    /// "Singapore · 86 ms" for Settings › Model; nil before a probe answered or without regions.
    var summary: String? {
        lock.withLock {
            guard let region = pinned ?? chosen, let ms = lastMs[region] else { return nil }
            return "\(region.title) · \(Int(ms.rounded())) ms"
        }
    }

    var due: Bool { probedAt.map { Date().timeIntervalSince($0) > Self.probeEvery } ?? true }

    /// Network changes (Wi-Fi ↔ cellular, a VPN on or off) call `changed` (only real changes, not the first report).
    func watchNetwork(_ changed: @escaping @Sendable () -> Void) {
        guard regional, monitor == nil else { return }
        let monitor = NWPathMonitor()
        self.monitor = monitor
        monitor.pathUpdateHandler = { [weak self] path in
            guard let self, path.status == .satisfied else { return }
            let kind = path.availableInterfaces.map { "\($0.type)" }.joined(separator: ",")
            let probe = self.lock.withLock { () -> Bool in
                defer { self.lastPath = kind }
                let changed = self.lastPath != nil && self.lastPath != kind  // the first report is no change
                let recent = self.probedAt.map { Date().timeIntervalSince($0) < Self.probeGap } ?? false
                return changed && !recent
            }
            if probe { changed() }
        }
        monitor.start(queue: DispatchQueue(label: "gateway-region-path"))
    }

    private static let session: URLSession = {
        let config = URLSessionConfiguration.ephemeral
        config.timeoutIntervalForRequest = 3
        config.timeoutIntervalForResource = 4
        config.httpMaximumConnectionsPerHost = 1
        return URLSession(configuration: config)
    }()

    /// One status call's round trip in ms, without DNS, TCP and TLS setup (URLSessionTaskMetrics: request sent to
    /// first response byte), so a single call reads the region's latency. nil when it didn't answer 200.
    private static func roundTrip(_ url: URL?) async -> Double? {
        guard let url else { return nil }
        var request = URLRequest(url: url)
        request.cachePolicy = .reloadIgnoringLocalCacheData
        let timing = Timing(), started = Date()
        guard let (_, response) = try? await session.data(for: request, delegate: timing),
              let http = response as? HTTPURLResponse, http.statusCode == 200 else { return nil }
        RequestGzip.note(http)
        let total = Date().timeIntervalSince(started) * 1000
        DebugLog.write("gateway region: \(url.host ?? "") round trip \(timing.ms.map { String(Int($0)) } ?? "-") ms, "
                       + "total \(Int(total)) ms, \(timing.detail)")
        return timing.ms ?? total
    }

    private final class Timing: NSObject, URLSessionTaskDelegate, @unchecked Sendable {
        var ms: Double?
        var detail = ""
        func urlSession(_ session: URLSession, task: URLSessionTask, didFinishCollecting metrics: URLSessionTaskMetrics) {
            guard let t = metrics.transactionMetrics.last, let sent = t.requestStartDate, let first = t.responseStartDate
            else { return }
            ms = first.timeIntervalSince(sent) * 1000
            let span = { (a: Date?, b: Date?) in a.flatMap { a in b.map { String(Int($0.timeIntervalSince(a) * 1000)) } } ?? "-" }
            detail = "dns \(span(t.domainLookupStartDate, t.domainLookupEndDate)) connect \(span(t.connectStartDate, t.connectEndDate)) "
                + "tls \(span(t.secureConnectionStartDate, t.secureConnectionEndDate)) \(t.networkProtocolName ?? "?")"
        }
    }
}
