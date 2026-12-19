import PhotosUI
import SwiftUI

/// The chat's field: the microphone, the words, Send. A tap on the microphone starts listening: what is heard shows
/// above the field; Send sends it, the square puts it into the field instead. While a run goes the field adds
/// words to the run and Stop sits next to Send.
struct ChatComposer: View {
    @ObservedObject var app: AppModel
    @ObservedObject var agent: AgentLoop
    @ObservedObject var dictation: Dictation
    @Binding var text: String
    /// The field's words, kept here: the chat gets them (`text`) after a pause in typing, and at once on Send. Bound
    /// straight to the chat's scene storage, every key redrew the whole chat, and on our test iPhone X letters the
    /// board typed into the field went missing ("Tu on" for "Turn on"); Notes took the same typing fine.
    @State private var draft = ""
    @State private var handBack: Task<Void, Never>?
    var editing: FocusState<Bool>.Binding
    let send: (String) -> Void
    /// A picture to go with the words (a screenshot, a photo): picked here, sent by the chat with the next words.
    @Binding var picture: UIImage?
    @State private var picked: PhotosPickerItem?
    /// What was said shows in the chat at once while the line's model writes it down (nil: it is sent, or nothing).
    var waiting: (String?) -> Void = { _ in }
    @State private var sending = false
    private var talking: Bool { dictation.listening || dictation.transcribing && !sending }

    private var hasText: Bool { !draft.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty }
    private var running: Bool { agent.running || app.startingAgent || app.stopping }

    var body: some View {
        VStack(spacing: Space.s) {
            if dictation.listening { heard }
            if let picture, !talking { attached(picture) }
            if let error = dictation.error {
                Text(verbatim: error).font(.footnote).foregroundStyle(Palette.warning).multilineTextAlignment(.center)
            }
            // top-aligned: the buttons stay on the first line with the words when the focused field opens up below
            HStack(alignment: .top, spacing: 0) {
                if !talking && !running { photo.padding(.vertical, 5) }
                mic.padding(.vertical, 5).padding(.trailing, Space.xs)
                if talking { hint } else { field }
                trailing.padding(.vertical, 7)
            }
            .padding(.leading, 5).padding(.trailing, 7)
            .background(.regularMaterial, in: RoundedRectangle(cornerRadius: 24, style: .continuous))
            .shadow(color: .black.opacity(0.08), radius: 8, y: 2)
        }
        .padding(.horizontal, Space.m).padding(.top, Space.xs).padding(.bottom, Space.s)
        .padWidth(640)
        .animation(.spring(response: 0.3, dampingFraction: 0.85), value: dictation.listening)
        .animation(.easeOut(duration: 0.22), value: focused)
    }

    /// Typing: the field opens up to room for a few lines.
    private var focused: Bool { editing.wrappedValue && !talking }

    private var field: some View {
        TextField(running ? "Add to the task" : "Message", text: $draft, axis: .vertical)
            .font(.body)
            .lineLimit(focused ? 3...8 : 1...5)
            .focused(editing)
            .padding(.vertical, 13)
            .frame(minHeight: focused ? 96 : 48, alignment: .topLeading)
            .accessibilityIdentifier("chat-field")
            .onAppear { draft = text }
            .onValueChange(of: text) { _, words in  // the chat set the words (a draft, cleared after Send)
                guard words != draft else { return }
                handBack?.cancel()
                draft = words
            }
            .onValueChange(of: draft) { _, words in
                handBack?.cancel()
                handBack = Task { @MainActor in
                    try? await Task.sleep(nanoseconds: 600_000_000)
                    if !Task.isCancelled, text != words { text = words }
                }
            }
    }

    /// The field's words to the chat now (before Send, and before the field's words are changed here).
    private func flush() {
        handBack?.cancel()
        if text != draft { text = draft }
    }

    /// In the field's place while listening.
    private var hint: some View {
        Text(dictation.transcribing ? "Writing it down…" : "Listening… ↑ sends, ■ puts the words in the field")
            .font(.subheadline.weight(.medium))
            .foregroundStyle(Color.accentColor)
            .lineLimit(1).minimumScaleFactor(0.7)
            .frame(maxWidth: .infinity, minHeight: 48, alignment: .leading)
    }

    /// A tap starts listening (a tap, not a hold). While listening it is a square: a tap stops
    /// and puts what was heard into the field, to read, fix and send; Send sends it at once.
    private var mic: some View {
        Button { talking ? stopToField() : listen() } label: {
            Image(systemName: talking ? "stop.fill" : "mic")
                .font(.system(size: talking ? 14 : 19, weight: .medium))
                .foregroundStyle(talking ? Color.white : Color(uiColor: .label))
                .frame(width: 38, height: 38)
                .background(Circle().fill(talking ? Color.accentColor : .clear))
        }
        .buttonStyle(.borderless)
        // not while a run starts or goes: words said then went nowhere, and the microphone took the audio session
        .allowsHitTesting(!running && !dictation.transcribing).opacity(running || dictation.transcribing ? 0.35 : 1)
        .accessibilityLabel(talking ? Text("Stop listening") : Text("Talk"))
        .accessibilityIdentifier("chat-talk")
    }

