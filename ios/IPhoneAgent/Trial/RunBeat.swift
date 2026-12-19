import Foundation
import os

/// How the last process ended mid-run, for the lease given back at the next launch (`app_restart`): a beat every
/// ~10 s while a run goes (in front or not, memory left) and a flag set when iOS says the app is quitting
/// (`willTerminate`, sent when the user swipes a running app away; never on a memory kill or a crash).
/// UserDefaults, not the keychain: cheap, and only this install reads it.
enum RunBeat {
    static let every = 10.0
    private static let beatKey = "runBeat", quitKey = "runBeatQuit"

    struct Beat: Codable, Equatable {
        var at: Double        // Date().timeIntervalSince1970
        var background: Bool
        var freeMB: Int       // os_proc_available_memory, MB
        /// When the app went to the background (nil in front): a beat later than this one shows it kept running there.
        var bgSince: Double? = nil
        /// The least memory left at any beat of this run, MB: the run's peak, not only its last moment.
        var lowMB: Int? = nil
    }

    /// A new run: no beat or flag of an earlier one is left to be read as this one's.
    static func clear(_ defaults: UserDefaults = .standard) {
        defaults.removeObject(forKey: beatKey)
        defaults.removeObject(forKey: quitKey)
    }

    static func beat(background: Bool, _ defaults: UserDefaults = .standard,
                     at: Double = Date().timeIntervalSince1970, freeMB: Int = Int(os_proc_available_memory() / 1_048_576)) {
        let before = last(defaults).beat
        var beat = Beat(at: at, background: background, freeMB: freeMB)
        beat.bgSince = background ? (before?.background == true ? before?.bgSince ?? at : at) : nil
        beat.lowMB = min(freeMB, before?.lowMB ?? before?.freeMB ?? freeMB)
        defaults.set(try? JSONEncoder().encode(beat), forKey: beatKey)
    }

    static func quitting(_ defaults: UserDefaults = .standard) { defaults.set(true, forKey: quitKey) }

    static func last(_ defaults: UserDefaults = .standard) -> (beat: Beat?, quit: Bool) {
        (defaults.data(forKey: beatKey).flatMap { try? JSONDecoder().decode(Beat.self, from: $0) }, defaults.bool(forKey: quitKey))
    }

    /// run_end `error`: user_quit (iOS said it was quitting), fg_exit (last seen in front: a crash or the watchdog),
    /// and two background ends. bg_killed: beats kept coming in the background, so the app was running there when it
    /// ended (a memory kill or a crash). bg_suspended: no beat after it went to the background, so iOS had suspended it
    /// and it ended unseen: evicted to free memory, or swiped away (a suspended app gets no willTerminate), which the
    /// app cannot tell apart. One `bg_killed` word had covered both and read as a memory kill. nil with no beat.
    static func kind(_ beat: Beat?, quit: Bool) -> String? {
        if quit { return "user_quit" }
        guard let beat else { return nil }
        guard beat.background else { return "fg_exit" }
        return beat.at - (beat.bgSince ?? beat.at) >= 1 ? "bg_killed" : "bg_suspended"
    }

    /// run_end `step`: the least memory left at any beat of the run, in buckets.
    static func memory(_ beat: Beat?) -> String? {
        guard let mb = beat.map({ $0.lowMB ?? $0.freeMB }) else { return nil }
        let bucket = [100, 250, 500, 1000].first { mb < $0 }
        return bucket.map { "mem_lt\($0)" } ?? "mem_1000plus"
    }
}
