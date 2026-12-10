import AVFoundation
import CoreImage
import CoreVideo
import Foundation
import InkMusic
import MediaPlayer
import UIKit

/// Bridges Apple Music's looping motion artwork (and synthesized 3:4 cover motion fallback) into
/// iOS 26+ `MPMediaItemAnimatedArtwork` for native, hardware-decoded Lock Screen animations.
final class SwiftLockArtwork: NSObject, LockArtworkDriver {
    static let shared = SwiftLockArtwork()

    private static let renderLock = NSLock()
    private static let ciContext = CIContext(options: [.useSoftwareRenderer: false])

    func isSupported() -> Bool {
        #if compiler(>=6.2)
        if #available(iOS 26.0, *) {
            return !MPNowPlayingInfoCenter.supportedAnimatedArtworkKeys.isEmpty
        }
        #endif
        return false
    }

    func setPlaybackState(playing: Bool, stopped: Bool) {
        let state: MPNowPlayingPlaybackState = stopped ? .stopped : (playing ? .playing : .paused)
        if Thread.isMainThread {
            MPNowPlayingInfoCenter.default().playbackState = state
        } else {
            DispatchQueue.main.async {
                MPNowPlayingInfoCenter.default().playbackState = state
            }
        }
    }

    func createEntries(
        squareArtworkId: String?,
        squareVideoPath: String?,
        squarePreviewImage: UIImage?,
        tallArtworkId: String?,
        tallVideoPath: String?,
        tallPreviewImage: UIImage?,
        fallbackArtworkId: String?,
        fallbackImage: UIImage?
    ) -> [AnyHashable: Any] {
        #if compiler(>=6.2)
        guard #available(iOS 26.0, *) else { return [:] }
        let supportedKeys = Set(MPNowPlayingInfoCenter.supportedAnimatedArtworkKeys)
        guard !supportedKeys.isEmpty else { return [:] }

        var entries: [AnyHashable: Any] = [:]

        // 1:1 animated artwork (real Apple Music motion art when available)
        if supportedKeys.contains(MPNowPlayingInfoProperty1x1AnimatedArtwork),
           let id = squareArtworkId, !id.isEmpty,
           let path = squareVideoPath, !path.isEmpty {
            let srcURL = URL(fileURLWithPath: path)
            if let readyURL = Self.ensureCleanVideoSync(from: srcURL, cacheKey: "sq-\(id)", targetAspectRatio: 1.0) {
                let preview = Self.resolvePreviewSync(
                    preferred: squarePreviewImage,
                    fallback: fallbackImage,
                    videoURL: readyURL,
                    targetAspectRatio: 1.0
                )
                if let preview {
                    entries[MPNowPlayingInfoProperty1x1AnimatedArtwork] = Self.makeImmediateArtwork(
                        artworkId: "1x1-\(id)",
                        previewImage: preview,
                        videoFileURL: readyURL
                    )
                }
            }
        }

        // 3:4 full-screen Lock Screen animated artwork
        if supportedKeys.contains(MPNowPlayingInfoProperty3x4AnimatedArtwork) {
            if let id = tallArtworkId, !id.isEmpty,
               let path = tallVideoPath, !path.isEmpty {
                let srcURL = URL(fileURLWithPath: path)
                if let readyURL = Self.ensureCleanVideoSync(from: srcURL, cacheKey: "tall-\(id)", targetAspectRatio: 3.0 / 4.0) {
                    let preview = Self.resolvePreviewSync(
                        preferred: tallPreviewImage,
                        fallback: fallbackImage,
                        videoURL: readyURL,
                        targetAspectRatio: 3.0 / 4.0
                    )
                    if let preview {
                        entries[MPNowPlayingInfoProperty3x4AnimatedArtwork] = Self.makeImmediateArtwork(
                            artworkId: "3x4-\(id)",
                            previewImage: preview,
                            videoFileURL: readyURL
                        )
                    }
                }
            } else if let sqId = squareArtworkId, !sqId.isEmpty,
                      let sqPath = squareVideoPath, !sqPath.isEmpty {
                // Album only provides 1:1 motion art: compose a crisp 1080x1440 (3:4) loop around it.
                let srcURL = URL(fileURLWithPath: sqPath)
                if let readyURL = Self.ensureCleanVideoSync(from: srcURL, cacheKey: "sq3x4-\(sqId)", targetAspectRatio: 3.0 / 4.0) {
                    let preview = Self.resolvePreviewSync(
                        preferred: squarePreviewImage,
                        fallback: fallbackImage,
                        videoURL: readyURL,
                        targetAspectRatio: 3.0 / 4.0
                    )
                    if let preview {
                        entries[MPNowPlayingInfoProperty3x4AnimatedArtwork] = Self.makeImmediateArtwork(
                            artworkId: "sq3x4-\(sqId)",
                            previewImage: preview,
                            videoFileURL: readyURL
                        )
                    }
                }
            } else if let fbId = fallbackArtworkId, !fbId.isEmpty, let fbImg = fallbackImage {
                // Track has no Apple Music motion video: synthesize a smooth 3:4 breathing cover loop
                // so LOCK SCREEN ART expands cleanly on every track on iOS 26+.
                if let (readyURL, preview) = Self.ensureFallback3x4Sync(artworkId: fbId, image: fbImg) {
                    entries[MPNowPlayingInfoProperty3x4AnimatedArtwork] = Self.makeImmediateArtwork(
                        artworkId: "fb3x4-\(fbId)",
                        previewImage: preview,
                        videoFileURL: readyURL
                    )
                }
            }
        }

        return entries
        #else
        return [:]
        #endif
    }

    #if compiler(>=6.2)
    @available(iOS 26.0, *)
    private static func makeImmediateArtwork(
        artworkId: String,
        previewImage: UIImage,
        videoFileURL: URL
    ) -> MPMediaItemAnimatedArtwork {
        MPMediaItemAnimatedArtwork(
            artworkID: artworkId,
            previewImageRequestHandler: { _, completion in
                completion(previewImage)
            },
            videoAssetFileURLRequestHandler: { _, completion in
                let exists = FileManager.default.fileExists(atPath: videoFileURL.path)
                completion(exists ? videoFileURL : nil)
            }
        )
    }

    private static func resolvePreviewSync(
        preferred: UIImage?,
        fallback: UIImage?,
        videoURL: URL,
        targetAspectRatio: CGFloat
    ) -> UIImage? {
        if let preferred, let norm = normalizedPreviewImage(preferred, targetAspectRatio: targetAspectRatio) {
            return norm
        }
        if let frame0 = extractFrameZeroSync(videoURL: videoURL),
           let norm = normalizedPreviewImage(frame0, targetAspectRatio: targetAspectRatio) {
            return norm
        }
        if let fallback, let norm = normalizedPreviewImage(fallback, targetAspectRatio: targetAspectRatio) {
            return norm
        }
        return nil
    }

    private static func extractFrameZeroSync(videoURL: URL) -> UIImage? {
        let asset = AVURLAsset(url: videoURL)
        let gen = AVAssetImageGenerator(asset: asset)
        gen.appliesPreferredTrackTransform = true
        gen.requestedTimeToleranceBefore = .zero
        gen.requestedTimeToleranceAfter = CMTime(seconds: 0.2, preferredTimescale: 600)
        guard let cg = try? gen.copyCGImage(at: .zero, actualTime: nil) else { return nil }
        return UIImage(cgImage: cg)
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
        // 3:4 preview from 1:1 or 9:16 source (matches first frame of synthesized 3:4 video)
        let targetSize = CGSize(width: 900, height: 1200)
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        format.opaque = true
        return UIGraphicsImageRenderer(size: targetSize, format: format).image { ctx in
            UIColor.black.setFill()
            ctx.fill(CGRect(origin: .zero, size: targetSize))
            if ratio < 0.75 {
                let scaleFill = max(targetSize.width / size.width, targetSize.height / size.height)
                let fillSize = CGSize(width: size.width * scaleFill, height: size.height * scaleFill)
                let fillRect = CGRect(
                    x: (targetSize.width - fillSize.width) / 2,
                    y: (targetSize.height - fillSize.height) / 2,
                    width: fillSize.width,
                    height: fillSize.height
                )
                image.draw(in: fillRect)
            } else {
                if let blurredBg = blurredBackdropUIImage(image: image, targetSize: targetSize) {
                    blurredBg.draw(in: CGRect(origin: .zero, size: targetSize))
                } else {
                    let scaleFill = max(targetSize.width / size.width, targetSize.height / size.height)
                    let fillSize = CGSize(width: size.width * scaleFill, height: size.height * scaleFill)
                    image.draw(in: CGRect(
                        x: (targetSize.width - fillSize.width) / 2,
                        y: (targetSize.height - fillSize.height) / 2,
                        width: fillSize.width,
                        height: fillSize.height
                    ))
                    UIColor.black.withAlphaComponent(0.35).setFill()
                    ctx.fill(CGRect(origin: .zero, size: targetSize))
                }
                let fgSide: CGFloat = 800
                image.draw(in: CGRect(
                    x: (targetSize.width - fgSide) / 2,
                    y: (targetSize.height - fgSide) / 2,
                    width: fgSide,
                    height: fgSide
                ))
            }
        }
    }

    private static func blurredBackdropUIImage(image: UIImage, targetSize: CGSize) -> UIImage? {
        guard let cgSrc = image.cgImage else { return nil }
        let ciSrc = CIImage(cgImage: cgSrc)
        let ext = ciSrc.extent
        guard ext.width > 0, ext.height > 0 else { return nil }
        let canvasRect = CGRect(origin: .zero, size: targetSize)
        let bgScale = max(targetSize.width / ext.width, targetSize.height / ext.height)
        let bgScaled = ciSrc.transformed(by: CGAffineTransform(scaleX: bgScale, y: bgScale))
        let bgDx = (targetSize.width - bgScaled.extent.width) / 2 - bgScaled.extent.origin.x
        let bgDy = (targetSize.height - bgScaled.extent.height) / 2 - bgScaled.extent.origin.y
        let blurred = bgScaled
            .transformed(by: CGAffineTransform(translationX: bgDx, y: bgDy))
            .clampedToExtent()
            .applyingFilter("CIGaussianBlur", parameters: [kCIInputRadiusKey: 32.0])
            .cropped(to: canvasRect)
        let darkened = CIImage(color: CIColor(red: 0, green: 0, blue: 0, alpha: 0.30))
            .cropped(to: canvasRect)
            .composited(over: blurred)
        guard let outCg = ciContext.createCGImage(darkened, from: canvasRect) else { return nil }
        return UIImage(cgImage: outCg)
    }

    private static func lockCacheDir() -> URL {
        let caches = FileManager.default.urls(for: .cachesDirectory, in: .userDomainMask).first
            ?? FileManager.default.temporaryDirectory
        let dir = caches.appendingPathComponent("ink/motion-lock", isDirectory: true)
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        return dir
    }

    private static func isValidCachedFile(_ url: URL) -> Bool {
        guard FileManager.default.fileExists(atPath: url.path),
              let attrs = try? FileManager.default.attributesOfItem(atPath: url.path),
              let size = attrs[.size] as? NSNumber else {
            return false
        }
        return size.int64Value > 1024
    }

    /// Checks whether a local `.mp4` is already a clean non-fragmented H.264 file matching `targetAspectRatio`.
    private static func isDirectlyUsableVideo(_ fileURL: URL, targetAspectRatio: CGFloat) -> Bool {
        guard isValidCachedFile(fileURL) else { return false }
        // Fragmented MP4s (`moof` boxes from HLS segments) can be rejected by mediaremoted on Lock Screen;
        // inspect the header window quickly to force one-time clean H.264 re-encode when fragmented.
        if let fh = try? FileHandle(forReadingFrom: fileURL) {
            let head = (try? fh.read(upToCount: 65536)) ?? Data()
            try? fh.close()
            if head.range(of: Data("moof".utf8)) != nil {
                return false
            }
        }
        let asset = AVURLAsset(url: fileURL)
        guard let track = asset.tracks(withMediaType: .video).first else { return false }
        let oriented = track.naturalSize.applying(track.preferredTransform)
        let width = abs(oriented.width)
        let height = abs(oriented.height)
        guard width > 0, height > 0 else { return false }
        return abs((width / height) - targetAspectRatio) <= 0.06
    }

    private static func ensureCleanVideoSync(from sourceURL: URL, cacheKey: String, targetAspectRatio: CGFloat) -> URL? {
        if isDirectlyUsableVideo(sourceURL, targetAspectRatio: targetAspectRatio) {
            try? FileManager.default.setAttributes([.protectionKey: FileProtectionType.none], ofItemAtPath: sourceURL.path)
            return sourceURL
        }
        let dir = lockCacheDir()
        let safeKey = cacheKey.replacingOccurrences(of: "/", with: "_")
        let destURL = dir.appendingPathComponent("\(safeKey).mp4")
        if isValidCachedFile(destURL) {
            try? FileManager.default.setAttributes([.protectionKey: FileProtectionType.none], ofItemAtPath: destURL.path)
            return destURL
        }

        renderLock.lock()
        defer { renderLock.unlock() }
        if isValidCachedFile(destURL) {
            return destURL
        }
        let ok = renderNormalizedVideoSync(from: sourceURL, to: destURL, targetAspectRatio: targetAspectRatio)
        if ok {
            try? FileManager.default.setAttributes([.protectionKey: FileProtectionType.none], ofItemAtPath: destURL.path)
            pruneCache(dir: dir)
            return destURL
        }
        try? FileManager.default.removeItem(at: destURL)
        return nil
    }

    private static func renderNormalizedVideoSync(from sourceURL: URL, to destURL: URL, targetAspectRatio: CGFloat) -> Bool {
        let asset = AVURLAsset(url: sourceURL)
        guard let track = asset.tracks(withMediaType: .video).first else { return false }
        let outW = 1080
        let outH = abs(targetAspectRatio - 1.0) < 0.01 ? 1080 : 1440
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
        writer.shouldOptimizeForNetworkUse = true
        let writerInput = AVAssetWriterInput(
            mediaType: .video,
            outputSettings: [
                AVVideoCodecKey: AVVideoCodecType.h264,
                AVVideoWidthKey: outW,
                AVVideoHeightKey: outH,
                AVVideoCompressionPropertiesKey: [
                    AVVideoAverageBitRateKey: 8_000_000,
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
        let preferredTransform = track.preferredTransform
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

            var srcImage = CIImage(cvPixelBuffer: srcBuffer)
            if !preferredTransform.isIdentity {
                srcImage = srcImage.transformed(by: preferredTransform)
                srcImage = srcImage.transformed(by: CGAffineTransform(
                    translationX: -srcImage.extent.origin.x,
                    y: -srcImage.extent.origin.y
                ))
            }
            let srcExtent = srcImage.extent
            guard srcExtent.width > 0, srcExtent.height > 0 else { continue }
            let srcRatio = srcExtent.width / srcExtent.height

            let composed: CIImage
            if abs(targetAspectRatio - 1.0) < 0.01 || srcRatio < 0.78 {
                let scale = max(CGFloat(outW) / srcExtent.width, CGFloat(outH) / srcExtent.height)
                let scaled = srcImage.transformed(by: CGAffineTransform(scaleX: scale, y: scale))
                let dx = (CGFloat(outW) - scaled.extent.width) / 2 - scaled.extent.origin.x
                let dy = (CGFloat(outH) - scaled.extent.height) / 2 - scaled.extent.origin.y
                composed = scaled.transformed(by: CGAffineTransform(translationX: dx, y: dy)).cropped(to: canvasRect)
            } else {
                let bgScale = max(CGFloat(outW) / srcExtent.width, CGFloat(outH) / srcExtent.height)
                let bgScaled = srcImage.transformed(by: CGAffineTransform(scaleX: bgScale, y: bgScale))
                let bgDx = (CGFloat(outW) - bgScaled.extent.width) / 2 - bgScaled.extent.origin.x
                let bgDy = (CGFloat(outH) - bgScaled.extent.height) / 2 - bgScaled.extent.origin.y
                let blurred = bgScaled
                    .transformed(by: CGAffineTransform(translationX: bgDx, y: bgDy))
                    .clampedToExtent()
                    .applyingFilter("CIGaussianBlur", parameters: [kCIInputRadiusKey: 36.0])
                    .cropped(to: canvasRect)
                let darkened = CIImage(color: CIColor(red: 0, green: 0, blue: 0, alpha: 0.28))
                    .cropped(to: canvasRect)
                    .composited(over: blurred)

                let fgSide: CGFloat = 960
                let fgScale = min(fgSide / srcExtent.width, fgSide / srcExtent.height)
                let fgScaled = srcImage.transformed(by: CGAffineTransform(scaleX: fgScale, y: fgScale))
                let fgDx = (CGFloat(outW) - fgScaled.extent.width) / 2 - fgScaled.extent.origin.x
                let fgDy = (CGFloat(outH) - fgScaled.extent.height) / 2 - fgScaled.extent.origin.y
                composed = fgScaled
                    .transformed(by: CGAffineTransform(translationX: fgDx, y: fgDy))
                    .composited(over: darkened)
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

    private static func ensureFallback3x4Sync(artworkId: String, image: UIImage) -> (URL, UIImage)? {
        guard let preview = normalizedPreviewImage(image, targetAspectRatio: 3.0 / 4.0) else { return nil }
        let dir = lockCacheDir()
        let safeId = artworkId.replacingOccurrences(of: "/", with: "_")
        let destURL = dir.appendingPathComponent("fb3x4-\(safeId).mp4")
        if isValidCachedFile(destURL) {
            try? FileManager.default.setAttributes([.protectionKey: FileProtectionType.none], ofItemAtPath: destURL.path)
            return (destURL, preview)
        }

        renderLock.lock()
        defer { renderLock.unlock() }
        if isValidCachedFile(destURL) {
            return (destURL, preview)
        }
        let ok = renderFallback3x4Sync(image: image, to: destURL)
        if ok {
            try? FileManager.default.setAttributes([.protectionKey: FileProtectionType.none], ofItemAtPath: destURL.path)
            pruneCache(dir: dir)
            return (destURL, preview)
        }
        try? FileManager.default.removeItem(at: destURL)
        return nil
    }

    private static func renderFallback3x4Sync(image: UIImage, to destURL: URL) -> Bool {
        guard let cgImg = image.cgImage else { return false }
        let srcImage = CIImage(cgImage: cgImg)
        let ext = srcImage.extent
        guard ext.width > 0, ext.height > 0 else { return false }

        let outW = 900
        let outH = 1200
        let fps: Int32 = 24
        let totalFrames = 72 // 3.0s smooth seamless breathing loop
        let canvasRect = CGRect(x: 0, y: 0, width: outW, height: outH)
        let colorSpace = CGColorSpaceCreateDeviceRGB()

        let bgScale = max(CGFloat(outW) / ext.width, CGFloat(outH) / ext.height)
        let bgScaled = srcImage.transformed(by: CGAffineTransform(scaleX: bgScale, y: bgScale))
        let bgDx = (CGFloat(outW) - bgScaled.extent.width) / 2 - bgScaled.extent.origin.x
        let bgDy = (CGFloat(outH) - bgScaled.extent.height) / 2 - bgScaled.extent.origin.y
        let blurredBg = bgScaled
            .transformed(by: CGAffineTransform(translationX: bgDx, y: bgDy))
            .clampedToExtent()
            .applyingFilter("CIGaussianBlur", parameters: [kCIInputRadiusKey: 32.0])
            .cropped(to: canvasRect)
        let darkBg = CIImage(color: CIColor(red: 0, green: 0, blue: 0, alpha: 0.30))
            .cropped(to: canvasRect)
            .composited(over: blurredBg)

        let tmpURL = destURL.deletingPathExtension().appendingPathExtension("tmp.\(Int(Date().timeIntervalSince1970)).mp4")
        try? FileManager.default.removeItem(at: tmpURL)

        guard let writer = try? AVAssetWriter(outputURL: tmpURL, fileType: .mp4) else { return false }
        writer.shouldOptimizeForNetworkUse = true
        let writerInput = AVAssetWriterInput(
            mediaType: .video,
            outputSettings: [
                AVVideoCodecKey: AVVideoCodecType.h264,
                AVVideoWidthKey: outW,
                AVVideoHeightKey: outH,
                AVVideoCompressionPropertiesKey: [
                    AVVideoAverageBitRateKey: 4_500_000,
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
        guard writer.startWriting() else { return false }
        writer.startSession(atSourceTime: .zero)

        let baseSide: CGFloat = 800
        let zoomAmp: CGFloat = 0.032
        var wroteAny = false

        for frame in 0..<totalFrames {
            while !writerInput.isReadyForMoreMediaData && writer.status == .writing {
                Thread.sleep(forTimeInterval: 0.002)
            }
            guard writer.status == .writing, let pool = adaptor.pixelBufferPool else {
                writer.cancelWriting()
                try? FileManager.default.removeItem(at: tmpURL)
                return false
            }
            var outBufferOpt: CVPixelBuffer?
            CVPixelBufferPoolCreatePixelBuffer(nil, pool, &outBufferOpt)
            guard let outBuffer = outBufferOpt else { continue }

            let t = CGFloat(frame) / CGFloat(totalFrames)
            let zoom = 1.0 + zoomAmp * 0.5 * (1.0 - cos(2.0 * .pi * t))
            let fgSide = baseSide * zoom
            let fgScale = min(fgSide / ext.width, fgSide / ext.height)
            let fgScaled = srcImage.transformed(by: CGAffineTransform(scaleX: fgScale, y: fgScale))
            let fgDx = (CGFloat(outW) - fgScaled.extent.width) / 2 - fgScaled.extent.origin.x
            let fgDy = (CGFloat(outH) - fgScaled.extent.height) / 2 - fgScaled.extent.origin.y
            let composed = fgScaled
                .transformed(by: CGAffineTransform(translationX: fgDx, y: fgDy))
                .composited(over: darkBg)
                .cropped(to: canvasRect)

            ciContext.render(composed, to: outBuffer, bounds: canvasRect, colorSpace: colorSpace)
            let pts = CMTime(value: CMTimeValue(frame), timescale: fps)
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

    private static func pruneCache(dir: URL) {
        guard let urls = try? FileManager.default.contentsOfDirectory(
            at: dir,
            includingPropertiesForKeys: [.contentModificationDateKey],
            options: [.skipsHiddenFiles]
        ), urls.count > 48 else { return }
        let sorted = urls.sorted { a, b in
            let da = (try? a.resourceValues(forKeys: [.contentModificationDateKey]).contentModificationDate) ?? .distantPast
            let db = (try? b.resourceValues(forKeys: [.contentModificationDateKey]).contentModificationDate) ?? .distantPast
            return da > db
        }
        for old in sorted.dropFirst(48) {
            try? FileManager.default.removeItem(at: old)
        }
    }
    #endif
}