    /// A picture from the photo library; no permission is asked, the system's picker hands over the one chosen.
    private var photo: some View {
        PhotosPicker(selection: $picked, matching: .images) {
            Image(systemName: "photo")
                .font(.system(size: 18, weight: .medium))
                .foregroundStyle(Color(uiColor: .label))
                .frame(width: 36, height: 38)
        }
        .buttonStyle(.borderless)
        .accessibilityLabel(Text("Add a picture"))
        .accessibilityIdentifier("chat-picture")
        .onValueChange(of: picked) { _, item in
            guard let item else { return }
            Task {
                if let data = try? await item.loadTransferable(type: Data.self), let image = UIImage(data: data) { picture = image }
                picked = nil
            }
        }
    }

    private func attached(_ image: UIImage) -> some View {
        HStack {
            Image(uiImage: image).resizable().scaledToFill().frame(width: 64, height: 64)
                .clipShape(RoundedRectangle(cornerRadius: 12, style: .continuous))
                .overlay(alignment: .topTrailing) {
                    Button { picture = nil } label: {
                        Image(systemName: "xmark.circle.fill").font(.system(size: 20))
                            .symbolRenderingMode(.palette).foregroundStyle(.white, Color.black.opacity(0.6))
                    }
                    .buttonStyle(.borderless)
                    .offset(x: 7, y: -7)
                    .accessibilityLabel(Text("Remove the picture"))
                }
            Spacer()
        }
        .padding(.leading, Space.s).padding(.top, Space.xs)
    }

    private func listen() {
        editing.wrappedValue = false
        Haptics.start()
        dictation.start()
    }

    /// The square: the words heard join the field's, nothing is sent.
    private func stopToField() {
        Haptics.tick()
        Task {
            let words = await dictation.words()
            if words.isEmpty { return nothingHeard() }
            draft = hasText ? draft + " " + words : words
            flush()
        }
    }

    /// Send while listening: what was heard goes at once (after the field's own words, when there are some).
    /// The words show in the chat at once, as the iPhone heard them ("Writing it down…" in the
    /// field looked like the app was stuck); the line's better words replace them when they come, and then it is sent.
    private func sendHeard() {
        let typed = hasText ? draft + " " : ""
        let seen = (typed + dictation.text).trimmingCharacters(in: .whitespacesAndNewlines)
        draft = ""
        flush()
        sending = true
        waiting(seen.isEmpty ? "…" : seen)
        Task {
            let words = (typed + (await dictation.words())).trimmingCharacters(in: .whitespacesAndNewlines)
            sending = false
            waiting(nil)
            if words.isEmpty { return nothingHeard() }
            send(words)
        }
    }

    private func nothingHeard() {
        if dictation.error == nil { dictation.error = String(localized: "I didn't catch that. Try again, or type it.") }
        DispatchQueue.main.asyncAfter(deadline: .now() + 4) { dictation.error = nil }
    }

    private var heard: some View {
        HStack(spacing: Space.s) {
            Image(systemName: "waveform").foregroundStyle(Color.accentColor).pulsing(true)
            Text(verbatim: dictation.text.isEmpty ? "…" : dictation.text).font(.body).lineLimit(4)
                .frame(maxWidth: .infinity, alignment: .leading)
        }
        .padding(Space.m)
        .background(.regularMaterial, in: RoundedRectangle(cornerRadius: 18, style: .continuous))
        .transition(.move(edge: .bottom).combined(with: .opacity))
    }

    @ViewBuilder private var trailing: some View {
        if app.stopping {
            ProgressView().frame(width: 34, height: 34)
        } else {
            // listening: Send takes what was said, also before the iPhone's own recognizer showed a word of it
            let ready = !dictation.transcribing && (hasText || dictation.listening)
            round("arrow.up", ready ? Color.accentColor : Color(uiColor: .tertiarySystemFill), label: running ? "Add to the task" : "Send") {
                if talking { return sendHeard() }
                flush()
                send(draft)
            }
                .disabled(!ready)
                .accessibilityIdentifier("chat-send")
            if running {
                round(app.startingAgent ? "xmark" : "stop.fill", Palette.stop, label: app.startingAgent ? "Cancel" : "Stop") {
                    Haptics.stop()
                    Task { await app.stopAgent() }
                }
            }
        }
    }

    private func round(_ symbol: String, _ tint: Color, label: LocalizedStringKey, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Image(systemName: symbol).font(.system(size: 15, weight: .bold))
                .foregroundStyle(tint == Color(uiColor: .tertiarySystemFill) ? Color(uiColor: .tertiaryLabel) : .white)
                .frame(width: 34, height: 34).background(Circle().fill(tint))
        }
        .accessibilityLabel(Text(label))
    }
}
