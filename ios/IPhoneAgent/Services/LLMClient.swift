import Foundation
import ImageIO
import UniformTypeIdentifiers

/// The screen as sent to the model: at most 540 px on its short side (wide in portrait), JPEG 0.6. Upload is the slow part of a step
/// (2026-10-17: a 153 KB home screen took ~6-9 s through the tunnel, the model itself 1.4 s), and the
/// model answers in 0-1000 coordinates, so a smaller image keeps taps where they were.
enum ModelImage {
    static let maxWidth = 540, quality = 0.6
    /// iPad: a pixel budget instead of a width, about an iPhone's: 540 px wide left a landscape iPad at 540x375, too
    /// coarse to read its tab bar (2026-10-26), while its whole 834x1200 frame cost ~1.6x an iPhone's tokens and upload
    /// (2026-11-17: 3,700 prompt tokens a step on Qwen, 112-131 KB). 720k pixels is ~1.15x an iPhone's 540x1170:
    /// 1017x707 in landscape, 707x1017 in portrait. A frame within it goes as decoded.
    static let padPixels = 720_000
    /// Settings › Model › Advanced; on unless turned off.
    static let key = "shrinkModelImage"
    static var on: Bool { UserDefaults.standard.object(forKey: key) as? Bool ?? true }

    /// The copy for the model: shrunk, or the full frame with the setting off.
    static func forModel(_ jpeg: Data) -> Data { on ? shrink(jpeg, maxPixels: DeviceKind.isPad ? padPixels : nil) : jpeg }

    /// maxPixels nil (iPhone): at most `maxWidth` wide.
    static func shrink(_ jpeg: Data, maxPixels: Int? = nil) -> Data {
        guard let source = CGImageSourceCreateWithData(jpeg as CFData, nil),
              let props = CGImageSourceCopyPropertiesAtIndex(source, 0, nil) as? [CFString: Any],
              let width = props[kCGImagePropertyPixelWidth] as? Int, let height = props[kCGImagePropertyPixelHeight] as? Int
        else { return jpeg }
        // the short side at most `maxWidth`: a landscape iPhone (a game) went at 540x250, a quarter of a portrait
        // frame's pixels, and the model's taps missed build spots a few pixels across (2026-11-26, Kingdom Rush)
        let short = max(min(width, height), 1)
        var longSide = max(width, height) * min(maxWidth, short) / short
        if let maxPixels {
            let scale = (Double(maxPixels) / Double(max(width * height, 1))).squareRoot()
            guard scale < 1 else { return jpeg }
            longSide = Int(Double(max(width, height)) * scale)
        }
        let options: [CFString: Any] = [kCGImageSourceCreateThumbnailFromImageAlways: true,
                                        kCGImageSourceCreateThumbnailWithTransform: true,
                                        kCGImageSourceThumbnailMaxPixelSize: longSide]
        guard let image = CGImageSourceCreateThumbnailAtIndex(source, 0, options as CFDictionary) else { return jpeg }
        let out = NSMutableData()
        guard let dest = CGImageDestinationCreateWithData(out, UTType.jpeg.identifier as CFString, 1, nil) else { return jpeg }
        CGImageDestinationAddImage(dest, image, [kCGImageDestinationLossyCompressionQuality: quality] as CFDictionary)
        guard CGImageDestinationFinalize(dest), out.length < jpeg.count else { return jpeg }
        return out as Data
    }
}

/// A request body goes gzip-compressed to a server that said it reads one: a response of its with
/// `X-Manina-Accept-Encoding: gzip`. Never before: a server that does not know the encoding would refuse the request.
/// The body is mostly a base64 picture, which hardly shrinks, plus the prompt, the screen's tree and the history,
/// which shrink to about a fifth; on a slow uplink the upload is a third of the wait for the first token.
enum RequestGzip {
    static let header = "X-Manina-Accept-Encoding"
    private static let lock = NSLock()
    nonisolated(unsafe) private static var hosts: Set<String> = []

    static func reads(_ url: URL?) -> Bool {
        guard let host = url?.host else { return false }
        return lock.withLock { hosts.contains(host) }
    }

    static func note(_ response: HTTPURLResponse) {
        guard let host = response.url?.host,
              response.value(forHTTPHeaderField: header)?.lowercased().contains("gzip") == true else { return }
        lock.withLock { _ = hosts.insert(host) }
    }

    static func forget(_ url: URL?) {
        guard let host = url?.host else { return }
        lock.withLock { _ = hosts.remove(host) }
    }

    /// Compress the request's body when its server reads gzip and the body gets smaller. True when it did.
    static func apply(to request: inout URLRequest) -> Bool {
        guard reads(request.url), let body = request.httpBody, let packed = DiagnosticReport.gzip(body),
              packed.count < body.count else { return false }
        request.httpBody = packed
        request.setValue("gzip", forHTTPHeaderField: "Content-Encoding")
        return true
    }
}

struct ChatResult: Sendable {
    var text: String
    var firstToken: Double?  // seconds until the first streamed token
    var firstDo: Double? = nil  // seconds until the first complete DO line; measurement only
    var total: Double
    var finishReason: String?       // "stop", "length" (max tokens hit), …
    var usage: [String: Int] = [:]  // prompt_tokens, completion_tokens, … when the server sends them
    var reasoningChars = 0          // reasoning_content the model wrote (not part of `text`)
    var rawChars = 0                // content before trimming
    var responseSeconds: Double?  // time to HTTP headers, including server queue time
    var retried = false             // the first reply was empty
    var servedModel: String?        // the model that answered (e.g. the one openrouter/free picked)
    var tree: Data?                 // free line, X-Handsy-Tree: slim: the tree Spark built for the sent frame (JSON)

