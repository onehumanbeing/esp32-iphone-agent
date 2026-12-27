import AVFoundation
import Speech
import UIKit

/// The chat's microphone: a tap starts listening. While it listens the iPhone's own recognizer shows the words
/// (SFSpeechRecognizer, on the device); the clip is kept too, and at the end the line's model writes it down
/// (`hear`: Chinese and English as spoken, which Apple's one-language recognizer cannot). Without that, or when
/// it fails, Apple's words stand. Only while the app is in front and no run goes; the audio session is given
/// back at the end.
@MainActor final class Dictation: ObservableObject {
    @Published private(set) var listening = false
    @Published private(set) var transcribing = false  // the clip is with the line's model
    @Published private(set) var text = ""
    @Published var error: String?
    /// Writes a WAV clip down (Trial.hear); nil = no answer, the iPhone's own words stand. Set by the chat when
    /// the Manina AI line is the model and the user agreed to send to it.
    var hear: ((Data) async -> String?)?
    private let engine = AVAudioEngine()
    private var request: SFSpeechAudioBufferRecognitionRequest?
    private var task: SFSpeechRecognitionTask?
    private let clip = Clip()
    /// Settings › Developer › Keep my voice clips: what the microphone heard, as it came, in Documents/voice (for
    /// a video's sound track). Off unless turned on.
    static let keepKey = "keepVoiceClips"
    static var kept: URL { AgentFiles.root.appendingPathComponent("voice") }
    private var keeping: AVAudioFile?

    func start() {
        guard !listening, !transcribing else { return }
        text = ""
        error = nil
        listening = true  // at once, so a quick stop still finds something to stop
        DebugLog.write("dictation: start")
        Task {
            guard await Self.permitted() else {
                listening = false
                DebugLog.write("dictation: microphone or speech recognition not allowed")
                error = String(localized: "Allow Microphone and Speech Recognition for this app in Settings to talk to me.")
                return
            }
            guard listening else { return DebugLog.write("dictation: stopped while iOS was asking") }
            do { try begin() } catch {
                DebugLog.write("dictation: \(error.localizedDescription)")
                finish()
                self.error = String(localized: "The microphone couldn't start. Type it instead.")
            }
        }
    }

    /// Stops listening; returns what the iPhone's own recognizer heard.
    @discardableResult func stop() -> String {
        let heard = text.trimmingCharacters(in: .whitespacesAndNewlines)
        if listening { DebugLog.write("dictation: stop, heard \(heard.count) chars") }
        finish()
        return heard
    }

    /// Stops listening and returns the words: the line's model's when it answers, else the iPhone's own.
    func words() async -> String {
        let local = stop()
        let wav = clip.take()
        // under ~0.4 s nothing was said; a clip cut at Clip.limit is missing its end, so the iPhone's words stand
        guard let hear, let wav, !clip.cut else { return local }
        transcribing = true
        defer { transcribing = false }
        let started = Date()
        let heard = await hear(wav)?.trimmingCharacters(in: .whitespacesAndNewlines)
        DebugLog.write(String(format: "dictation: line %@ in %.1f s (%d KB clip), local %d chars",
                              heard.map { "heard \($0.count) chars" } ?? "gave no answer", Date().timeIntervalSince(started),
                              wav.count / 1024, local.count))
        if let heard, !heard.isEmpty { return heard }
        return local
    }

    private func begin() throws {
        guard let recognizer = Self.recognizer(), recognizer.isAvailable else {
            throw NSError(domain: "Dictation", code: 1, userInfo: [NSLocalizedDescriptionKey: "no recognizer for this language"])
        }
        let session = AVAudioSession.sharedInstance()
        try session.setCategory(.record, mode: .measurement, options: .duckOthers)
        try session.setActive(true, options: .notifyOthersOnDeactivation)
        let request = SFSpeechAudioBufferRecognitionRequest()
        request.shouldReportPartialResults = true
        if recognizer.supportsOnDeviceRecognition { request.requiresOnDeviceRecognition = true }
        DebugLog.write("dictation: listening (\(recognizer.locale.identifier), on device \(request.requiresOnDeviceRecognition))")
        self.request = request
        let input = engine.inputNode
        let format = input.outputFormat(forBus: 0)
        clip.begin(from: format)
        let clip = clip
        keeping = UserDefaults.standard.bool(forKey: Self.keepKey) ? Self.newFile(format) : nil
        let keeping = keeping
        input.removeTap(onBus: 0)
        input.installTap(onBus: 0, bufferSize: 1024, format: format) { buffer, _ in
            request.append(buffer)
            clip.append(buffer)
            try? keeping?.write(from: buffer)
        }
        engine.prepare()
        try engine.start()
        task = recognizer.recognitionTask(with: request) { [weak self] result, failure in
            let words = result?.bestTranscription.formattedString
            let reason = failure.map { ($0 as NSError).code == 216 || ($0 as NSError).code == 301 ? nil : $0.localizedDescription } ?? nil
            Task { @MainActor in
                guard let self, self.listening else { return }
                if let words { self.text = words }
                // a recognizer that fails says so: before, the error was dropped and nothing was sent
                if let reason, self.text.isEmpty, self.hear == nil {
                    DebugLog.write("dictation: recognizer failed: \(reason)")
                    self.error = String(localized: "I couldn't make out words (\(reason)). Try again, or type it.")
                }
            }
        }
    }

