import SwiftUI

/// A found board's signal as bars (nearer boards are louder); nothing when it is not known yet.
struct SignalBars: View {
    let rssi: Int
    var body: some View {
        if rssi < 0 {
            Image(systemName: "cellularbars", variableValue: min(1, max(0.1, Double(rssi + 95) / 45)))
                .foregroundStyle(.secondary)
                .accessibilityLabel(Text(verbatim: "\(rssi) dBm"))
        }
    }
}