    /// For the trace and the debug log: why a reply came back empty or cut.
    var diagnostics: JObject {
        var d: JObject = ["finish_reason": .str(finishReason ?? "-"), "reasoning_chars": .int(reasoningChars),
                          "raw_chars": .int(rawChars)]
        if !usage.isEmpty { d["usage"] = .obj(JObject(usage.sorted { $0.key < $1.key }.map { ($0.key, .int($0.value)) })) }
        if retried { d["retried_empty"] = .bool(true) }
        if text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty && reasoningChars > 0 {
            d["note"] = .str("empty content, reasoning only")
        }
        return d
    }
}

/// A chat model the agent can ask (LLMClient, or a fake in tests).
@MainActor protocol ChatModel: AnyObject {
    var model: String { get }
    func chat(system: String, text: String, image: Data?, maxTokens: Int, temperature: Double) async throws -> ChatResult
}

struct LLMError: LocalizedError {
    let message: String
    var status = 0  // the HTTP status, when the server answered with an error
    var kind: String?  // for usage stats, e.g. "rate_limit_day"
    var reason: String?  // free line: the server's exact reason (or the transport failure), for logs and usage stats
    var errorDescription: String? { message }

    /// Manina AI's line (free or a Manina AI key), mid-run: anything on the server's side reads as busy, never as the app
    /// failing. Not "Manina AI Free": a key run got that text for one Cloudflare 520 (2026-11-17).
    static var lineBusy: String {
        String(localized: "Manina AI's AI service is busy or didn't answer, so this run was paused. Tap Continue in a moment to pick up where it left off.")
    }

    /// The AI service's content filter refused the request (2026-11-17: HTTP 500 sensitive_words_detected on a page
    /// of trending headlines). The same screen would be refused again, so the run stops and says why.
    static var contentRefused: String {
        String(localized: "The AI service refused this screen, most likely because its content filter blocks words on it (news headlines and trending lists often trigger it). The run was paused. Leave this page, then tap Continue, or use another AI service.")
    }

    /// The user's own AI service refused the key (401/403): a wrong key, or a key of another provider (a key from
    /// one service with another service picked). Asking again can't help, so the run stops and says where to look
    /// instead of counting it as an unusable reply three times (checked on our test phone with a refused key).
    static func keyRefused(status: Int) -> LLMError? {
        guard status == 401 || status == 403 else { return nil }
        return LLMError(message: String(localized: "The key is invalid or the provider is wrong — check Settings › Model."),
                        status: status, kind: "key_invalid")
    }

    /// Any other server error from the user's own AI service: shown as it is, with what it usually means.
    static func serverFailed(_ host: String, _ status: Int, _ text: String) -> String {
        String(localized: "The AI service \(host) failed (HTTP \(status)), usually a passing problem on its side. Tap Continue in a moment. If it fails again on the same screen, the service may be refusing what is on it. Its reply: \(text)")
    }

    /// The error text of a request the provider's content filter refused (any provider's wording, any status).
    nonisolated static func contentFiltered(_ errorText: String) -> Bool {
        let text = errorText.lowercased()
        return ["sensitive_words", "content_filter", "data_inspection_failed", "content_policy", "moderation"].contains { text.contains($0) }
    }

    /// The free line ended this run (its lease): the run stops instead of retrying.
    static let trialRunEnded = LLMError(message: lineBusy, status: 503, kind: "trial_run_ended")
    /// The same when the run's time ran out: said as it is, not as a busy service (a run at 30 min, 2026-11-18).
    /// Continue claims a new lease and goes on.
    static var trialTimeUp: LLMError {
        LLMError(message: String(localized: "This free run reached its time limit, so it was paused. Tap Continue to pick up where it left off."),
                 status: 503, kind: trialRunEnded.kind)
    }
    static let timeUpReasons: Set<String> = ["lease_ended", "lease_time_exhausted", "lease_expired"]
    /// Ended by the gateway itself (a restart, an admin stop): said as that, not as time up. Continue goes on.
    static var trialInterrupted: LLMError {
        LLMError(message: String(localized: "The free line's server restarted, so this run was paused. Tap Continue to pick up where it left off."),
                 status: 503, kind: trialRunEnded.kind)
    }
    /// A Manina AI key run the gateway closed after a long wait with no model call (lease_ended / lease_expired /
    /// lease_idle): not a free run and not a busy service. Continue goes on under a new run.
    static var keyRunPaused: LLMError {
        LLMError(message: String(localized: "This run waited a long time without a step, so Manina AI closed it and it was paused. Tap Continue to pick up where it left off."),
                 status: 503, kind: trialRunEnded.kind)
    }
    /// A key run at the end of its longest time (lease_time_exhausted).
    static var keyRunTimeUp: LLMError {
        LLMError(message: String(localized: "This run reached its time limit, so it was paused. Tap Continue to pick up where it left off."),
                 status: 503, kind: trialRunEnded.kind)
    }
    /// A key run stopped by the gateway itself (a restart, an admin stop).
    static var keyRunInterrupted: LLMError {
        LLMError(message: String(localized: "Manina AI's server restarted, so this run was paused. Tap Continue to pick up where it left off."),
                 status: 503, kind: trialRunEnded.kind)
    }
    static let keyRunIdleReasons: Set<String> = ["lease_ended", "lease_expired", "lease_idle"]
    /// What a lease the server ended is told as, by its reason (nil: none given). `keyed`: a Manina AI key run.
    static func leaseEnded(_ reason: String?, keyed: Bool = false) -> LLMError {
        if keyed {
            if reason == "lease_interrupted" { return keyRunInterrupted }
            if reason == "lease_time_exhausted" { return keyRunTimeUp }
            return keyRunIdleReasons.contains(reason ?? "") ? keyRunPaused : trialRunEnded
        }
        if reason == "lease_interrupted" { return trialInterrupted }
        return timeUpReasons.contains(reason ?? "") ? trialTimeUp : trialRunEnded
    }
}

