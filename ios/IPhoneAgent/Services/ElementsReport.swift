import CryptoKit
import Foundation

/// The element boxes of the actor's last look, sent once with the next actor request (`X-Handsy-Elements`) so the
/// gateway keeps them with the records: which element a tap hit, for training. The look's model image names them
/// (`img`, the sha256 the gateway files that image under), so the tree may finish after its own request went.
/// Roles and boxes only, no labels (no screen text). Free-line runs only: never on a Manina AI key run or with one's
/// own Jev key (Settings.client). Henry 2026-11-29.
final class ElementsReport: @unchecked Sendable {
    static let shared = ElementsReport()
    static let header = "X-Handsy-Elements"
    /// Elements past it are left out. A screen is 2-4 KB; the gateway (uvicorn on h11) takes 16 KB of headers in all.
    static let maxBytes = 6000
    private let lock = NSLock()
    private var pending: String?

    /// `{"img":"<sha256 of image>","e":[[id,"role",x0,y0,x1,y1],...]}`, boxes in 0-1000, ids as the free line's listing
    /// numbers them (`candidates`, UITree.compactListing).
    static func value(_ tree: UITree, image: Data) -> String {
        let sha = SHA256.hash(data: image).map { String(format: "%02x", $0) }.joined()
        let head = "{\"img\":\"\(sha)\",\"e\":[", tail = "]}"
        var rows: [String] = [], size = head.count + tail.count
        let sx = 1000 / Double(max(1, tree.w)), sy = 1000 / Double(max(1, tree.h))
        for (i, n) in tree.candidates.enumerated() {
            let b = n.box
            let role = n.role.filter { $0.isASCII && ($0.isLetter || $0 == "_") }
            let row = "[\(i + 1),\"\(role)\",\(Int(Double(b[0]) * sx)),\(Int(Double(b[1]) * sy)),"
                + "\(Int(Double(b[2]) * sx)),\(Int(Double(b[3]) * sy))]"
            if size + row.count + 1 > maxBytes { break }
            rows.append(row)
            size += row.count + 1
        }
        return head + rows.joined(separator: ",") + tail
    }

    func set(_ tree: UITree, image: Data) {
        let value = Self.value(tree, image: image)
        lock.withLock { pending = value }
    }

    func clear() { lock.withLock { pending = nil } }

    /// The header for the next actor request, once per look.
    func take() -> [String: String] {
        // kept until the next look's boxes replace it: a look ahead that was cancelled, or a retry, took it and the
        // request that counted went without (2026-12-01). The gateway files boxes by their image's sha256, so the
        // same boxes on two calls are one record.
        let value: String? = lock.withLock { pending }
        DebugLog.write(value.map { "elements: sent \($0.count) bytes" } ?? "elements: none for this request")
        return value.map { [Self.header: $0] } ?? [:]
    }
}
