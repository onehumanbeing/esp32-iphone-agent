import AVFoundation
import NaturalLanguage
import UIKit

/// Spoken updates: while a run works in other apps, the phone says aloud when it needs the user and how it ended.
/// Only with Screen Recording as the screen source. With AirPlay the phone's sound goes to the board with the
/// picture, so nobody would hear it (and "Listen to phone audio" would read it back to the model).
@MainActor final class RunVoice: NSObject, AVSpeechSynthesizerDelegate {
    static let key = "spokenUpdates"
    static var on: Bool { UserDefaults.standard.bool(forKey: key) }  // off until turned on in Settings

    private let voice = AVSpeechSynthesizer()

    override init() {
        super.init()
        voice.delegate = self
    }

    /// Says `text` over whatever plays (it is turned down for the moment), in the text's own language.
    func say(_ text: String) {
        let text = Self.spoken(text)
        guard !text.isEmpty else { return }
        let session = AVAudioSession.sharedInstance()
        do {
            // a mixable session may start from the background; a plain .playback one may not
            try session.setCategory(.playback, mode: .voicePrompt, options: [.duckOthers, .interruptSpokenAudioAndMixWithOthers])
            try session.setActive(true)
        } catch {
            DebugLog.write("voice: no audio session (\(error.localizedDescription)); not said: \(text.prefix(80))")
            return
        }
        let line = AVSpeechUtterance(string: text)
        line.voice = AVSpeechSynthesisVoice(language: Self.language(of: text))
        voice.speak(line)
        DebugLog.write("voice: \(text.prefix(120))")
    }

    func stop() {
        guard voice.isSpeaking else { return }
        voice.stopSpeaking(at: .immediate)
    }

    nonisolated func speechSynthesizer(_ synthesizer: AVSpeechSynthesizer, didFinish utterance: AVSpeechUtterance) { release() }
    nonisolated func speechSynthesizer(_ synthesizer: AVSpeechSynthesizer, didCancel utterance: AVSpeechUtterance) { release() }

    /// Nothing more to say: the other app's sound comes back up.
    private nonisolated func release() {
        Task { @MainActor in
            guard !self.voice.isSpeaking else { return }
            try? AVAudioSession.sharedInstance().setActive(false, options: .notifyOthersOnDeactivation)
        }
    }

    // MARK: - what is said

    /// One line for the ear: no Markdown marks or links, and only the first sentences of a long answer (the rest is
    /// on the run's card).
    static func spoken(_ text: String, limit: Int = 400) -> String {
        var s = text.replacingOccurrences(of: #"https?://\S+"#, with: "", options: .regularExpression)
        s = s.replacingOccurrences(of: #"[*_`#>|]+"#, with: " ", options: .regularExpression)
        s = s.replacingOccurrences(of: #"\s+"#, with: " ", options: .regularExpression).trimmingCharacters(in: .whitespaces)
        guard s.count > limit else { return s }
        let head = s.prefix(limit)
        let cut = head.lastIndex(where: { ".。!！?？;；".contains($0) }) ?? head.lastIndex(of: " ") ?? head.endIndex
        return String(head[..<cut]).trimmingCharacters(in: .whitespaces)
    }

    /// The voice for the text: its own language when that is clear, else the phone's.
    static func language(of text: String) -> String {
        let recognizer = NLLanguageRecognizer()
        recognizer.processString(text)
        guard let found = recognizer.dominantLanguage, (recognizer.languageHypotheses(withMaximum: 1)[found] ?? 0) > 0.6 else {
            return Locale.preferredLanguages.first ?? "en-US"
        }
        switch found {
        case .simplifiedChinese: return "zh-CN"
        case .traditionalChinese: return "zh-TW"
        default: return Locale.preferredLanguages.first { $0.hasPrefix(found.rawValue) } ?? found.rawValue
        }
    }
}

extension AppModel {
    /// Says a run's news aloud when the user can't see it: Screen Recording is the source, the app is behind
    /// another one, and Spoken Updates is on.
    func speak(_ text: String) {
        guard onDeviceCapture, RunVoice.on, UIApplication.shared.applicationState != .active else { return }
        speaker.say(text)
    }
}