/// Client for any OpenAI-compatible chat endpoint (vision models). Port of llm.py, with streaming:
/// Cloudflare cuts requests that send nothing for ~100 s, so replies are streamed (SSE). A server that
/// ignores `stream` and answers with plain JSON works too.
@MainActor final class LLMClient: ChatModel, ModelProgressReporting {
    var onProgress: ((ModelResponseProgress) -> Void)?
    static let tokenParams = ["max_tokens", "max_completion_tokens"]

    let model: String
    let baseURL: URL
    private var apiKey: String  // ChatGPT sign-in: the access token, renewed after a 401
    private let chatGPTAuth: ChatGPTAuth  // whose tokens renew it: the app's sign-in (tests: their own)
    let extra: [String: Any]
    private let headers: (() throws -> [String: String])?  // extra per-request headers (e.g. the free line's lease)
    /// false for the record reader: a 503 call_in_progress (the actor's call on the same lease) is not waited out.
    var retriesBusy = true
    private(set) var tokenParam: String
    private var auto: Bool
    // some reasoning models allow only their default temperature; drop it for good once the server says so
    private var sendsTemperature = true
    private let fixedSession: URLSession?  // tests; otherwise the shared pool's, looked up per call (NetPool.renew)
    private let limits: (request: Double, resource: Double)
    private var session: URLSession { fixedSession ?? NetPool.session(request: limits.request, resource: limits.resource) }
    private var retryAfter: Double?  // seconds, from the last response's Retry-After header

    /// Local diagnostics identify the destination without credentials, path or query parameters.
    private var endpointOrigin: String {
        var origin = URLComponents()
        origin.scheme = baseURL.scheme
        origin.host = baseURL.host
        origin.port = baseURL.port
        return origin.string ?? "<invalid>"
    }

    init(baseURL: String, model: String, apiKey: String = "", extra: [String: Any] = [:],
         tokenParam: String = "auto", session: URLSession? = nil, headers: (() throws -> [String: String])? = nil,
         chatGPTAuth: ChatGPTAuth? = nil) {
        self.chatGPTAuth = chatGPTAuth ?? .shared
        var trimmed = baseURL
        while trimmed.hasSuffix("/") { trimmed.removeLast() }
        self.baseURL = URL(string: trimmed) ?? URL(string: "http://invalid")!
        self.model = model
        self.apiKey = apiKey
        self.extra = extra
        self.headers = headers
        // "auto": send max_tokens; switch for good if the server asks for max_completion_tokens
        if Self.tokenParams.contains(tokenParam) { (self.tokenParam, auto) = (tokenParam, false) }
        else { (self.tokenParam, auto) = ("max_tokens", true) }
        // request: no byte for this long = hung; the agent retries. Shared by every client with these limits (NetPool).
        self.limits = Self.timeouts(baseURL: self.baseURL, freeLine: Trial.isTrial(trimmed))
        self.fixedSession = session
    }

    /// Open the connection to the model's host now (a run's start), so its first call doesn't pay TCP + TLS. Only for
    /// a host the user agreed to send to (AIConsent).
    func warm() {
        guard (try? AIConsent.check(baseURL.absoluteString)) != nil else { return }
        NetPool.warm(GatewayRouter.shared.routed(baseURL), on: session)
    }

    /// The same, only when the connection has been idle long enough to be gone (NetPool.idle).
    func keepWarm() {
        guard (try? AIConsent.check(baseURL.absoluteString)) != nil else { return }
        NetPool.keepWarm(GatewayRouter.shared.routed(baseURL), on: session)
    }

    /// Free models on OpenRouter queue and route; the free line can take up to about a minute before its first
    /// byte when its GPU is shared, so it waits longer than that.
    static func timeouts(baseURL: URL, freeLine: Bool) -> (request: Double, resource: Double) {
        if freeLine { return (75, 180) }
        return baseURL.host?.hasSuffix("openrouter.ai") == true ? (60, 180) : (30, 90)
    }

    func chat(system: String, text: String, image: Data? = nil, maxTokens: Int = 600,
              temperature: Double = 0) async throws -> ChatResult {
        try await chat(system: system, text: text, images: image.map { [$0] } ?? [], maxTokens: maxTokens,
                       temperature: temperature)
    }

    /// Several screenshots in order (a demonstration's keyframes), then the text. An empty reply is asked once more.
    func chat(system: String, text: String, images: [Data], maxTokens: Int = 600,
              temperature: Double = 0) async throws -> ChatResult {
        let first = try await once(system: system, text: text, images: images, maxTokens: maxTokens, temperature: temperature)
        guard first.text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { return first }
        DebugLog.write("llm: empty reply (finish \(first.finishReason ?? "-"), reasoning \(first.reasoningChars) chars); asking once more")
        var again = try await once(system: system, text: text, images: images, maxTokens: maxTokens, temperature: temperature)
        again.retried = true
        again.total += first.total
        return again
    }