    /// Apple's recognizer hears one language at a time. Its Chinese one also writes English words said in between,
    /// its English one hears no Chinese at all: so with Chinese among the phone's languages (or as the keyboard in
    /// use), Chinese it is; otherwise the phone's language.
    /// The user's language: the iPhone's first language, regardless of the active keyboard.
    /// Use English when iOS has no recognizer for that language.
    static func recognizer(languages: [String] = Locale.preferredLanguages) -> SFSpeechRecognizer? {
        if let r = SFSpeechRecognizer(locale: Locale(identifier: locale(languages.first))), r.isAvailable { return r }
        return SFSpeechRecognizer(locale: Locale(identifier: "en-US"))
    }

    /// The recognizer's name for a language: Chinese is zh-CN unless it is a traditional one.
    static func locale(_ language: String?) -> String {
        guard let language, !language.isEmpty else { return "en-US" }
        guard language.hasPrefix("zh") else { return language }
        return language.hasPrefix("zh-Hant") || language.hasPrefix("zh-TW") || language.hasPrefix("zh-HK") ? language : "zh-CN"
    }

    private func finish() {
        guard listening || engine.isRunning else { return }
        listening = false
        if engine.isRunning {
            engine.stop()
            engine.inputNode.removeTap(onBus: 0)
        }
        request?.endAudio()
        task?.cancel()
        (request, task, keeping) = (nil, nil, nil)
        try? AVAudioSession.sharedInstance().setActive(false, options: .notifyOthersOnDeactivation)
    }

    private static func newFile(_ format: AVAudioFormat) -> AVAudioFile? {
        try? FileManager.default.createDirectory(at: kept, withIntermediateDirectories: true)
        let name = DateFormatter()
        name.dateFormat = "yyyyMMdd-HHmmss"
        let url = kept.appendingPathComponent("voice-\(name.string(from: Date())).wav")
        let file = try? AVAudioFile(forWriting: url, settings: format.settings)
        DebugLog.write("dictation: keeping the clip as \(url.lastPathComponent)\(file == nil ? " failed" : "")")
        return file
    }

    private static func permitted() async -> Bool {
        let speech = await withCheckedContinuation { c in SFSpeechRecognizer.requestAuthorization { c.resume(returning: $0 == .authorized) } }
        guard speech else { return false }
        return await withCheckedContinuation { c in AVAudioSession.sharedInstance().requestRecordPermission { c.resume(returning: $0) } }
    }

    /// What the microphone heard as 16 kHz mono 16-bit samples, filled on the audio thread.
    final class Clip: @unchecked Sendable {
        /// The line takes 4 MiB (a little over two minutes at 32 KB a second); a spoken task is 5-20 s. Past two
        /// minutes the clip stops growing and the iPhone's own words are used (`cut`).
        static let limit = 120 * 16_000 * 2
        static let format = AVAudioFormat(commonFormat: .pcmFormatInt16, sampleRate: 16_000, channels: 1, interleaved: true)!
        private let lock = NSLock()
        private var samples = Data()
        private var converter: AVAudioConverter?
        private(set) var cut = false

        func begin(from input: AVAudioFormat) {
            lock.withLock { (samples, cut, converter) = (Data(), false, AVAudioConverter(from: input, to: Self.format)) }
        }

        func append(_ buffer: AVAudioPCMBuffer) {
            lock.withLock {
                guard let converter, !cut else { return }
                let ratio = Self.format.sampleRate / buffer.format.sampleRate
                guard let out = AVAudioPCMBuffer(pcmFormat: Self.format, frameCapacity: AVAudioFrameCount(Double(buffer.frameLength) * ratio) + 16) else { return }
                var fed = false
                var failure: NSError?
                converter.convert(to: out, error: &failure) { _, status in
                    if fed { status.pointee = .noDataNow; return nil }
                    fed = true
                    status.pointee = .haveData
                    return buffer
                }
                guard failure == nil, out.frameLength > 0, let data = out.int16ChannelData else { return }
                samples.append(UnsafeBufferPointer(start: data[0], count: Int(out.frameLength)))
                if samples.count >= Self.limit { cut = true }
            }
        }

        /// The clip as a WAV file; nil when almost nothing was recorded.
        func take() -> Data? {
            let pcm = lock.withLock { () -> Data in defer { samples = Data(); converter = nil }; return samples }
            return pcm.count < 16_000 * 2 * 4 / 10 ? nil : Self.wav(pcm)
        }

        static func wav(_ pcm: Data) -> Data {
            var data = Data()
            func put<T: FixedWidthInteger>(_ value: T) { withUnsafeBytes(of: value.littleEndian) { data.append(contentsOf: $0) } }
            data.append(contentsOf: Array("RIFF".utf8)); put(UInt32(36 + pcm.count)); data.append(contentsOf: Array("WAVEfmt ".utf8))
            put(UInt32(16)); put(UInt16(1)); put(UInt16(1)); put(UInt32(16_000)); put(UInt32(32_000)); put(UInt16(2)); put(UInt16(16))
            data.append(contentsOf: Array("data".utf8)); put(UInt32(pcm.count))
            data.append(pcm)
            return data
        }
    }
}
