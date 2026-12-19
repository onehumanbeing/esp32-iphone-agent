import SwiftUI
import ImageIO
import UniformTypeIdentifiers

/// Every run as a row with its last screen, outcome, steps and time; tap to replay. In the sidebar (Sidebar), so
/// its tools (import, delete many) are a row of its own instead of a navigation bar's.
struct RunsView: View {
    @ObservedObject var app: AppModel
    @ObservedObject var runs: RunStore
    @ObservedObject var agent: AgentLoop
    @Binding var importing: Bool  // from the sidebar header's menu (RunsMenu)
    @Binding var bulkDelete: Bool?  // asking to delete many runs: true = only the failed ones
    @State private var importError: String?
    @State private var showingDeleteError = false
    @State private var deleteError = ""

    var body: some View {
        List {
            if runs.runs.isEmpty {
                Text("Every run is recorded here step by step, so you can replay what I did.")
                    .font(.footnote).foregroundStyle(.secondary).listRowBackground(Color.clear).listRowSeparator(.hidden)
            }
            ForEach(runs.runs) { run in
                Button { app.showSidebar = false; app.openReview(run: run.id) } label: { RunSideRow(run: run, running: isRunning(run)) }
                    .buttonStyle(.plain)
                    // a long press, not a swipe: the drawer itself goes away with a swipe to the left, and the two
                    // fought, as on the chats' rows
                    .contextMenu {
                        if app.canDeleteRun(run) {
                            Button("Delete run", systemImage: "trash", role: .destructive) { delete(run) }
                        }
                    }
                    .handsyRunAnnotation(run.id)  // Siri: "replay this one"
                    .listRowBackground(Color.clear)
                    .listRowSeparator(.hidden)
                    .listRowInsets(EdgeInsets(top: 2, leading: Space.l, bottom: 2, trailing: Space.l))
            }
        }
        .listStyle(.plain)
        .scrollContentBackground(.hidden)
        .confirmationDialog(bulkDelete == true ? LocalizedStringKey("Delete failed runs? This can't be undone.")
                                               : LocalizedStringKey("Delete all runs? This can't be undone."),
                            isPresented: Binding(get: { bulkDelete != nil }, set: { if !$0 { bulkDelete = nil } }),
                            titleVisibility: .visible, presenting: bulkDelete) { failedOnly in
            Button(failedOnly ? LocalizedStringKey("Delete Failed Runs") : LocalizedStringKey("Delete All Runs"), role: .destructive) { deleteRuns(failedOnly: failedOnly) }
        }
        .fileImporter(isPresented: $importing, allowedContentTypes: [.zip]) { result in
            do { try app.importRuns(result.get()) } catch { importError = error.localizedDescription }
        }
        .alert("Could not import", isPresented: Binding(get: { importError != nil }, set: { if !$0 { importError = nil } })) {
            Button("OK", role: .cancel) {}
        } message: { Text(verbatim: importError ?? "") }
        .alert("Could not delete run", isPresented: $showingDeleteError) {} message: {
            Text(verbatim: deleteError)
        }
        .refreshable { runs.reload() }
        .onAppear { runs.reload() }
    }

    private func isRunning(_ run: Run) -> Bool {
        app.outcome(for: run) == .running
    }

    private func deleteRuns(failedOnly: Bool) {
        do { try app.deleteRuns(failedOnly: failedOnly) }
        catch { deleteError = error.localizedDescription; showingDeleteError = true }
    }

    private func delete(_ run: Run) {
        do { try app.deleteRun(run) }
        catch { deleteError = error.localizedDescription; showingDeleteError = true }
    }
}

/// The Runs part's tools, at the sidebar header's right in place of New chat: import a run, delete many.
struct RunsMenu: View {
    @ObservedObject var runs: RunStore
    @Binding var importing: Bool
    @Binding var bulkDelete: Bool?