    private func once(system: String, text: String, images: [Data], maxTokens: Int,
                      temperature: Double) async throws -> ChatResult {
        onProgress?(.waiting)
        var body = speaksResponses
            ? Self.responsesBody(model: model, system: system, text: text, images: images, extra: extra)
            : chatBody(system: system, text: text, images: images, temperature: temperature)

        let started = now()
        let kb = images.reduce(0) { $0 + $1.count } / 1024
        DebugLog.write("llm → \(model) @ \(endpointOrigin): \(images.count) image(s) \(kb) KB, \(text.count) chars")
        var status = 0, result: ChatResult?, errorText = ""
        // free line: one id per model call, kept by its retries below, so the gateway can tell a retry from a new call
        let requestID = UUID().uuidString.lowercased()
        // a connection that failed to open (2026-11-19: four "TLS error" in 0.3 s paused one run four times): again
        // after 1.5 s, twice at most; the same request id lets the gateway tell the retry from a new call
        func send(_ body: [String: Any]) async throws -> (Int, ChatResult?, String) {
            var attempt = 0
            while true {
                do { return try await post(body, maxTokens: maxTokens, started: started, requestID: requestID) }
                catch let e as URLError where attempt < 2 && Self.connectionDrop(e) {
                    attempt += 1
                    DebugLog.write("llm: connection failed (\(e.code.rawValue)), retrying in 1.5 s")
                    try await Task.sleep(for: .seconds(1.5))
                } catch let e as URLError where e.code == .timedOut && fixedSession == nil {
                    NetPool.renew(session)  // the agent's retry, and every later call, go over a new connection
                    DebugLog.write("llm: no answer in time; the next call opens a new connection")
                    throw e
                }
            }
        }
        do {
            (status, result, errorText) = try await send(body)
            // A 400 names one refused parameter at a time: a model may refuse both, in either order.
            for _ in 0..<2 where status == 400 && !speaksResponses {
                if auto && errorText.contains("max_completion_tokens") {
                    (tokenParam, auto) = ("max_completion_tokens", false)
                } else if sendsTemperature && errorText.contains("temperature") {
                    sendsTemperature = false
                    body["temperature"] = nil
                    DebugLog.write("llm: \(model) rejects an explicit temperature; retrying without it")
                } else { break }
                (status, result, errorText) = try await send(body)
            }
            // ChatGPT sign-in: an access token refused mid-run is renewed once.
            if speaksResponses && status == 401 {
                apiKey = try await chatGPTAuth.accessToken(force: true)
                (status, result, errorText) = try await send(body)
            }
            // The lease's own call still in progress: a look ahead just dropped (LookAhead), whose slot the gateway
            // frees once it sees the disconnect, mostly well under a second. Asked again every 0.4 s for up to 6 s
            // instead of the 3 s wait below, which every dropped look paid (2026-11-25: 8 such refusals a day).
            var held = 0.0
            while retriesBusy, status == 503, Self.busyReason(errorText) == "call_in_progress", held < Self.inProgressWait {
                try await Task.sleep(for: .milliseconds(400))
                held += 0.4
                (status, result, errorText) = try await send(body)
            }
            if held > 0 { DebugLog.write(String(format: "llm: the lease's previous call held it %.1f s", held)) }
            // A busy upstream: once more. A per-minute rate limit: wait as told (Retry-After, at most 20 s), up
            // to twice. A daily quota (OpenRouter free models): retrying can't help, so say so plainly.
            // 5xx: Cloudflare's 520-524 too (2026-11-17: one 520 paused a run that a retry 3 s later carried on)
            for attempt in 0..<Self.busyRetries.count where status == 429 || (500...599).contains(status) && status != 501 {
                if status == 429 && (Self.dailyLimit(errorText) || Self.chatGPTLimitError(errorText) != nil) { break }
                if LLMError.contentFiltered(errorText) { break }  // the same screen is refused again
                // the lease's time at its end: the gateway may extend it a moment later (2026-11-18: a run stopped
                // as "time limit" one second before the gateway gave it 30 more minutes), so once more after 2 s
                let atLeaseEnd = attempt == 0 && Self.busyReason(errorText) == "lease_time_exhausted"
                if !atLeaseEnd, Self.trialRunEnded(errorText) || Self.trialUsedUp(errorText) || Self.keyError(errorText) != nil { break }  // final: asking again can't help
                if !retriesBusy, Self.busyReason(errorText) == "call_in_progress" { break }  // the record reader: skip this screen
                if status == 429 && attempt > 1 { break }
                // the free line's upstream was saturated for this call (overflow_error): the next one usually goes
                // through at once (2026-11-25: 3.2 s right after), so 0.5 s first
                let saturated = Self.busyReason(errorText) == "overflow_error"
                let wait = status == 429 ? min(retryAfter ?? 5, 20)
                    : atLeaseEnd ? 2 : saturated && attempt == 0 ? 0.5 : Self.busyRetries[attempt]
                DebugLog.write(String(format: "llm: HTTP %d, retrying in %.1f s", status, wait))
                try await Task.sleep(for: .seconds(wait))
                (status, result, errorText) = try await send(body)
            }
        } catch {
            DebugLog.write(String(format: "llm ✗ %@ after %.1f s: %@", model, now() - started, error.localizedDescription))
            throw Trial.isTrial(baseURL.absoluteString) ? Self.freeLineError(error) : error
        }
        guard (200..<300).contains(status), var result else {
            DebugLog.write(String(format: "llm ✗ HTTP %d after %.1f s: %@", status, now() - started, String(errorText.prefix(200))))
            if Trial.isTrial(baseURL.absoluteString), let refused = Self.freeLineError(status: status, errorText: errorText,
                                                                                                      keyed: Trial.shared.keyed) {
                // a refused Manina AI key says nothing about the install's own token
                if status == 401, Self.keyError(errorText) == nil { Trial.shared.tokenRefused() }  // token refused: the next run enrolls again
                else if refused.kind == LLMError.trialRunEnded.kind { Trial.shared.runEnded(refused.reason) }
                throw refused
            }
            if speaksResponses, let limit = Self.chatGPTLimitError(errorText) { throw limit }
            if speaksResponses && status == 401 { throw ChatGPTAuth.signInAgain }
            if status == 429 { throw Self.rateLimitError(errorText, openRouter: baseURL.host?.hasSuffix("openrouter.ai") == true) }
            if LLMError.contentFiltered(errorText) {
                throw LLMError(message: LLMError.contentRefused, status: status, kind: "content_filter")
            }
            if let refused = LLMError.keyRefused(status: status) { throw refused }
            if status >= 500 {
                throw LLMError(message: LLMError.serverFailed(baseURL.host ?? "", status, String(errorText.prefix(300))), status: status)
            }
            throw LLMError(message: "LLM HTTP \(status): \(errorText.prefix(300))", status: status)
        }
        result.total = now() - started
        DebugLog.write(String(format: "llm ← HTTP %d, first token %@, total %.1f s, %d chars", status,
                              result.firstToken.map { String(format: "%.1f s", $0) } ?? "-", result.total, result.text.count)
                       + " " + PyJSON.dumps(.obj(result.diagnostics)))
        return result
    }

