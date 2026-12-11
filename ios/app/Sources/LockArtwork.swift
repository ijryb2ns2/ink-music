import AVFoundation
import CoreImage
import CoreVideo
import Foundation
import InkMusic
import MediaPlayer
import UIKit

/// Owns iOS Now Playing metadata + iOS 26+ `MPMediaItemAnimatedArtwork` publishing directly in Swift so
/// `MPNowPlayingInfoCenter.default().nowPlayingInfo` carries clean native keys, sRGB artwork, and file-signed
/// animated entries without Kotlin/ObjC dictionary bridging overhead.
final class SwiftLockArtwork: NSObject, LockArtworkDriver {
    static let shared = SwiftLockArtwork()

    private static let stateLock = NSLock()
    private static let renderLock = NSLock()
    private static let ciContext = CIContext(options: [.useSoftwareRenderer: false])

    private var cachedCoverKey: String?
    private var cachedMediaArtwork: MPMediaItemArtwork?
    private var cachedAnimToken: String?
    private var cachedAnimEntries: [String: Any] = [:]

    func isSupported() -> Bool {
        #if compiler(>=6.2)
        if #available(iOS 26.0, *) {
            return !MPNowPlayingInfoCenter.supportedAnimatedArtworkKeys.isEmpty
        }
        #endif
        return false
    }

    func supportsSlot(tall: Bool) -> Bool {
        #if compiler(>=6.2)
        if #available(iOS 26.0, *) {
            let key = tall ? MPNowPlayingInfoProperty3x4AnimatedArtwork : MPNowPlayingInfoProperty1x1AnimatedArtwork
            return MPNowPlayingInfoCenter.supportedAnimatedArtworkKeys.contains(key)
        }
        #endif
        return false
    }

    func clearNowPlaying() {
        Self.stateLock.lock()
        cachedAnimToken = nil
        cachedAnimEntries = [:]
        Self.stateLock.unlock()

        let apply = {
            MPNowPlayingInfoCenter.default().nowPlayingInfo = nil
            MPNowPlayingInfoCenter.default().playbackState = .stopped
        }
        if Thread.isMainThread { apply() } else { DispatchQueue.main.async(execute: apply) }
    }

    func publishNowPlaying(
        title: String,
        artist: String,
        album: String,
        isLive: Bool,
        durationSec: Double,
        elapsedSec: Double,
        rate: Double,
        playing: Bool,
        queueIndex: Int32,
        queueCount: Int32,
        coverKey: String?,
        coverImage: UIImage?,
        animToken: String?
    ) {
        var info: [String: Any] = [
            MPMediaItemPropertyTitle: title,
            MPNowPlayingInfoPropertyMediaType: MPNowPlayingInfoMediaType.audio.rawValue,
            MPNowPlayingInfoPropertyDefaultPlaybackRate: 1.0,
            MPNowPlayingInfoPropertyIsLiveStream: isLive,
        ]
        if !artist.isEmpty { info[MPMediaItemPropertyArtist] = artist }
        if !album.isEmpty { info[MPMediaItemPropertyAlbumTitle] = album }
        if !isLive {
            info[MPNowPlayingInfoPropertyElapsedPlaybackTime] = elapsedSec
            info[MPNowPlayingInfoPropertyPlaybackRate] = rate
            if queueCount > 0 {
                info[MPNowPlayingInfoPropertyPlaybackQueueIndex] = Int(queueIndex)
                info[MPNowPlayingInfoPropertyPlaybackQueueCount] = Int(queueCount)
            }
            if durationSec > 0 {
                info[MPMediaItemPropertyPlaybackDuration] = durationSec
            }
        }

        Self.stateLock.lock()
        if let coverKey, !coverKey.isEmpty, let coverImage {
            if cachedCoverKey != coverKey || cachedMediaArtwork == nil {
                cachedCoverKey = coverKey
                cachedMediaArtwork = Self.makeMediaArtwork(image: coverImage)
            }
            if let art = cachedMediaArtwork {
                info[MPMediaItemPropertyArtwork] = art
            }
        }
        if let animToken, !animToken.isEmpty, animToken == cachedAnimToken {
            for (k, v) in cachedAnimEntries {
                info[k] = v
            }
        }
        Self.stateLock.unlock()

        let playbackState: MPNowPlayingPlaybackState = playing ? .playing : .paused
        let apply = {
            MPNowPlayingInfoCenter.default().nowPlayingInfo = info
            MPNowPlayingInfoCenter.default().playbackState = playbackState
        }
        if Thread.isMainThread { apply() } else { DispatchQueue.main.async(execute: apply) }
    }

    func prepareAnimatedEntries(
        animToken: String,
        squareArtworkId: String?,
        squareVideoPath: String?,
        squarePreviewImage: UIImage?,
        tallArtworkId: String?,
        tallVideoPath: String?,
        tallPreviewImage: UIImage?,
        fallbackArtworkId: String?,
        fallbackImage: UIImage?
    ) -> Bool {
        #if compiler(>=6.2)
        guard #available(iOS 26.0, *) else { return false }
        let supportedKeys = Set(MPNowPlayingInfoCenter.supportedAnimatedArtworkKeys)
        guard !supportedKeys.isEmpty else { return false }

        var entries: [String: Any] = [:]

        // 1:1 animated artwork (used on iPad Landscape Lock Screen & square slots)
        if supportedKeys.contains(MPNowPlayingInfoProperty1x1AnimatedArtwork) {
            if let id = squareArtworkId, !id.isEmpty,
               let path = squareVideoPath, !path.isEmpty {
                let srcURL = URL(fileURLWithPath: path)
                if let readyURL = Self.resolveSlotVideo(from: srcURL, cacheKey: "v5-1x1-\(id)", targetAspectRatio: 1.0),
                   let preview = Self.resolvePreviewSync(preferred: squarePreviewImage, fallback: fallbackImage, videoURL: readyURL, targetAspectRatio: 1.0) {
                    let sig = Self.fileSignature(readyURL)
                    entries[MPNowPlayingInfoProperty1x1AnimatedArtwork] = Self.makeAnimatedArtwork(
                        artworkId: "v5-1x1-\(id)-\(sig)",
                        preview: preview,
                        videoFileURL: readyURL
                    )
                }
            }
            if entries[MPNowPlayingInfoProperty1x1AnimatedArtwork] == nil,
               let tlId = tallArtworkId, !tlId.isEmpty,
               let tlPath = tallVideoPath, !tlPath.isEmpty {
                let srcURL = URL(fileURLWithPath: tlPath)
                if let readyURL = Self.resolveSlotVideo(from: srcURL, cacheKey: "v5-tl1x1-\(tlId)", targetAspectRatio: 1.0),
                   let preview = Self.resolvePreviewSync(preferred: tallPreviewImage, fallback: fallbackImage, videoURL: readyURL, targetAspectRatio: 1.0) {
                    let sig = Self.fileSignature(readyURL)
                    entries[MPNowPlayingInfoProperty1x1AnimatedArtwork] = Self.makeAnimatedArtwork(
                        artworkId: "v5-tl1x1-\(tlId)-\(sig)",
                        preview: preview,
                        videoFileURL: readyURL
                    )
                }
            }
            if entries[MPNowPlayingInfoProperty1x1AnimatedArtwork] == nil,
               let fbId = fallbackArtworkId, !fbId.isEmpty,
               let fbImg = fallbackImage,
               let (readyURL, preview) = Self.ensureFallbackSync(artworkId: fbId, image: fbImg, targetAspectRatio: 1.0) {
                let sig = Self.fileSignature(readyURL)
                entries[MPNowPlayingInfoProperty1x1AnimatedArtwork] = Self.makeAnimatedArtwork(
                    artworkId: "v5-fb1x1-\(fbId)-\(sig)",
                    preview: preview,
                    videoFileURL: readyURL
                )
            }
        }

        // 3:4 full-screen Lock Screen animated artwork (iPhone & iPad Portrait)
        if supportedKeys.contains(MPNowPlayingInfoProperty3x4AnimatedArtwork) {
            if let id = tallArtworkId, !id.isEmpty,
               let path = tallVideoPath, !path.isEmpty {
                let srcURL = URL(fileURLWithPath: path)
                if let readyURL = Self.resolveSlotVideo(from: srcURL, cacheKey: "v5-3x4-\(id)", targetAspectRatio: 3.0 / 4.0),
                   let preview = Self.resolvePreviewSync(preferred: tallPreviewImage, fallback: fallbackImage, videoURL: readyURL, targetAspectRatio: 3.0 / 4.0) {
                    let sig = Self.fileSignature(readyURL)
                    entries[MPNowPlayingInfoProperty3x4AnimatedArtwork] = Self.makeAnimatedArtwork(
                        artworkId: "v5-3x4-\(id)-\(sig)",
                        preview: preview,
                        videoFileURL: readyURL
                    )
                }
            }
            if entries[MPNowPlayingInfoProperty3x4AnimatedArtwork] == nil,
               let sqId = squareArtworkId, !sqId.isEmpty,
               let sqPath = squareVideoPath, !sqPath.isEmpty {
                let srcURL = URL(fileURLWithPath: sqPath)
                if let readyURL = Self.resolveSlotVideo(from: srcURL, cacheKey: "v5-sq3x4-\(sqId)", targetAspectRatio: 3.0 / 4.0),
                   let preview = Self.resolvePreviewSync(preferred: squarePreviewImage, fallback: fallbackImage, videoURL: readyURL, targetAspectRatio: 3.0 / 4.0) {
                    let sig = Self.fileSignature(readyURL)
                    entries[MPNowPlayingInfoProperty3x4AnimatedArtwork] = Self.makeAnimatedArtwork(
                        artworkId: "v5-sq3x4-\(sqId)-\(sig)",
                        preview: preview,
                        videoFileURL: readyURL
                    )
                }
            }
            if entries[MPNowPlayingInfoProperty3x4AnimatedArtwork] == nil,
               let fbId = fallbackArtworkId, !fbId.isEmpty,
               let fbImg = fallbackImage,
               let (readyURL, preview) = Self.ensureFallbackSync(artworkId: fbId, image: fbImg, targetAspectRatio: 3.0 / 4.0) {
                let sig = Self.fileSignature(readyURL)
                entries[MPNowPlayingInfoProperty3x4AnimatedArtwork] = Self.makeAnimatedArtwork(
                    artworkId: "v5-fb3x4-\(fbId)-\(sig)",
                    preview: preview,
                    videoFileURL: readyURL
                )
            }
        }

        Self.stateLock.lock()
        cachedAnimToken = animToken
        cachedAnimEntries = entries
        Self.stateLock.unlock()
        return !entries.isEmpty
        #else
        return false
        #endif
    }

    // MARK: - MediaPlayer Artwork Construction

    /// 8-bit sRGB bitmap at scale 1 so CarPlay and Lock Screen XPC transfer never drops wide-gamut covers.
    private static func standardBitmap(_ image: UIImage, targetSize: CGSize) -> UIImage {
        let w = max(1, targetSize.width.rounded())
        let h = max(1, targetSize.height.rounded())
        let size = CGSize(width: w, height: h)
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1.0
        format.opaque = true
        format.preferredRange = .standard
        return UIGraphicsImageRenderer(size: size, format: format).image { ctx in
            ctx.cgContext.interpolationQuality = .high
            UIColor.black.setFill()
            UIRectFill(CGRect(origin: .zero, size: size))
            let iw = max(1, image.size.width)
            let ih = max(1, image.size.height)
            let scale = max(size.width / iw, size.height / ih)
            let dw = iw * scale
            let dh = ih * scale
            image.draw(in: CGRect(x: (size.width - dw) / 2.0, y: (size.height - dh) / 2.0, width: dw, height: dh))
        }
    }

    private static func makeMediaArtwork(image: UIImage) -> MPMediaItemArtwork {
        let pxW = (image.size.width * image.scale).rounded()
        let pxH = (image.size.height * image.scale).rounded()
        let source = standardBitmap(image, targetSize: CGSize(width: min(1400, max(600, pxW)), height: min(1400, max(600, pxH))))
        return MPMediaItemArtwork(boundsSize: source.size) { requestedSize in
            guard requestedSize.width > 0, requestedSize.height > 0,
                  requestedSize.width < source.size.width || requestedSize.height < source.size.height else {
                return source
            }
            return standardBitmap(source, targetSize: requestedSize)
        }
    }

    #if compiler(>=6.2)
    @available(iOS 26.0, *)
    private static func makeAnimatedArtwork(
        artworkId: String,
        preview: UIImage,
        videoFileURL: URL
    ) -> MPMediaItemAnimatedArtwork {
        MPMediaItemAnimatedArtwork(
            artworkID: artworkId,
            previewImageRequestHandler: { requestedSize in
                if requestedSize.width > 0, requestedSize.height > 0 {
                    return standardBitmap(preview, targetSize: requestedSize)
                }
                return preview
            },
            videoAssetFileURLRequestHandler: { _ in
                FileManager.default.fileExists(atPath: videoFileURL.path) ? videoFileURL : nil
            }
        )
    }

    private static func fileSignature(_ url: URL) -> String {
        let attrs = try? FileManager.default.attributesOfItem(atPath: url.path)
        let size = (attrs?[.size] as? NSNumber)?.int64Value ?? 0
        let mtime = Int((attrs?[.modificationDate] as? Date)?.timeIntervalSince1970 ?? 0)
        return "\(size)-\(mtime)"
    }

    private static func resolvePreviewSync(
        preferred: UIImage?,
        fallback: UIImage?,
        videoURL: URL,
        targetAspectRatio: CGFloat
    ) -> UIImage? {
        if let frame0 = extractFrameZeroSync(videoURL: videoURL),
           let norm = normalizedPreviewImage(frame0, targetAspectRatio: targetAspectRatio) {
            return norm
        }
        if let preferred, let norm = normalizedPreviewImage(preferred, targetAspectRatio: targetAspectRatio) {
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
        gen.maximumSize = CGSize(width: 1600, height: 1600)
        gen.requestedTimeToleranceBefore = .zero
        gen.requestedTimeToleranceAfter = CMTime(seconds: 0.2, preferredTimescale: 600)
        guard let cg = try? gen.copyCGImage(at: .zero, actualTime: nil) else { return nil }
        return UIImage(cgImage: cg)
    }

    private static func normalizedPreviewImage(_ image: UIImage, targetAspectRatio: CGFloat) -> UIImage? {
        let size = image.size
        guard size.width > 0, size.height > 0 else { return nil }
        let ratio = size.width / size.height
        if abs(ratio - targetAspectRatio) <= 0.03 {
            let w: CGFloat = 1080.0
            let h: CGFloat = abs(targetAspectRatio - 1.0) < 0.01 ? 1080.0 : 1440.0
            return standardBitmap(image, targetSize: CGSize(width: w, height: h))
        }
        if abs(targetAspectRatio - 1.0) < 0.01 {
            return standardBitmap(image, targetSize: CGSize(width: 1080, height: 1080))
        }
        let targetSize = CGSize(width: 1080, height: 1440)
        if ratio < 0.78 {
            return standardBitmap(image, targetSize: targetSize)
        }
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1.0
        format.opaque = true
        format.preferredRange = .standard
        return UIGraphicsImageRenderer(size: targetSize, format: format).image { ctx in
            ctx.cgContext.interpolationQuality = .high
            UIColor.black.setFill()
            ctx.fill(CGRect(origin: .zero, size: targetSize))
            if let blurredBg = blurredBackdropUIImage(image: image, targetSize: targetSize) {
                blurredBg.draw(in: CGRect(origin: .zero, size: targetSize))
            }
            let fgSide: CGFloat = 960
            image.draw(in: CGRect(
                x: (targetSize.width - fgSide) / 2,
                y: (targetSize.height - fgSide) / 2,
                width: fgSide,
                height: fgSide
            ))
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

    // MARK: - Video Resolution & Normalization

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

    private static func resolveSlotVideo(from sourceURL: URL, cacheKey: String, targetAspectRatio: CGFloat) -> URL? {
        guard isValidCachedFile(sourceURL) else { return nil }
        let asset = AVURLAsset(url: sourceURL)
        guard asset.isPlayable, let track = asset.tracks(withMediaType: .video).first else { return nil }
        let oriented = track.naturalSize.applying(track.preferredTransform)
        let width = abs(oriented.width)
        let height = abs(oriented.height)
        guard width >= 2, height >= 2 else { return nil }

        // Matches Orfeo's proven Lock Screen behavior: if the downloaded Apple Music clip already matches
        // the slot's aspect ratio within 3%, pass it straight through with zero re-encoding delay.
        if abs((width / height) - targetAspectRatio) <= 0.03 {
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
        let preferredTransform = track.preferredTransform
        var firstPts: CMTime?
        var lastWrittenPts: CMTime?
        var wroteAny = false

        while reader.status == .reading {
            var shouldStop = false
            autoreleasepool {
                guard let sample = readerOutput.copyNextSampleBuffer() else {
                    shouldStop = true
                    return
                }
                guard let srcBuffer = CMSampleBufferGetImageBuffer(sample) else { return }
                let rawPts = CMSampleBufferGetPresentationTimeStamp(sample)
                guard rawPts.isValid else { return }
                if firstPts == nil { firstPts = rawPts }
                var outPts = CMTimeSubtract(rawPts, firstPts!)
                if outPts < .zero { outPts = .zero }
                if let prev = lastWrittenPts, outPts <= prev { return }

                while !writerInput.isReadyForMoreMediaData && writer.status == .writing {
                    Thread.sleep(forTimeInterval: 0.002)
                }
                guard writer.status == .writing, let pool = adaptor.pixelBufferPool else {
                    reader.cancelReading()
                    writer.cancelWriting()
                    try? FileManager.default.removeItem(at: tmpURL)
                    shouldStop = true
                    wroteAny = false
                    return
                }

                var outBufferOpt: CVPixelBuffer?
                CVPixelBufferPoolCreatePixelBuffer(nil, pool, &outBufferOpt)
                guard let outBuffer = outBufferOpt else { return }

                var srcImage = CIImage(cvPixelBuffer: srcBuffer)
                if !preferredTransform.isIdentity {
                    srcImage = srcImage.transformed(by: preferredTransform)
                    srcImage = srcImage.transformed(by: CGAffineTransform(
                        translationX: -srcImage.extent.origin.x,
                        y: -srcImage.extent.origin.y
                    ))
                }
                let srcExtent = srcImage.extent
                guard srcExtent.width > 0, srcExtent.height > 0 else { return }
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
                if adaptor.append(outBuffer, withPresentationTime: outPts) {
                    lastWrittenPts = outPts
                    wroteAny = true
                }
            }
            if shouldStop { break }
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

    private static func ensureFallbackSync(artworkId: String, image: UIImage, targetAspectRatio: CGFloat) -> (URL, UIImage)? {
        let isSquare = abs(targetAspectRatio - 1.0) < 0.01
        guard let preview = normalizedPreviewImage(image, targetAspectRatio: targetAspectRatio) else { return nil }
        let dir = lockCacheDir()
        let safeId = artworkId.replacingOccurrences(of: "/", with: "_")
        let tag = isSquare ? "fb1x1" : "fb3x4"
        let destURL = dir.appendingPathComponent("v5-\(tag)-\(safeId).mp4")
        if isValidCachedFile(destURL) {
            try? FileManager.default.setAttributes([.protectionKey: FileProtectionType.none], ofItemAtPath: destURL.path)
            return (destURL, preview)
        }

        renderLock.lock()
        defer { renderLock.unlock() }
        if isValidCachedFile(destURL) {
            return (destURL, preview)
        }
        let ok = renderFallbackSync(image: image, to: destURL, isSquare: isSquare)
        if ok {
            try? FileManager.default.setAttributes([.protectionKey: FileProtectionType.none], ofItemAtPath: destURL.path)
            pruneCache(dir: dir)
            return (destURL, preview)
        }
        try? FileManager.default.removeItem(at: destURL)
        return nil
    }

    private static func renderFallbackSync(image: UIImage, to destURL: URL, isSquare: Bool) -> Bool {
        let stdImg = standardBitmap(image, targetSize: CGSize(width: 1080, height: 1080))
        guard let cgImg = stdImg.cgImage else { return false }
        let srcImage = CIImage(cgImage: cgImg)
        let ext = srcImage.extent
        guard ext.width > 0, ext.height > 0 else { return false }

        let outW = 1080
        let outH = isSquare ? 1080 : 1440
        let fps: Int32 = 24
        let totalFrames = 72
        let canvasRect = CGRect(x: 0, y: 0, width: outW, height: outH)
        let colorSpace = CGColorSpaceCreateDeviceRGB()

        let darkBg: CIImage?
        if isSquare {
            darkBg = nil
        } else {
            let bgScale = max(CGFloat(outW) / ext.width, CGFloat(outH) / ext.height)
            let bgScaled = srcImage.transformed(by: CGAffineTransform(scaleX: bgScale, y: bgScale))
            let bgDx = (CGFloat(outW) - bgScaled.extent.width) / 2 - bgScaled.extent.origin.x
            let bgDy = (CGFloat(outH) - bgScaled.extent.height) / 2 - bgScaled.extent.origin.y
            let blurredBg = bgScaled
                .transformed(by: CGAffineTransform(translationX: bgDx, y: bgDy))
                .clampedToExtent()
                .applyingFilter("CIGaussianBlur", parameters: [kCIInputRadiusKey: 36.0])
                .cropped(to: canvasRect)
            darkBg = CIImage(color: CIColor(red: 0, green: 0, blue: 0, alpha: 0.28))
                .cropped(to: canvasRect)
                .composited(over: blurredBg)
        }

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
        guard writer.startWriting() else { return false }
        writer.startSession(atSourceTime: .zero)

        let baseSide: CGFloat = isSquare ? 1080 : 960
        let zoomAmp: CGFloat = 0.032
        var wroteAny = false

        for frame in 0..<totalFrames {
            var aborted = false
            autoreleasepool {
                while !writerInput.isReadyForMoreMediaData && writer.status == .writing {
                    Thread.sleep(forTimeInterval: 0.002)
                }
                guard writer.status == .writing, let pool = adaptor.pixelBufferPool else {
                    writer.cancelWriting()
                    try? FileManager.default.removeItem(at: tmpURL)
                    aborted = true
                    wroteAny = false
                    return
                }
                var outBufferOpt: CVPixelBuffer?
                CVPixelBufferPoolCreatePixelBuffer(nil, pool, &outBufferOpt)
                guard let outBuffer = outBufferOpt else { return }

                let t = CGFloat(frame) / CGFloat(totalFrames)
                let zoom = 1.0 + zoomAmp * 0.5 * (1.0 - cos(2.0 * .pi * t))
                let fgSide = baseSide * zoom
                let fgScale = min(fgSide / ext.width, fgSide / ext.height)
                let fgScaled = srcImage.transformed(by: CGAffineTransform(scaleX: fgScale, y: fgScale))
                let fgDx = (CGFloat(outW) - fgScaled.extent.width) / 2 - fgScaled.extent.origin.x
                let fgDy = (CGFloat(outH) - fgScaled.extent.height) / 2 - fgScaled.extent.origin.y
                let positioned = fgScaled.transformed(by: CGAffineTransform(translationX: fgDx, y: fgDy))
                let composed = (darkBg.map { positioned.composited(over: $0) } ?? positioned).cropped(to: canvasRect)

                ciContext.render(composed, to: outBuffer, bounds: canvasRect, colorSpace: colorSpace)
                let pts = CMTime(value: CMTimeValue(frame), timescale: fps)
                if adaptor.append(outBuffer, withPresentationTime: pts) {
                    wroteAny = true
                }
            }
            if aborted { return false }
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
