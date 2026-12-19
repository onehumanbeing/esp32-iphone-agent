import UIKit

/// The Manina keyboard: QWERTY, numbers with English punctuation, Chinese punctuation, and the agent's text handoff
/// (KeyboardBridge): text the agent wants in the field goes in through textDocumentProxy, never as key presses or
/// through the clipboard. No microphone: voice typing in a keyboard was refused by iOS after the first take on our test
/// iPhone X (iOS 16), so it is left out. Without Full Access it is a plain keyboard and the agent types the old way.
final class KeyboardViewController: UIInputViewController {
    private var layer = KeyboardKeys.Layer.letters
    private var shifted = false
    private let rows = UIStackView()
    private var lastRequest: String?
    private var repeatTimer: Timer?

    override func viewDidLoad() {
        super.viewDidLoad()
        KeyboardBridge.event("load fullAccess=\(hasFullAccess)")
        if hasFullAccess {
            KeyboardBridge.observe(KeyboardBridge.insertName) { [weak self] in self?.takeRequest() }
            KeyboardBridge.observe(KeyboardBridge.pingName) { [weak self] in self?.pong() }
        }
        rows.axis = .vertical
        rows.spacing = 8
        rows.translatesAutoresizingMaskIntoConstraints = false
        view.addSubview(rows)
        let height = view.heightAnchor.constraint(equalToConstant: 262)
        height.priority = .defaultHigh  // iOS sets its own height while the keyboard animates in
        NSLayoutConstraint.activate([
            rows.leadingAnchor.constraint(equalTo: view.leadingAnchor, constant: 3),
            rows.trailingAnchor.constraint(equalTo: view.trailingAnchor, constant: -3),
            rows.topAnchor.constraint(equalTo: view.topAnchor, constant: 4),
            rows.bottomAnchor.constraint(equalTo: view.bottomAnchor, constant: -4),
            height,
        ])
        build()
    }

    /// Text goes in only once the view has appeared: inserted while iOS was still bringing the keyboard up (it calls
    /// viewWillAppear several times), the text read back from the proxy but never reached the field: on our test
    /// iPhone X a note stayed empty after "inserted 15 chars", each time with one more appear right after the insert.
    private var appeared = false

    override func viewWillAppear(_ animated: Bool) {
        super.viewWillAppear(animated)
        appeared = false
        saveState(visible: true)
    }

    override func viewDidAppear(_ animated: Bool) {
        super.viewDidAppear(animated)
        appeared = true
        takeRequest()  // a request posted while iOS had us unloaded or was bringing us up
    }

    override func viewWillDisappear(_ animated: Bool) {
        super.viewWillDisappear(animated)
        appeared = false
    }

    override func viewDidDisappear(_ animated: Bool) {
        super.viewDidDisappear(animated)
        saveState(visible: false)
    }

    // MARK: The agent's text

    private var visible: Bool { view.window != nil }

    private func saveState(visible: Bool) {
        guard hasFullAccess else { return }  // no shared container without it
        KeyboardBridge.write(KeyboardBridge.State(visible: visible, fullAccess: true, at: KeyboardBridge.now(),
                                                  pid: ProcessInfo.processInfo.processIdentifier), KeyboardBridge.stateKey)
        KeyboardBridge.event(visible ? "appear" : "disappear")
    }

    private func pong() {
        saveState(visible: visible)
        KeyboardBridge.post(KeyboardBridge.pongName)
    }

    private func takeRequest() {
        guard hasFullAccess, appeared, let request = KeyboardBridge.read(KeyboardBridge.Request.self, KeyboardBridge.requestKey),
              KeyboardBridge.fresh(request, last: lastRequest) else { return }
        lastRequest = request.id
        textDocumentProxy.insertText(request.text)
        KeyboardBridge.write(KeyboardBridge.Ack(id: request.id, inserted: true, at: KeyboardBridge.now(), visible: visible,
                                                before: textDocumentProxy.documentContextBeforeInput), KeyboardBridge.ackKey)
        KeyboardBridge.event("inserted \(request.text.count) chars visible=\(visible)")
        KeyboardBridge.post(KeyboardBridge.ackName)
    }

    // MARK: Keys

    private func build() {
        rows.arrangedSubviews.forEach { $0.removeFromSuperview() }
        for line in KeyboardKeys.rows(layer, shifted: shifted, globe: needsInputModeSwitchKey) {
            let stack = UIStackView(arrangedSubviews: line.map(button))
            stack.spacing = 5
            stack.distribution = line.contains(.space) ? .fill : .fillEqually
            rows.addArrangedSubview(stack)
            stack.heightAnchor.constraint(equalToConstant: 46).isActive = true
            if let space = stack.arrangedSubviews.first(where: { ($0 as? KeyButton)?.key == .space }) {
                space.widthAnchor.constraint(greaterThanOrEqualTo: stack.widthAnchor, multiplier: 0.4).isActive = true
                for other in stack.arrangedSubviews where other !== space {
                    other.widthAnchor.constraint(greaterThanOrEqualToConstant: 40).isActive = true
                }
            }
        }
    }

    private func button(_ key: KeyboardKeys.Key) -> UIButton {
        let button = KeyButton(type: .system)
        button.key = key
        button.setTitle(KeyboardKeys.label(key, shifted: shifted), for: .normal)
        button.titleLabel?.font = .systemFont(ofSize: KeyboardKeys.text(key) != nil && key != .space && key != .newline ? 22 : 16)
        button.setTitleColor(.label, for: .normal)
        let function: Bool
        if case .char = key { function = false } else { function = key != .space }
        button.backgroundColor = function ? Self.functionKey : Self.letterKey
        button.layer.cornerRadius = 5
        switch key {
        case .globe: button.addTarget(self, action: #selector(handleInputModeList(from:with:)), for: .allTouchEvents)
        case .delete:
            button.addTarget(self, action: #selector(tapped(_:)), for: .touchUpInside)
            button.addGestureRecognizer(UILongPressGestureRecognizer(target: self, action: #selector(holdDelete(_:))))
        default: button.addTarget(self, action: #selector(tapped(_:)), for: .touchUpInside)
        }
        return button
    }

    @objc private func tapped(_ sender: KeyButton) {
        guard let key = sender.key else { return }
        UIDevice.current.playInputClick()
        if let text = KeyboardKeys.text(key) {
            textDocumentProxy.insertText(text)
            if shifted, case .char = key { shifted = false; build() }
            return
        }
        switch key {
        case .shift: shifted.toggle(); build()
        case .delete: textDocumentProxy.deleteBackward()
        case .layer(let next): layer = next; shifted = false; build()
        default: break
        }
    }

    @objc private func holdDelete(_ gesture: UILongPressGestureRecognizer) {
        switch gesture.state {
        case .began:
            repeatTimer = Timer.scheduledTimer(withTimeInterval: 0.08, repeats: true) { [weak self] _ in
                self?.textDocumentProxy.deleteBackward()
            }
        case .ended, .cancelled, .failed: repeatTimer?.invalidate(); repeatTimer = nil
        default: break
        }
    }

    private static let letterKey = UIColor { $0.userInterfaceStyle == .dark ? UIColor(white: 0.42, alpha: 1) : .white }
    private static let functionKey = UIColor { $0.userInterfaceStyle == .dark ? UIColor(white: 0.27, alpha: 1) : UIColor(white: 0.68, alpha: 1) }
}

extension KeyboardViewController: UIInputViewAudioFeedback {
    var enableInputClicksWhenVisible: Bool { true }
}

final class KeyButton: UIButton {
    var key: KeyboardKeys.Key?
}