    private func chatBody(system: String, text: String, images: [Data], temperature: Double) -> [String: Any] {
        var content: [[String: Any]] = images.map {
            ["type": "image_url", "image_url": ["url": "data:image/jpeg;base64," + $0.base64EncodedString()]]
        }
        // DeepSeek: the text before the screenshot. After it, 4 of 18 replies to the same step were a THINK line with
        // no DO (asked again, 2-3 s each; a run looped on it for 41 steps); before it, 18 of 18 had their DO
        // (deepseek-v4.1-flash, 2026-11-30).
        if Self.textFirst(model) { content.insert(["type": "text", "text": text], at: 0) } else {
            content.append(["type": "text", "text": text])
        }
        var body: [String: Any] = ["model": model]
        if sendsTemperature { body["temperature"] = temperature }
        // DeepSeek thinks at effort high when `thinking` is omitted; Extra body can turn it back on (#118).
        if baseURL.host?.lowercased() == "api.deepseek.com" { body["thinking"] = ["type": "disabled"] }
        // The same model through OpenRouter, which has its own field for it.
        if Self.openRouterDeepSeek(baseURL, model), extra["reasoning"] == nil, extra["reasoning_effort"] == nil {
            body["reasoning"] = ["enabled": false]
        }
        extra.forEach { body[$0.key] = $0.value }
        body["messages"] = [["role": "system", "content": system], ["role": "user", "content": content]]
        body["stream"] = true
        return body
    }

    /// DeepSeek Flash on OpenRouter ("deepseek/deepseek-v4.1-flash", "~deepseek/deepseek-flash-latest"): thinks by default, can be turned off.
    nonisolated static func openRouterDeepSeek(_ baseURL: URL, _ model: String) -> Bool {
        let id = model.lowercased()
        return baseURL.host?.lowercased() == "openrouter.ai" && id.contains("deepseek/") && id.contains("flash")
    }

    nonisolated static func textFirst(_ model: String) -> Bool { model.lowercased().contains("deepseek") }

    /// OpenRouter's daily free-model quota ("free-models-per-day"), as opposed to the per-minute limit.
    static func dailyLimit(_ errorText: String) -> Bool {
        let t = errorText.lowercased()
        return t.contains("per-day") || t.contains("per day") || t.contains("daily")
    }

    /// The free line refused because this run's lease is over (idle too long, out of time, paused, call limit):
    /// every further call would be refused too.
    /// A 5xx the line comes back from (a busy upstream, a slow upload refused at the door, Cloudflare's 52x): asked
    /// again after these waits, about 25 s in all, before the run pauses. Once was not enough: on a slow link the
    /// retry was refused like the first call and the run paused (2026-12-07, harness on the test phone).
    nonisolated static let busyRetries: [Double] = [1.5, 3, 5, 7, 8]

    /// How long a `call_in_progress` refusal is asked again quickly (then the usual 3 s retry).
    static let inProgressWait = 6.0

    /// The free line's reason in a 503 `{"status":"busy","reason":…}`, else nil.
    nonisolated static func busyReason(_ errorText: String) -> String? {
        guard let body = try? JSONSerialization.jsonObject(with: Data(errorText.utf8)) as? [String: Any],
              body["status"] as? String == "busy" else { return nil }
        return body["reason"] as? String
    }

    nonisolated static func trialRunEnded(_ errorText: String) -> Bool {
        guard let body = try? JSONSerialization.jsonObject(with: Data(errorText.utf8)) as? [String: Any],
              body["status"] as? String == "busy", let reason = body["reason"] as? String else { return false }
        return reason.hasPrefix("lease_") || ["admin_paused", "run_mismatch", "task_call_limit"].contains(reason)
    }

    /// The free line refused because the free runs (or today's) are used up: final too, never asked again.
    nonisolated static func trialUsedUp(_ errorText: String) -> Bool {
        ["quota", "rate_limit_day"].contains(trialReason(errorText))
    }

    /// A Manina AI key the gateway refuses: unknown, revoked or expired (key_invalid), or nothing left on its plan
    /// (key_balance) or its own spending limit reached (key_limit), each with its own text. Final: asking again can't help.
    nonisolated static func keyError(_ errorText: String) -> TrialError? { TrialError.key(trialReason(errorText)) }

    nonisolated static func trialReason(_ errorText: String) -> String? {
        let body = try? JSONSerialization.jsonObject(with: Data(errorText.utf8)) as? [String: Any]
        return body?["reason"] as? String
    }

