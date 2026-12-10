import AVFoundation
import Foundation
import InkMusic
import MediaPlayer
import UIKit

/// Bridges Apple Music's looping motion artwork (1:1 and 3:4 `.mp4` files cached by `MotionFileCache`)
/// into iOS 26+ `MPMediaItemAnimatedArtwork` for native, hardware-decoded Lock Screen animations.
final class SwiftLockArtwork: NSObject, LockArtworkDriver {
    static let shared = SwiftLockArtwork()

    func isSupported() -> Bool {
        #if compiler(>=6.2)
        if #available(iOS 26.0, *) {
            return !MPNowPlayingInfoCenter.supportedAnimatedArtworkKeys.isEmpty
        }
        #endif
        return false
    }

    func createEntries(
        squareArtworkId: String?,
        squareVideoUrl: String?,
        squarePreviewUrl: String?,
        tallArtworkId: String?,
        tallVideoUrl: String?,
        tallPreviewUrl: String?,
        fallbackImage: UIImage?
    ) -> [AnyHashable: Any] {
        #if compiler(>=6.2)
        guard #available(iOS 26.0, *) else { return [:] }
        let supportedKeys = Set(MPNowPlayingInfoCenter.supportedAnimatedArtworkKeys)
        var entries: [AnyHashable: Any] = [:]

        if supportedKeys.contains(MPNowPlayingInfoProperty1x1AnimatedArtwork),
           let id = squareArtworkId, !id.isEmpty,
           let url = squareVideoUrl, !url.isEmpty {
            entries[MPNowPlayingInfoProperty1x1AnimatedArtwork] = makeAnimatedArtwork(
                artworkId: id,
                videoUrl: url,
                previewUrl: squarePreviewUrl,
                fallbackImage: fallbackImage,
                targetAspectRatio: 1.0
            )
        }

        if supportedKeys.contains(MPNowPlayingInfoProperty3x4AnimatedArtwork),
           let id = tallArtworkId, !id.isEmpty,
           let url = tallVideoUrl, !url.isEmpty {
            entries[MPNowPlayingInfoProperty3x4AnimatedArtwork] = makeAnimatedArtwork(
                artworkId: id,
                videoUrl: url,
                previewUrl: tallPreviewUrl,
                fallbackImage: nil,
                targetAspectRatio: 3.0 / 4.0
            )
        }

        return entries
        #else
        return [:]
        #endif
    }

    #if compiler(>=6.2)
    @available(iOS 26.0, *)
    private func makeAnimatedArtwork(
        artworkId: String,
        videoUrl: String,
        previewUrl: String?,
        fallbackImage: UIImage?,
        targetAspectRatio: CGFloat
    ) -> MPMediaItemAnimatedArtwork {
        let readyFallback = fallbackImage.flatMap { Self.normalizedPreviewImage($0, targetAspectRatio: targetAspectRatio) }
        return MPMediaItemAnimatedArtwork(
            artworkID: artworkId,
            previewImageRequestHandler: { _, completion in
                let finish = OnceCompletion(completion)
                if let previewUrl, !previewUrl.isEmpty {
                    MotionFileCache.shared.fetchPreview(url: previewUrl) { image in
                        if let valid = image.flatMap({ Self.normalizedPreviewImage($0, targetAspectRatio: targetAspectRatio) }) {
                            finish.call(valid)
                        } else if let readyFallback {
                            finish.call(readyFallback)
                        } else {
                            Self.extractVideoPreviewFrame(
                                videoUrl: videoUrl,
                                targetAspectRatio: targetAspectRatio,
                                finish: finish
                            )
                        }
                    }
                    return
                }
                if let readyFallback {
                    finish.call(readyFallback)
                    return
                }
                Self.extractVideoPreviewFrame(
                    videoUrl: videoUrl,
                    targetAspectRatio: targetAspectRatio,
                    finish: finish
                )
            },
            videoAssetFileURLRequestHandler: { _, completion in
                let finish = OnceCompletion(completion)
                MotionFileCache.shared.fetchVideo(sourceUrl: videoUrl) { path in
                    guard let path, !path.isEmpty else {
                        finish.call(nil)
                        return
                    }
                    let fileURL = URL(fileURLWithPath: path)
                    Task {
                        let valid = await Self.matchesVideoAspectRatio(fileURL: fileURL, targetAspectRatio: targetAspectRatio)
                        finish.call(valid ? fileURL : nil)
                    }
                }
            }
        )
    }

    private static func normalizedPreviewImage(_ image: UIImage, targetAspectRatio: CGFloat) -> UIImage? {
        let size = image.size
        guard size.width > 0, size.height > 0 else { return nil }
        let ratio = size.width / size.height
        if abs(ratio - targetAspectRatio) <= 0.06 {
            return image
        }
        guard abs(targetAspectRatio - 1.0) < 0.01 else { return nil }
        let side = min(size.width, size.height)
        let origin = CGPoint(x: (side - size.width) / 2, y: (side - size.height) / 2)
        let format = UIGraphicsImageRendererFormat()
        format.scale = image.scale
        format.opaque = true
        return UIGraphicsImageRenderer(size: CGSize(width: side, height: side), format: format).image { _ in
            image.draw(at: origin)
        }
    }

    @available(iOS 26.0, *)
    private static func extractVideoPreviewFrame(
        videoUrl: String,
        targetAspectRatio: CGFloat,
        finish: OnceCompletion<UIImage?>
    ) {
        MotionFileCache.shared.fetchVideo(sourceUrl: videoUrl) { path in
            guard let path, !path.isEmpty else {
                finish.call(nil)
                return
            }
            let asset = AVURLAsset(url: URL(fileURLWithPath: path))
            Task {
                let generator = AVAssetImageGenerator(asset: asset)
                generator.appliesPreferredTrackTransform = true
                do {
                    let result = try await generator.image(at: .zero)
                    let image = UIImage(cgImage: result.image)
                    finish.call(Self.normalizedPreviewImage(image, targetAspectRatio: targetAspectRatio))
                } catch {
                    finish.call(nil)
                }
            }
        }
    }

    @available(iOS 26.0, *)
    private static func matchesVideoAspectRatio(fileURL: URL, targetAspectRatio: CGFloat) async -> Bool {
        guard FileManager.default.fileExists(atPath: fileURL.path) else { return false }
        let asset = AVURLAsset(url: fileURL)
        do {
            let tracks = try await asset.loadTracks(withMediaType: .video)
            guard let track = tracks.first else { return false }
            let naturalSize = try await track.load(.naturalSize)
            let transform = try await track.load(.preferredTransform)
            let oriented = naturalSize.applying(transform)
            let width = abs(oriented.width)
            let height = abs(oriented.height)
            guard width > 0, height > 0 else { return false }
            return abs((width / height) - targetAspectRatio) <= 0.06
        } catch {
            return false
        }
    }
    #endif
}

private final class OnceCompletion<Value>: @unchecked Sendable {
    private let lock = NSLock()
    private var completion: ((Value) -> Void)?

    init(_ completion: @escaping (Value) -> Void) {
        self.completion = completion
    }

    func call(_ value: Value) {
        lock.lock()
        let handler = completion
        completion = nil
        lock.unlock()
        handler?(value)
    }
}
