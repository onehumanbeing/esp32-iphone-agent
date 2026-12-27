import Foundation

/// The covers and sheets the root view presents. iOS 16 aborts (an NSException in -presentViewController run from a
/// transition's completion) when one of them is set while another is still animating in or out, so code paths that
/// present on their own (notification actions, a run's end, Siri) go through `AppModel.presentWhenClear`.
enum RootModal: Hashable, CaseIterable {
    case review, setup, aiConsent, quickAsk, inputProbe, callGuide

    /// How long a cover takes to finish coming up after its content appears.
    static let settle: TimeInterval = 0.5

    /// A root modal is moving: one is asked for but not on screen yet, on screen but no longer asked for (closing),
    /// or appeared less than `settle` ago (still animating in).
    static func moving(wanted: Set<RootModal>, onScreen: Set<RootModal>, appearedAt: Date, now: Date = Date()) -> Bool {
        wanted != onScreen || now.timeIntervalSince(appearedAt) < settle
    }
}

@MainActor
extension AppModel {
    /// The root modals whose state asks for them to be on screen.
    var modalsWanted: Set<RootModal> {
        var wanted = Set<RootModal>()
        if review != nil { wanted.insert(.review) }
        if setupPage != nil { wanted.insert(.setup) }
        if aiConsentRun != nil { wanted.insert(.aiConsent) }
        if quickAsk { wanted.insert(.quickAsk) }
        if inputProbe { wanted.insert(.inputProbe) }
        if CallGuide.shared.shown != nil { wanted.insert(.callGuide) }  // shown: a waiting guide is not up yet
        return wanted
    }

    var rootModalMoving: Bool {
        RootModal.moving(wanted: modalsWanted, onScreen: modalsOnScreen, appearedAt: modalAppearedAt)
    }

    /// The root view's modal content came up or went away (its onAppear / onDisappear).
    func modal(_ modal: RootModal, onScreen: Bool) {
        if onScreen {
            modalsOnScreen.insert(modal)
            modalAppearedAt = Date()
        } else {
            modalsOnScreen.remove(modal)
        }
    }

    /// Runs `present` at once when no root modal is moving, else once they have settled. A missed onDisappear (the app
    /// was in the background) would keep them "moving" for good, so after 3 s it presents anyway and logs it.
    func presentWhenClear(_ what: String, _ present: @escaping @MainActor () -> Void) {
        guard rootModalMoving else { present(); return }
        Task { @MainActor [weak self] in
            for _ in 0..<30 {
                try? await Task.sleep(nanoseconds: 100_000_000)
                guard let self else { return }
                if !self.rootModalMoving { present(); return }
            }
            DebugLog.write("present \(what): root modals still moving after 3 s; presenting anyway")
            present()
        }
    }

    /// A one-off message (the root alert), once no cover is moving.
    func tell(_ text: String?) {
        guard let text else { return }
        presentWhenClear("notice") { [weak self] in self?.notice = text }
    }
}