    /// Free line, an HTTP refusal: used up (all or today's) keeps its own text; the run ended by the server, a
    /// refused token and any 5xx read as busy. Nil: the request's own fault (400) or a per-minute limit (429).
    /// `keyed`: a Manina AI key run, whose ended lease is told as a key run's (leaseEnded).
    nonisolated static func freeLineError(status: Int, errorText: String, keyed: Bool = false) -> LLMError? {
        let reason = trialReason(errorText)
        if let key = keyError(errorText) {
            return LLMError(message: key.localizedDescription, status: status, kind: "handsy_key", reason: reason)
        }
        switch reason {
        case "quota": return LLMError(message: TrialError.usedUp.localizedDescription, status: status, kind: "rate_limit_day", reason: reason)
        case "rate_limit_day":
            return LLMError(message: TrialError.usedUpToday.localizedDescription, status: status, kind: "rate_limit_day", reason: reason)
        default: break
        }
        if trialRunEnded(errorText) || status == 401 {
            var ended = LLMError.leaseEnded(reason, keyed: keyed)
            ended.reason = reason ?? "http_\(status)"
            return ended
        }
        if reason == "content_filtered" || LLMError.contentFiltered(errorText) {
            return LLMError(message: LLMError.contentRefused, status: status, kind: "content_filter", reason: reason ?? "content_filtered")
        }
        guard status >= 500 else { return nil }
        return LLMError(message: LLMError.lineBusy, status: status, reason: reason ?? "http_\(status)")
    }

    /// A connection that never opened or broke before an answer, which a moment later usually works.
    nonisolated static func connectionDrop(_ e: URLError) -> Bool {
        [.secureConnectionFailed, .networkConnectionLost, .cannotConnectToHost, .cannotFindHost, .dnsLookupFailed,
         .notConnectedToInternet].contains(e.code)
    }

    /// Free line, no answer: a timeout, a dropped connection, a stream cut or its error event read as busy too.
    nonisolated static func freeLineError(_ error: Error) -> Error {
        if let e = error as? URLError, e.code != .cancelled {
            return LLMError(message: LLMError.lineBusy, kind: e.code == .timedOut ? "timeout" : "network",
                            reason: "url_\(e.code.rawValue)")
        }
        if let e = error as? LLMError, e.status == 0, e.reason != nil {  // from the stream (not consent or setup)
            return LLMError(message: LLMError.lineBusy, kind: e.kind, reason: e.reason)
        }
        return error
    }

    static func rateLimitError(_ errorText: String, openRouter: Bool) -> LLMError {
        if dailyLimit(errorText) {
            return LLMError(message: openRouter
                ? String(localized: "Today's OpenRouter free-model requests are used up (50 a day, 1,000 after you buy $10 of credits). Try again tomorrow or choose a paid model.")
                : String(localized: "The AI service's daily limit is used up. Try again tomorrow or choose another model."),
                status: 429, kind: "rate_limit_day")
        }
        return LLMError(message: openRouter
            ? String(localized: "OpenRouter's free models allow about 20 requests a minute and the limit was hit. Wait a minute and try again, or choose a paid model.")
            : String(localized: "The AI service is rate-limiting requests. Wait a minute and try again."),
            status: 429, kind: "rate_limit_minute")
    }

    /// The first model id from GET {base}/models.
    static func firstModel(baseURL: String, apiKey: String) async throws -> String {
        guard let id = try await models(baseURL: baseURL, apiKey: apiKey).first else {
            throw LLMError(message: "the endpoint lists no models; type a model id in Settings › Model")
        }
        return id
    }

    /// The model ids from GET {base}/models (OpenAI list format: {"data": [{"id": ...}]}), in the endpoint's order.
    static func models(baseURL: String, apiKey: String) async throws -> [String] {
        var seen = Set<String>()
        return try await listing(baseURL: baseURL, apiKey: apiKey).compactMap { ($0["id"] ?? $0["name"] ?? $0["model"]) as? String }
            .filter { !$0.isEmpty && seen.insert($0).inserted }
    }

    /// OpenRouter's models that read images and answer in text (no music or image generators, no safety
    /// classifiers), and which of them are free. `openrouter/auto` is listed as image output, so it is added.
    static func openRouterModels(apiKey: String) async throws -> (ids: [String], free: Set<String>) {
        var ids = ["openrouter/auto"], free = Set<String>()
        for m in try await listing(baseURL: ModelProvider.openRouter.baseURL, apiKey: apiKey) {
            guard let id = m["id"] as? String, !ids.contains(id),
                  !id.contains("guard"), !id.contains("content-safety") else { continue }
            let arch = m["architecture"] as? [String: Any]
            guard (arch?["input_modalities"] as? [String])?.contains("image") == true,
                  arch?["output_modalities"] as? [String] == ["text"] else { continue }
            let price = m["pricing"] as? [String: Any]
            let zero = ["prompt", "completion"].allSatisfy { Double(price?[$0] as? String ?? "") == 0 }
            if zero || id.hasSuffix(":free") { free.insert(id) }
            ids.append(id)
        }
        return (ids, free)
    }

    private static func listing(baseURL: String, apiKey: String) async throws -> [[String: Any]] {
        var trimmed = baseURL
        while trimmed.hasSuffix("/") { trimmed.removeLast() }
        guard let base = URL(string: trimmed) else { throw LLMError(message: "invalid base URL") }
        try AIConsent.check(trimmed)
        var request = URLRequest(url: base.appendingPathComponent("models"), timeoutInterval: 20)
        if !apiKey.isEmpty { request.setValue("Bearer \(apiKey)", forHTTPHeaderField: "Authorization") }
        let (data, response) = try await URLSession.shared.data(for: request)
        let status = (response as? HTTPURLResponse)?.statusCode ?? 0
        guard (200..<300).contains(status) else {
            throw LLMError(message: "GET /models: HTTP \(status) \(String(decoding: data.prefix(200), as: UTF8.self))")
        }
        // {"data": [{"id"}]} (OpenAI), {"models": [...]}, a bare array, or lists of plain ids
        let json = try? JSONSerialization.jsonObject(with: data)
        let dict = json as? [String: Any]
        let items = (dict?["data"] ?? dict?["models"] ?? json) as? [Any] ?? []
        return items.compactMap { $0 as? [String: Any] ?? ($0 as? String).map { ["id": $0] } }
    }

