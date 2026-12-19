import AVFoundation
import XCTest
@testable import IPhoneAgent

final class DictationTests: XCTestCase {
    /// The clip the line hears is a 16 kHz mono 16-bit WAV file, whatever the microphone's own format.
    func testTheClipIsA16kMonoWavFile() throws {
        let clip = Dictation.Clip()
        let input = try XCTUnwrap(AVAudioFormat(standardFormatWithSampleRate: 48_000, channels: 1))
        clip.begin(from: input)
        for _ in 0..<50 {  // one second of 48 kHz float samples
            let buffer = try XCTUnwrap(AVAudioPCMBuffer(pcmFormat: input, frameCapacity: 960))
            buffer.frameLength = 960
            clip.append(buffer)
        }
        let wav = try XCTUnwrap(clip.take())
        XCTAssertEqual(String(decoding: wav.prefix(4), as: UTF8.self), "RIFF")
        XCTAssertEqual(String(decoding: wav[8..<16], as: UTF8.self), "WAVEfmt ")
        XCTAssertEqual(wav[24..<28].withUnsafeBytes { $0.loadUnaligned(as: UInt32.self) }, 16_000)
        let seconds = Double(wav.count - 44) / 32_000
        XCTAssertEqual(seconds, 1, accuracy: 0.1)
        XCTAssertNil(clip.take(), "taken once")
    }

    /// Almost nothing recorded is no clip: the line is not asked about a tap by mistake.
    func testAVeryShortClipIsNotSent() throws {
        let clip = Dictation.Clip()
        let input = try XCTUnwrap(AVAudioFormat(standardFormatWithSampleRate: 16_000, channels: 1))
        clip.begin(from: input)
        let buffer = try XCTUnwrap(AVAudioPCMBuffer(pcmFormat: input, frameCapacity: 1600))
        buffer.frameLength = 1600  // 0.1 s
        clip.append(buffer)
        XCTAssertNil(clip.take())
    }
}
