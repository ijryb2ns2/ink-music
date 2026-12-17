import SwiftUI
import Network
import Photos
import InkMusic

final class SwiftPhotoSaver: NSObject, PhotoSaveDriver {
    static let shared = SwiftPhotoSaver()

    func saveImageAtPath(path: String, done: @escaping (String?) -> Void) {
        let url = URL(fileURLWithPath: path)
        PHPhotoLibrary.requestAuthorization(for: .addOnly) { status in
            guard status == .authorized || status == .limited else {
                DispatchQueue.main.async { done("photos permission denied") }
                return
            }
            PHPhotoLibrary.shared().performChanges({
                PHAssetChangeRequest.creationRequestForAssetFromImage(atFileURL: url)
            }) { ok, err in
                DispatchQueue.main.async {
                    done(ok ? nil : (err?.localizedDescription ?? "failed to save"))
                }
            }
        }
    }
}

final class NetworkMonitor {
    static let shared = NetworkMonitor()
    private let monitor = NWPathMonitor()
    private let queue = DispatchQueue(label: "app.ink.music.network", qos: .utility)

    func start() {
        monitor.pathUpdateHandler = { path in
            let online = path.status == .satisfied
            let unmetered = online && !path.isExpensive && !path.isConstrained
            OfflineNetworkBridge.shared.update(isOnline: online, isUnmetered: unmetered)
        }
        monitor.start(queue: queue)
    }
}

final class FullScreenState: NSObject, ObservableObject, FullScreenDriver {
    static let shared = FullScreenState()
    @Published var hidden = false

    func setFullScreen(hidden: Bool) {
        DispatchQueue.main.async {
            self.hidden = hidden
        }
    }
}

// ink music on the iPhone: the Kotlin screens (InkMusic.framework, built from ios/) in a window of their own, edge to
// edge (they keep clear of the notch and the home bar themselves), always dark
@main
struct InkMusicApp: App {
    @ObservedObject private var fullScreen = FullScreenState.shared

    init() {
        NetworkMonitor.shared.start()
        AudioFilterBridge.shared.driver = SwiftAudioCrossover.shared
        AudioBeatBridge.shared.driver = SwiftBeatTracker.shared
        LockArtworkBridge.shared.driver = SwiftLockArtwork.shared
        FullScreenBridge.shared.driver = FullScreenState.shared
        LyricTranslationBridge.shared.driver = SwiftLyricTranslator.shared
        PhotoSaveBridge.shared.driver = SwiftPhotoSaver.shared
    }

    var body: some Scene {
        WindowGroup {
            Screens()
                .attachLyricTranslation(SwiftLyricTranslator.shared)
                .ignoresSafeArea()
                .preferredColorScheme(.dark)
                .statusBarHidden(fullScreen.hidden)
                .persistentSystemOverlays(fullScreen.hidden ? .hidden : .automatic)
        }
    }
}

private extension View {
    @ViewBuilder
    func attachLyricTranslation(_ translator: SwiftLyricTranslator) -> some View {
        #if canImport(Translation)
        if #available(iOS 18.0, *) {
            self.modifier(LyricTranslationModifier(translator: translator))
        } else {
            self
        }
        #else
        self
        #endif
    }
}

struct Screens: UIViewControllerRepresentable {
    func makeUIViewController(context: Context) -> UIViewController { MainKt.MainViewController() }
    func updateUIViewController(_ controller: UIViewController, context: Context) {}
}