    private func post(_ body: [String: Any], maxTokens: Int, started: Double, requestID: String) async throws
        -> (Int, ChatResult?, String) {
        try AIConsent.check(baseURL.absoluteString)
        var body = body
        // 自动协商只更改字段名，手动配置的输出上限应在每次重试中保持一致。
        let limits = Self.tokenParams.compactMap { body.removeValue(forKey: $0) }
        if speaksResponses {
            // the Codex endpoint refuses an output limit
        } else if let configured = limits.first {
            guard limits.count == 1, let value = configured as? Int, value > 0,
                  CFGetTypeID(configured as CFTypeRef) != CFBooleanGetTypeID() else {
                throw LLMError(message: String(localized: "In Extra body JSON, use one positive integer for max_tokens or max_completion_tokens."))
            }
            body[tokenParam] = value
        } else {
            body[tokenParam] = maxTokens
        }
        // the gateway: on the region in use (GatewayRouter; a run's own region to its end); other hosts unchanged
        let base = GatewayRouter.shared.routed(baseURL)
        var request = URLRequest(url: base.appendingPathComponent(speaksResponses ? "responses" : "chat/completions"))
        request.httpMethod = "POST"
        request.setValue("application/json", forHTTPHeaderField: "Content-Type")
        if !apiKey.isEmpty { request.setValue("Bearer \(apiKey)", forHTTPHeaderField: "Authorization") }
        if let headers {  // free line: its lease, and this call's id
            for (name, value) in try headers() { request.setValue(value, forHTTPHeaderField: name) }
            request.setValue(requestID, forHTTPHeaderField: "X-Request-ID")
        }
        request.httpBody = try JSONSerialization.data(withJSONObject: body)
        NetPool.touch(base, on: session)
        let plain = request
        let packed = RequestGzip.apply(to: &request)

        // Read and parse off the main thread (2026-11-19, Gaode: the gateway answered in 3.0 s, the app finished
        // reading 47 s later; the stream, with the free line's tree, was read byte by byte on a busy main thread).
        let session = session, responses = speaksResponses
        let report: @Sendable () -> Void = { [weak self] in Task { @MainActor in self?.onProgress?(.receiving) } }
        // the body's bytes, upload time and connection (new or reused) in the log; the free line's actor-side calls
        // (not the record reader's) also send them to the gateway with the next step
        let timings = NetTimings(label: model, reports: Trial.isTrial(baseURL.absoluteString)
                                 && request.value(forHTTPHeaderField: "X-Handsy-Role") == nil)
        func answer(_ request: URLRequest) async throws -> (Int, ChatResult?, String, Double?) {
            let reading = Task.detached(priority: .userInitiated) {
                try await Self.read(session: session, request: request, started: started, responses: responses,
                                    timings: timings, receiving: report)
            }
            // A detached task is not cancelled with its caller: without this, Stop waited for a model that never
            // answered until the request timed out ("Stopping…" for minutes on the test phone, 2026-12-07).
            return try await withTaskCancellationHandler {
                try await reading.value
            } onCancel: {
                reading.cancel()
            }
        }
        var (status, result, errorText, retry) = try await answer(request)
        if packed, status == 400 || status == 415 {  // a server behind the same name that does not read gzip: as before
            RequestGzip.forget(request.url)
            DebugLog.write("llm   the compressed request was refused (HTTP \(status)); sent again as it is")
            (status, result, errorText, retry) = try await answer(plain)
        }
        retryAfter = retry
        return (status, result, errorText)
    }

