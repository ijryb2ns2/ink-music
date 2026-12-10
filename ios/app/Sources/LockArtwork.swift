import AVFoundation
import CoreImage
import CoreVideo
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

        if supportedKeys.contains(MPNowPlayingInfoProperty3x4AnimatedArtwork) {
            if let id = tallArtworkId, !id.isEmpty,
               let url = tallVideoUrl, !url.isEmpty {
                entries[MPNowPlayingInfoProperty3x4AnimatedArtwork] = makeAnimatedArtwork(
                    artworkId: id,
                    videoUrl: url,
                    previewUrl: tallPreviewUrl,
                    fallbackImage: fallbackImage,
                    targetAspectRatio: 3.0 / 4.0
                )
            } else if let sqId = squareArtworkId, !sqId.isEmpty,
                      let sqUrl = squareVideoUrl, !sqUrl.isEmpty {
                // Album only has 1:1 Apple Music motion art: synthesize an exact 1080x1440 (3:4) loop
                // so full-screen Lock Screen still animates smoothly.
                entries[MPNowPlayingInfoProperty3x4AnimatedArtwork] = makeAnimatedArtwork(
                    artworkId: "\(sqId)-3x4",
                    videoUrl: sqUrl,
                    previewUrl: squarePreviewUrl,
                    fallbackImage: fallbackImage,
                    targetAspectRatio: 3.0 / 4.0
                )
            }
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
                        if let valid = await Self.matchesVideoAspectRatio(fileURL: fileURL, targetAspectRatio: targetAspectRatio) {
                            if valid {
                                finish.call(fileURL)
                            } else if targetAspectRatio < 0.9 {
                                let normalized = await Self.ensureTall3x4Video(from: fileURL, artworkId: artworkId)
                                finish.call(normalized)
                            } else {
                                finish.call(nil)
                            }
                        } else {
                            finish.call(nil)
                        }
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
        if abs(targetAspectRatio - 1.0) < 0.01 {
            let side = min(size.width, size.height)
            let origin = CGPoint(x: (side - size.width) / 2, y: (side - size.height) / 2)
            let format = UIGraphicsImageRendererFormat()
            format.scale = image.scale
            format.opaque = true
            return UIGraphicsImageRenderer(size: CGSize(width: side, height: side), format: format).image { _ in
                image.draw(at: origin)
            }
        }
        // 3:4 preview from 1:1 or 9:16 source
        let targetSize = CGSize(width: 1080, height: 1440)
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        format.opaque = true
        return UIGraphicsImageRenderer(size: targetSize, format: format).image { ctx in
            UIColor.black.setFill()
            ctx.fill(CGRect(origin: .zero, size: targetSize))
            let scaleFill = max(targetSize.width / size.width, targetSize.height / size.height)
            let fillSize = CGSize(width: size.width * scaleFill, height: size.height * scaleFill)
            let fillRect = CGRect(
                x: (targetSize.width - fillSize.width) / 2,
                y: (targetSize.height - fillSize.height) / 2,
                width: fillSize.width,
                height: fillSize.height
            )
            image.draw(in: fillRect)
            if ratio > 0.85 {
                UIColor.black.withAlphaComponent(0.35).setFill()
                ctx.fill(CGRect(origin: .zero, size: targetSize))
                let fgSide: CGFloat = 960
                let fgRect = CGRect(
                    x: (targetSize.width - fgSide) / 2,
                    y: (targetSize.height - fgSide) / 2,
                    width: fgSide,
                    height: fgSide
                )
                image.draw(in: fgRect)
            }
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
    private static func matchesVideoAspectRatio(fileURL: URL, targetAspectRatio: CGFloat) async -> Bool? {
        guard FileManager.default.fileExists(atPath: fileURL.path) else { return nil }
        let asset = AVURLAsset(url: fileURL)
        do {
            let tracks = try await asset.loadTracks(withMediaType: .video)
            guard let track = tracks.first else { return nil }
            let naturalSize = try await track.load(.naturalSize)
            let transform = try await track.load(.preferredTransform)
            let oriented = naturalSize.applying(transform)
            let width = abs(oriented.width)
            let height = abs(oriented.height)
            guard width > 0, height > 0 else { return nil }
            return abs((width / height) - targetAspectRatio) <= 0.06
        } catch {
            return nil
        }
    }

    private static let tallRenderLock = NSLock()
    private static let ciContext = CIContext(options: [.useSoftwareRenderer: false])

    @available(iOS 26.0, *)
    private static func ensureTall3x4Video(from sourceURL: URL, artworkId: String) async -> URL? {
        let caches = FileManager.default.urls(for: .cachesDirectory, in: .userDomainMask).first
            ?? FileManager.default.temporaryDirectory
        let dir = caches.appendingPathComponent("ink/motion-3x4", isDirectory: true)
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        let safeId = artworkId.replacingOccurrences(of: "/", with: "_")
        let destURL = dir.appendingPathComponent("\(safeId).mp4")
        if FileManager.default.fileExists(atPath: destURL.path),
           let attrs = try? FileManager.default.attributesOfItem(atPath: destURL.path),
           let size = attrs[.size] as? NSNumber, size.int64Value > 1024 {
            return destURL
        }

        return await withCheckedContinuation { cont in
            DispatchQueue.global(qos: .userInitiated).async {
                tallRenderLock.lock()
                defer { tallRenderLock.unlock() }
                if FileManager.default.fileExists(atPath: destURL.path),
                   let attrs = try? FileManager.default.attributesOfItem(atPath: destURL.path),
                   let size = attrs[.size] as? NSNumber, size.int64Value > 1024 {
                    cont.resume(returning: destURL)
                    return
                }
                let ok = renderTall3x4VideoSync(from: sourceURL, to: destURL)
                if ok {
                    pruneTallCache(dir: dir)
                    cont.resume(returning: destURL)
                } else {
                    try? FileManager.default.removeItem(at: destURL)
                    cont.resume(returning: nil)
                }
            }
        }
    }

    private static func renderTall3x4VideoSync(from sourceURL: URL, to destURL: URL) -> Bool {
        let asset = AVURLAsset(url: sourceURL)
        guard let track = asset.tracks(withMediaType: .video).first else { return false }
        let outW = 1080
        let outH = 1440
        let tmpURL = destURL.deletingPathExtension().appendingPathExtension("tmp.\(Int(Date().timeIntervalSince1970)).mp4")
        try? FileManager.default.removeItem(at: tmpURL)

        guard let reader = try? AVAssetReader(asset: asset) else { return false }
        let readerOutput = AVAssetReaderTrackOutput(
            track: track,
            outputSettings: [kCVPixelBufferPixelFormatTypeKey as String: kCVPixelFormatType_32BGRA]
        )
        readerOutput.alwaysCopiesSampleData = false
        guard reader.canAdd(readerOutput) else { return false }
        reader.add(readerOutput)

        guard let writer = try? AVAssetWriter(outputURL: tmpURL, fileType: .mp4) else { return false }
        let writerInput = AVAssetWriterInput(
            mediaType: .video,
            outputSettings: [
                AVVideoCodecKey: AVVideoCodecType.h264,
                AVVideoWidthKey: outW,
                AVVideoHeightKey: outH,
                AVVideoCompressionPropertiesKey: [
                    AVVideoAverageBitRateKey: 10_000_000,
                    AVVideoProfileLevelKey: AVVideoProfileLevelH264HighAutoLevel,
                ],
            ]
        )
        writerInput.expectsMediaDataInRealTime = false
        let adaptor = AVAssetWriterInputPixelBufferAdaptor(
            assetWriterInput: writerInput,
            sourcePixelBufferAttributes: [
                kCVPixelBufferPixelFormatTypeKey as String: kCVPixelFormatType_32BGRA,
                kCVPixelBufferWidthKey as String: outW,
                kCVPixelBufferHeightKey as String: outH,
            ]
        )
        guard writer.canAdd(writerInput) else { return false }
        writer.add(writerInput)

        guard reader.startReading(), writer.startWriting() else { return false }
        writer.startSession(atSourceTime: .zero)

        let canvasRect = CGRect(x: 0, y: 0, width: outW, height: outH)
        let colorSpace = CGColorSpaceCreateDeviceRGB()
        var wroteAny = false

        while reader.status == .reading {
            guard let sample = readerOutput.copyNextSampleBuffer() else { break }
            guard let srcBuffer = CMSampleBufferGetImageBuffer(sample) else { continue }
            let pts = CMSampleBufferGetPresentationTimeStamp(sample)

            while !writerInput.isReadyForMoreMediaData && writer.status == .writing {
                Thread.sleep(forTimeInterval: 0.002)
            }
            guard writer.status == .writing, let pool = adaptor.pixelBufferPool else {
                reader.cancelReading()
                writer.cancelWriting()
                try? FileManager.default.removeItem(at: tmpURL)
                return false
            }

            var outBufferOpt: CVPixelBuffer?
            CVPixelBufferPoolCreatePixelBuffer(nil, pool, &outBufferOpt)
            guard let outBuffer = outBufferOpt else { continue }

            let srcImage = CIImage(cvPixelBuffer: srcBuffer)
            let srcExtent = srcImage.extent
            guard srcExtent.width > 0, srcExtent.height > 0 else { continue }
            let srcRatio = srcExtent.width / srcExtent.height

            let composed: CIImage
            if srcRatio < 0.75 {
                // Tall source (e.g. 9:16): clean aspectFill center-crop to 3:4 at full sharpness.
                let scale = max(CGFloat(outW) / srcExtent.width, CGFloat(outH) / srcExtent.height)
                let scaled = srcImage.transformed(by: CGAffineTransform(scaleX: scale, y: scale))
                let dx = (CGFloat(outW) - scaled.extent.width) / 2 - scaled.extent.origin.x
                let dy = (CGFloat(outH) - scaled.extent.height) / 2 - scaled.extent.origin.y
                composed = scaled.transformed(by: CGAffineTransform(translationX: dx, y: dy)).cropped(to: canvasRect)
            } else {
                // Square/wider source: blurred zoomed backdrop + crisp centered 960x960 foreground.
                let bgScale = max(CGFloat(outW) / srcExtent.width, CGFloat(outH) / srcExtent.height)
                let bgScaled = srcImage.transformed(by: CGAffineTransform(scaleX: bgScale, y: bgScale))
                let bgDx = (CGFloat(outW) - bgScaled.extent.width) / 2 - bgScaled.extent.origin.x
                let bgDy = (CGFloat(outH) - bgScaled.extent.height) / 2 - bgScaled.extent.origin.y
                let bgCentered = bgScaled.transformed(by: CGAffineTransform(translationX: bgDx, y: bgDy))
                let blurred = bgCentered
                    .clampedToExtent()
                    .applyingFilter("CIGaussianBlur", parameters: [kCIInputRadiusKey: 36.0])
                    .cropped(to: canvasRect)
                let darkened = CIImage(color: CIColor(red: 0, green: 0, blue: 0, alpha: 0.28))
                    .cropped(to: canvasRect)
                    .composited(over: blurred)

                let fgMaxW: CGFloat = 980
                let fgMaxH: CGFloat = 980
                let fgScale = min(fgMaxW / srcExtent.width, fgMaxH / srcExtent.height)
                let fgScaled = srcImage.transformed(by: CGAffineTransform(scaleX: fgScale, y: fgScale))
                let fgDx = (CGFloat(outW) - fgScaled.extent.width) / 2 - fgScaled.extent.origin.x
                let fgDy = (CGFloat(outH) - fgScaled.extent.height) / 2 - fgScaled.extent.origin.y
                let fgCentered = fgScaled.transformed(by: CGAffineTransform(translationX: fgDx, y: fgDy))
                composed = fgCentered.composited(over: darkened)
            }

            ciContext.render(composed, to: outBuffer, bounds: canvasRect, colorSpace: colorSpace)
            if adaptor.append(outBuffer, withPresentationTime: pts) {
                wroteAny = true
            }
        }

        writerInput.markAsFinished()
        let group = DispatchGroup()
        group.enter()
        writer.finishWriting { group.leave() }
        group.wait()

        guard wroteAny, writer.status == .completed else {
            try? FileManager.default.removeItem(at: tmpURL)
            return false
        }
        try? FileManager.default.removeItem(at: destURL)
        do {
            try FileManager.default.moveItem(at: tmpURL, to: destURL)
            return true
        } catch {
            try? FileManager.default.removeItem(at: tmpURL)
            return false
        }
    }

    private static func pruneTallCache(dir: URL) {
        guard let urls = try? FileManager.default.contentsOfDirectory(
            at: dir,
            includingPropertiesForKeys: [.contentModificationDateKey],
            options: [.skipsHiddenFiles]
        ), urls.count > 24 else { return }
        let sorted = urls.sorted { a, b in
            let da = (try? a.resourceValues(forKeys: [.contentModificationDateKey]).contentModificationDate) ?? .distantPast
            let db = (try? b.resourceValues(forKeys: [.contentModificationDateKey]).contentModificationDate) ?? .distantPast
            return da > db
        }
        for old in sorted.dropFirst(24) {
            try? FileManager.default.removeItem(at: old)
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
