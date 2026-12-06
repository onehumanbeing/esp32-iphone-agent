import Foundation

/// App Store builds (IA_STORE_BUILD, set only by fastlane): nothing goes to a model endpoint until the user
/// agrees to send screenshots and task text to that host, per host; withdrawn in Settings › Privacy.
/// Builds from source have no gate (the developer chose the endpoint). Every request passes `check`.
enum AIConsent {
    static let key = "aiConsentHost"
    nonisolated(unsafe) static var store = (Bundle.main.object(forInfoDictionaryKey: "IAStoreBuild") as? String) == "YES"  // var: tests

    static func host(_ baseURL: String) -> String { URL(string: baseURL)?.host ?? baseURL }

    /// Hosts of one service under its old and new name: a consent given to one holds for the other (2026-11-18: a build
    /// on llm.manina.ai refused every call after consent was given to llm.handsy.tech, and the run stopped for help).
    nonisolated static let sameService: [String: String] = ["llm.handsy.tech": "llm.manina.ai"]
    /// The gateway's regions (`sg.llm.…`, `us.llm.…`, GatewayRegion) are the same service as `llm.…`.
    nonisolated static func service(_ host: String) -> String {
        var host = host.lowercased()
        for region in GatewayRegion.allCases where host.hasPrefix(region.rawValue + ".llm.") {
            host.removeFirst(region.rawValue.count + 1)
        }
        return sameService[host] ?? host
    }

    static func granted(_ baseURL: String) -> Bool {
        !store || UserDefaults.standard.string(forKey: key).map(service) == service(host(baseURL))
    }

    static func grant(_ baseURL: String) { UserDefaults.standard.set(host(baseURL), forKey: key) }
    static func revoke() { UserDefaults.standard.removeObject(forKey: key) }
    static var grantedHost: String? { UserDefaults.standard.string(forKey: key) }

    /// Thrown before any request the user has not agreed to.
    static func check(_ baseURL: String) throws {
        guard granted(baseURL) else {
            throw LLMError(message: String(localized: "Allow sending screenshots and your task to \(host(baseURL)) first (Settings › Model)."))
        }
    }
}

extension Settings {
    /// The yes the consent sheets record: the model's current host and/or Jev's current target. Another host or
    /// Jev target later is not covered and is asked again (pendingConsent).
    func grantConsent(model: Bool, jev: Bool) {
        if model {
            AIConsent.grant(baseURL)
            Analytics.capture("ai_consent", ["granted": true])
        }
        if jev {
            JevConsent.grant()
            Analytics.capture("jev_consent", ["granted": true])
        }
        consentChanged()
    }
}

/// First launch: one sheet says the risks, what a run sends (the model once one is set up, Jev when it is on) and
/// what is kept here; Agree accepts the risks too, so setup asks nothing again. Agree records the same yes as SendConsentSheet; Not Now records none, so the first run still asks.
@MainActor enum FirstConsent {
    static var asked: Bool {
        get { UserDefaults.standard.bool(forKey: RunShare.askedKey) }
        set { UserDefaults.standard.set(newValue, forKey: RunShare.askedKey) }
    }

    /// Nothing of one's own is set up yet, so Manina AI Free is what the app starts with (Trial.attach picks it once
    /// the line answers): the sheet shows it and Agree covers it, instead of asking again on the model page.
    static func freeLineDefault(_ settings: Settings) -> Bool {
        Trial.available && settings.provider != .handsyTrial && !settings.isConfigured(settings.provider)
    }

    static func parts(_ settings: Settings) -> (model: Bool, jev: Bool) {
        (settings.isConfigured || freeLineDefault(settings), settings.jevOn)
    }

    static func agree(_ settings: Settings) {
        let parts = parts(settings)
        if freeLineDefault(settings) {
            AIConsent.grant(Trial.baseURL)
            Analytics.capture("ai_consent", ["granted": true])
            settings.grantConsent(model: false, jev: parts.jev)
        } else {
            settings.grantConsent(model: parts.model, jev: parts.jev)
        }
        asked = true
    }

    static func notNow() { asked = true }
}