    /// One request's answer: HTTP status, the parsed result (2xx), the error body otherwise, and Retry-After.
    /// `responses`: the reply is the Responses API's stream (ChatGPT sign-in).
    nonisolated static func read(session: URLSession, request: URLRequest, started: Double, responses: Bool,
                                 timings: NetTimings? = nil,
                                 receiving: @Sendable () -> Void) async throws -> (Int, ChatResult?, String, Double?) {
        let (bytes, response) = try await session.bytes(for: request, delegate: timings)
        if responses, let http = response as? HTTPURLResponse {  // the plan's usage windows, on the main actor
            Task { @MainActor in ChatGPTAuth.shared.noteLimits(http) }
        }
        if let http = response as? HTTPURLResponse { RequestGzip.note(http) }
        let retry = ((response as? HTTPURLResponse)?.value(forHTTPHeaderField: "Retry-After")).flatMap(Double.init)
        let responseSeconds = now() - started
        let status = (response as? HTTPURLResponse)?.statusCode ?? 0
        let type = (response as? HTTPURLResponse)?.value(forHTTPHeaderField: "Content-Type") ?? ""
        DebugLog.write(String(format: "llm   headers: HTTP %d %@ after %.1f s", status, type, now() - started))
        guard (200..<300).contains(status) else {
            var raw = Data()
            for try await b in bytes { raw.append(b) }
            return (status, nil, String(decoding: raw, as: UTF8.self), retry)
        }
        // The Codex endpoint has sent its stream with no Content-Type (#965): for it, the body's first line decides.
        var sniffing = responses && !type.contains("text/event-stream") && !type.contains("json")
        if !type.contains("text/event-stream") && !sniffing {  // a plain JSON answer
            var raw = Data()
            for try await b in bytes { raw.append(b) }
            var result = try Self.message(raw)
            result.responseSeconds = responseSeconds
            if !result.text.isEmpty || result.reasoningChars > 0 { receiving() }
            return (status, result, "", retry)
        }
        var result = ChatResult(text: "", firstToken: nil, total: 0)
        result.responseSeconds = responseSeconds
        var reportedReceiving = false, done = false
        var plain: [String]?  // sniffed: not a stream, kept whole for JSON
        for try await line in bytes.lines {
            if plain != nil { plain?.append(line); continue }
            if sniffing {
                let head = line.trimmingCharacters(in: .whitespaces)
                if head.isEmpty { continue }
                sniffing = false
                if !["data:", "event:", "id:", "retry:", ":"].contains(where: head.hasPrefix) { plain = [line]; continue }
            }
            guard line.hasPrefix("data:") else { continue }
            let payload = line.dropFirst(5).trimmingCharacters(in: .whitespaces)
            if payload == "[DONE]" { done = true; break }
            guard let json = (try? JSONSerialization.jsonObject(with: Data(payload.utf8))) as? [String: Any] else { continue }
            if responses {
                let event = try Self.responsesEvent(json, into: &result)
                if !reportedReceiving, !event.text.isEmpty || !event.reasoning.isEmpty {
                    reportedReceiving = true
                    receiving()
                }
                result.reasoningChars += event.reasoning.count
                if !event.text.isEmpty {
                    if result.firstToken == nil { result.firstToken = now() - started }
                    result.text += event.text
                    if result.firstDo == nil, StreamMarks.completeDoLine(result.text) { result.firstDo = now() - started }
                }
                if event.done { done = true; break }
                continue
            }
            try Self.checkError(json)
            if let tree = Self.tree(json) { result.tree = tree; continue }
            let choice = (json["choices"] as? [[String: Any]])?.first
            let delta = choice?["delta"] as? [String: Any]
            Self.note(json, choice, into: &result)
            let reasoning = Self.reasoning(delta)
            if !reportedReceiving, !reasoning.isEmpty || !(delta?["content"] as? String ?? "").isEmpty {
                reportedReceiving = true
                receiving()
            }
            result.reasoningChars += reasoning.count
            guard let piece = delta?["content"] as? String, !piece.isEmpty else { continue }
            if result.firstToken == nil { result.firstToken = now() - started }
            result.text += piece
            if result.firstDo == nil, StreamMarks.completeDoLine(result.text) { result.firstDo = now() - started }
        }
        if let plain {  // its error (or a reply in another shape) says what went wrong; anything else shows its start
            let raw = Data(plain.joined(separator: "\n").utf8)
            guard (try? JSONSerialization.jsonObject(with: raw)) is [String: Any] else {
                throw LLMError(message: "unexpected reply (HTTP \(status), no stream): \(String(decoding: raw.prefix(200), as: UTF8.self))")
            }
            var answer = try Self.message(raw)
            answer.responseSeconds = responseSeconds
            return (status, answer, "", retry)
        }
        // A stream cut before its end (no [DONE], no finish_reason) is a lost reply, not a short one.
        guard done || result.finishReason != nil else {
            DebugLog.write("llm: stream ended early after \(result.text.count) chars")
            throw LLMError(message: "the model's reply stream ended before it finished", reason: "stream_cut")
        }
        result.rawChars = result.text.count
        return (status, result, "", retry)
    }

    /// choices[0].message of a non-streamed reply.
    nonisolated static func message(_ raw: Data) throws -> ChatResult {
        let json = try JSONSerialization.jsonObject(with: raw) as? [String: Any]
        if let json { try Self.checkError(json) }
        let choice = (json?["choices"] as? [[String: Any]])?.first
        guard let json, let msg = choice?["message"] as? [String: Any] else {
            throw LLMError(message: "bad LLM reply: \(String(decoding: raw.prefix(200), as: UTF8.self))")
        }
        var result = ChatResult(text: msg["content"] as? String ?? "", firstToken: nil, total: 0)
        result.tree = tree(json)
        note(json, choice, into: &result)
        result.reasoningChars = reasoning(msg).count
        result.rawChars = result.text.count
        return result
    }

    /// The free line's `{"handsy": {"tree": …}}` (sent before [DONE], or inside a non-streamed result).
    nonisolated static func tree(_ json: [String: Any]) -> Data? {
        guard let tree = (json["handsy"] as? [String: Any])?["tree"] as? [String: Any] else { return nil }
        return try? JSONSerialization.data(withJSONObject: tree)
    }

    /// Providers can report errors inside an HTTP 200 stream or JSON response.
    private nonisolated static func checkError(_ json: [String: Any]) throws {
        guard let error = json["error"] else { return }
        let message = (error as? [String: Any])?["message"] as? String ?? (error as? String) ?? "Provider error"
        let code = (error as? [String: Any])?["code"].map { "\($0)" }  // e.g. the free line's "busy"
        throw LLMError(message: String(message.prefix(300)), reason: code ?? "stream_error")
    }

    /// finish_reason and usage, from whichever event carries them.
    private nonisolated static func note(_ json: [String: Any], _ choice: [String: Any]?, into result: inout ChatResult) {
        if let reason = choice?["finish_reason"] as? String { result.finishReason = reason }
        if let usage = json["usage"] as? [String: Any] { result.usage = usage.compactMapValues { $0 as? Int } }
        if let model = json["model"] as? String, !model.isEmpty { result.servedModel = model }
    }

    /// Reasoning text (vLLM/DeepSeek `reasoning_content`, others `reasoning`).
    private nonisolated static func reasoning(_ part: [String: Any]?) -> String {
        part?["reasoning_content"] as? String ?? part?["reasoning"] as? String ?? ""
    }
}

/// When the first complete `DO:` line has arrived in a streamed reply. Measurement only.
enum StreamMarks {
    static func completeDoLine(_ text: String) -> Bool {
        text.range(of: #"(?m)^\s*DO\s*[:：].+\n"#, options: .regularExpression) != nil
    }
}