    var body: some View {
        Menu {
            Button("Import Run…", systemImage: "square.and.arrow.down") { importing = true }
            Divider()
            Button("Delete Failed Runs", systemImage: "xmark.circle", role: .destructive) { bulkDelete = true }
                .disabled(runs.runs.isEmpty)
            Button("Delete All Runs", systemImage: "trash", role: .destructive) { bulkDelete = false }
                .disabled(runs.runs.isEmpty)
        } label: {
            Image(systemName: "ellipsis.circle").font(.system(size: 19, weight: .medium))
        }
        .tint(.primary)
        .accessibilityLabel(Text("Run options"))
        .accessibilityIdentifier("runs-menu")
    }
}

struct RunRow: View {
    let run: Run
    var running = false

    var body: some View {
        HStack(spacing: Space.m) {
            if DeviceKind.isPad { Thumb(url: run.cover, fitted: true) } else { Thumb(url: run.cover).frame(width: 52, height: 112) }
            VStack(alignment: .leading, spacing: Space.xs) {
                Text(verbatim: run.task.isEmpty ? String(localized: "Untitled run") : run.task)
                    .font(.headline).lineLimit(2)
                if run.imported {
                    Label("Imported", systemImage: "square.and.arrow.down").foregroundStyle(.secondary)
                } else {
                    OutcomeLabel(outcome: running ? .running : run.outcome)
                }
                if let result = run.result {
                    Text(verbatim: result).font(.subheadline).lineLimit(2)
                }
                Text(details).font(.caption).foregroundStyle(.secondary).monospacedDigit()
            }
            Spacer(minLength: 0)
        }
        .padding(.vertical, Space.xs)
        .contentShape(Rectangle())
        .accessibilityElement(children: .combine)
        .accessibilityHint(Text("Opens the replay"))
    }

    private var details: String {
        run.stats + " · " + run.date.formatted(.relative(presentation: .named))
    }
}

struct OutcomeLabel: View {
    let outcome: Outcome

    /// An HStack, not a Label: in a list a Label's icon gets a column of its own, which left a wide gap.
    var body: some View {
        HStack(spacing: 4) {
            Image(systemName: Self.symbol(outcome))
            Text(Self.title(outcome))
        }
        .foregroundStyle(Self.tint(outcome))
    }

    static func symbol(_ o: Outcome) -> String {
        switch o {
        case .running: return "circle.dotted"
        case .done: return "checkmark.circle.fill"
        case .failed: return "xmark.circle.fill"
        case .stopped: return "stop.circle.fill"
        }
    }

    static func title(_ o: Outcome) -> LocalizedStringKey {
        switch o { case .running: return "Running"; case .done: return "Done"; case .failed: return "Failed"; case .stopped: return "Stopped" }
    }

    static func tint(_ o: Outcome) -> Color {
        switch o { case .running: return .accentColor; case .done: return Palette.ok; case .failed: return Palette.stop; case .stopped: return .secondary }
    }
}

/// A run in the sidebar's narrow list: a small screen, the task on two lines, how it ended and when.
struct RunSideRow: View {
    let run: Run
    var running = false

    var body: some View {
        let outcome = running ? .running : run.outcome
        HStack(alignment: .top, spacing: Space.m) {
            Group {
                if let cover = run.cover, FileManager.default.fileExists(atPath: cover.path) {
                    Thumb(url: cover)
                } else {  // no screen kept (a run that stopped at once): how it ended, not an empty phone
                    RoundedRectangle(cornerRadius: 8, style: .continuous).fill(OutcomeLabel.tint(outcome).opacity(0.12))
                        .overlay(Image(systemName: OutcomeLabel.symbol(outcome)).font(.system(size: 15, weight: .semibold))
                            .foregroundStyle(OutcomeLabel.tint(outcome)))
                }
            }
            .frame(width: 34, height: 72)
            VStack(alignment: .leading, spacing: 3) {
                Text(verbatim: run.task.isEmpty ? String(localized: "Untitled run") : run.task)
                    .font(.subheadline.weight(.semibold)).lineLimit(2)
                Group {
                    if run.imported { Label("Imported", systemImage: "square.and.arrow.down").foregroundStyle(.secondary) }
                    else { OutcomeLabel(outcome: outcome) }
                }
                .font(.caption.weight(.medium))
                Text(verbatim: details).font(.caption).foregroundStyle(.secondary).lineLimit(1).monospacedDigit()
            }
            Spacer(minLength: 0)
        }
        .padding(.vertical, 6)
        .contentShape(Rectangle())
        .accessibilityElement(children: .combine)
        .accessibilityHint(Text("Opens the replay"))
    }

