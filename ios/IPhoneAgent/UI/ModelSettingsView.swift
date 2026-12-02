import SwiftUI

/// Settings › Model: endpoint, key and the model picked from the endpoint's list; overrides under Advanced.
struct ModelSettingsView: View {
    @ObservedObject var app: AppModel
    @ObservedObject var settings: Settings
    @State private var testing = false
    @State private var advanced = false
    @AppStorage(ModelImage.key) private var shrinkImage = true
    @AppStorage(AppModel.prewarmKey) private var prewarm = true
    @AppStorage(BriefThink.key) private var briefThink = false

    var body: some View {
        Form {
            if Trial.available {
                DecidersPanel(settings: settings, inForm: true)
            } else {
                HeaderSection {
                    ProviderFields(settings: settings)
                } header: {
                    Text("Model Provider")
                } footer: {
                    if let url = settings.provider.keyURL { Link("Get an API key", destination: url) }
                }
            }
            Section {
                NavigationLink { ToolsView() } label: { ToolsRowLabel() }
            }
            Section {
                Button {
                    testing = true
                    Task { await app.pingLLM(); testing = false }
                } label: {
                    HStack {
                        Text("Test Connection")
                        Spacer()
                        if testing { ProgressView() } else if let ok = app.modelOK {
                            Image(systemName: ok ? "checkmark.circle.fill" : "xmark.octagon.fill")
                                .foregroundStyle(ok ? Palette.ok : Palette.stop)
                        }
                    }
                }
                .disabled(testing || !app.modelReady)
                if app.modelTestStarted != nil || app.modelTestSeconds != nil { ModelTestTimingView(app: app) }  // no empty row
                if let error = app.modelError {
                    Text(verbatim: error).font(.footnote).foregroundStyle(Palette.stop)
                }
            }
            HeaderSection {
                DisclosureGroup("Advanced", isExpanded: $advanced) {
                    let same = String(localized: "Same as Model")
                    ModelPicker(settings: settings, title: "Planner model", selection: $settings.plannerModel, automatic: same,
                                forPlanner: true)
                    ModelPicker(settings: settings, title: "Actor model", selection: $settings.actorModel, automatic: same)
                    Picker("Token parameter", selection: $settings.tokenParam) {
                        ForEach(["auto"] + LLMClient.tokenParams, id: \.self) { Text(verbatim: $0) }
                    }
                    TextField("Extra body JSON", text: $settings.extraBody, prompt: Text(verbatim: "{}"))
                        .font(.body.monospaced())
                    Toggle("Smaller screenshots", isOn: $shrinkImage)
                    Toggle("Pre-warm screen stream", isOn: $prewarm)
                    Toggle("Short reasons", isOn: $briefThink)
                }
            } footer: {
                if advanced {
                    VStack(alignment: .leading, spacing: 6) {
                        Text("A Planner model different from the Actor model answers the rounds that need judgement: the first one, a run going in circles, and the check before it finishes. A strong planner with a fast actor keeps most steps quick.")
                        Text("Smaller screenshots send the model a 540-pixel-wide copy of the screen, which uploads faster. Pre-warm streams the screen while this app is open, so a run sees the screen sooner.")
                        Text("Short reasons has the model explain each step in one short sentence, so steps come back sooner.")
                    }
                }
            }
        }
        .textInputAutocapitalization(.never)
        .autocorrectionDisabled()
        .navigationTitle("Model")
        .decidersSheetHost(settings: settings)  // Jev's and the model's sheets, from the Form (not from their row)
        .navigationBarTitleDisplayMode(.inline)
        .chatGPTSignInHost(enabled: !Trial.available)  // with the free line, ModelFieldsSheet hosts it

    }
}
