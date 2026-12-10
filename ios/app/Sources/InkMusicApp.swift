import SwiftUI
import InkMusic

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
        AudioFilterBridge.shared.driver = SwiftAudioCrossover.shared
        LockArtworkBridge.shared.driver = SwiftLockArtwork.shared
        FullScreenBridge.shared.driver = FullScreenState.shared
    }

    var body: some Scene {
        WindowGroup {
            Screens()
                .ignoresSafeArea()
                .preferredColorScheme(.dark)
                .statusBarHidden(fullScreen.hidden)
                .persistentSystemOverlays(fullScreen.hidden ? .hidden : .automatic)
        }
    }
}

struct Screens: UIViewControllerRepresentable {
    func makeUIViewController(context: Context) -> UIViewController { MainKt.MainViewController() }
    func updateUIViewController(_ controller: UIViewController, context: Context) {}
}