    /// When, and the steps and time when it took any.
    private var details: String {
        let when = run.date.formatted(.relative(presentation: .named))
        guard !run.moves.isEmpty else { return when }
        return ([String(localized: "\(run.moves.count) steps"), run.duration?.durationText].compactMap { $0 } + [when])
            .joined(separator: " · ")
    }
}

/// A screenshot from disk, phone-shaped.
struct Thumb: View {
    let url: URL?
    /// iPad: shown whole at its own aspect ratio, 112 pt tall and at most 160 pt wide, so a landscape screenshot is
    /// neither cropped nor spills over the row. Otherwise it fills the frame the caller gives it.
    var fitted = false
    @State private var loaded: UIImage?

    var body: some View {
        // a screenshot not shrunk yet is read off the main thread (2026-12-08: decoding them as a run started held
        // the main thread 1.4 s on the test phone); the placeholder shows meanwhile
        let image = loaded ?? url.flatMap { Self.cache.object(forKey: $0 as NSURL) }
        Group {
            if fitted {
                let size = Self.fitted(image?.size)
                content(image, fill: false).frame(width: size.width, height: size.height)
            } else {
                content(image, fill: true)
            }
        }
        .task(id: url) {
            loaded = nil
            guard let url, Self.cache.object(forKey: url as NSURL) == nil else { return }
            loaded = await Task.detached(priority: .userInitiated) { Self.image(url) }.value
        }
    }

    private func content(_ image: UIImage?, fill: Bool) -> some View {
        Group {
            if let image {
                if fill { Image(uiImage: image).resizable().scaledToFill() } else { Image(uiImage: image).resizable() }
            } else {
                Color(uiColor: .tertiarySystemFill)
                    .overlay(Image(systemName: DeviceKind.isPad ? "ipad" : "iphone").foregroundStyle(.tertiary))
            }
        }
        .clipShape(RoundedRectangle(cornerRadius: 8, style: .continuous))
        .overlay(RoundedRectangle(cornerRadius: 8, style: .continuous).stroke(Color(uiColor: .separator), lineWidth: 0.5))
    }

    /// A run's screenshot, read and shrunk once: the chat redraws its run cards about once a second, and each read
    /// and decoded the full-size screenshot again on the main thread (2026-12-08).
    private nonisolated(unsafe) static let cache: NSCache<NSURL, UIImage> = { let c = NSCache<NSURL, UIImage>(); c.countLimit = 120; return c }()
    nonisolated static func image(_ url: URL) -> UIImage? {
        if let known = cache.object(forKey: url as NSURL) { return known }
        guard let source = CGImageSourceCreateWithURL(url as CFURL, nil),
              let small = CGImageSourceCreateThumbnailAtIndex(source, 0, [
                kCGImageSourceCreateThumbnailFromImageAlways: true, kCGImageSourceCreateThumbnailWithTransform: true,
                kCGImageSourceThumbnailMaxPixelSize: 480] as CFDictionary) else { return nil }
        let image = UIImage(cgImage: small)
        cache.setObject(image, forKey: url as NSURL)
        return image
    }

    /// The image's size at 112 pt tall, or at 160 pt wide if that is narrower; phone-shaped with no image.
    static func fitted(_ image: CGSize?) -> CGSize {
        let aspect = image.flatMap { $0.width > 0 && $0.height > 0 ? $0.width / $0.height : nil } ?? 52 / 112
        let width = min(112 * aspect, 160)
        return CGSize(width: width, height: width / aspect)
    }
}
