import AVFoundation
import Accelerate
import Foundation
import MediaToolbox
import os.lock
import InkMusic

/// Real-time 2nd-order Butterworth high-pass and low-pass crossover filters attached to each
/// AVPlayerItem via MTAudioProcessingTap, matching the desktop mpv `highpass@bass` / `lowpass@top`
/// transitions without touching Kotlin heap or allocating on CoreAudio's real-time render thread.
final class SwiftAudioCrossover: NSObject, AudioCrossoverDriver {
    static let shared = SwiftAudioCrossover()

    private final class BiquadState {
        var b0: Float = 1
        var b1: Float = 0
        var b2: Float = 0
        var a1: Float = 0
        var a2: Float = 0
        var z1 = [Float](repeating: 0, count: 8)
        var z2 = [Float](repeating: 0, count: 8)
        var active = false

        func reset() {
            for i in 0..<8 {
                z1[i] = 0
                z2[i] = 0
            }
        }

        func configureHighPass(freq: Double, sampleRate: Double) {
            if freq <= 15.0 || sampleRate <= 0 {
                if active { reset() }
                active = false
                return
            }
            let fc = min(max(freq, 15.0), sampleRate * 0.45)
            let w0 = 2.0 * Double.pi * fc / sampleRate
            let cosW0 = cos(w0)
            let alpha = sin(w0) / (2.0 * 0.7071067811865476)
            let a0 = 1.0 + alpha
            b0 = Float(((1.0 + cosW0) / 2.0) / a0)
            b1 = Float((-(1.0 + cosW0)) / a0)
            b2 = Float(((1.0 + cosW0) / 2.0) / a0)
            a1 = Float((-2.0 * cosW0) / a0)
            a2 = Float((1.0 - alpha) / a0)
            if !active { reset() }
            active = true
        }

        func configureLowPass(freq: Double, sampleRate: Double) {
            if sampleRate <= 0 || freq >= min(19500.0, sampleRate * 0.45) {
                if active { reset() }
                active = false
                return
            }
            let fc = min(max(freq, 80.0), sampleRate * 0.45)
            let w0 = 2.0 * Double.pi * fc / sampleRate
            let cosW0 = cos(w0)
            let alpha = sin(w0) / (2.0 * 0.7071067811865476)
            let a0 = 1.0 + alpha
            b0 = Float(((1.0 - cosW0) / 2.0) / a0)
            b1 = Float((1.0 - cosW0) / a0)
            b2 = Float(((1.0 - cosW0) / 2.0) / a0)
            a1 = Float((-2.0 * cosW0) / a0)
            a2 = Float((1.0 - alpha) / a0)
            if !active { reset() }
            active = true
        }

        @inline(__always)
        func processSample(_ x: Float, ch: Int) -> Float {
            let y = b0 * x + z1[ch]
            z1[ch] = b1 * x - a1 * y + z2[ch]
            z2[ch] = b2 * x - a2 * y
            return y
        }
    }

    private final class DeckFilterState {
        var lock = os_unfair_lock()
        var targetHpHz: Float = 10
        var targetLpHz: Float = 20000
        var lastHpHz: Float = 10
        var lastLpHz: Float = 20000
        var sampleRate: Double = 44100
        var isFloat: Bool = true
        var isNonInterleaved: Bool = true
        var channels: Int = 2
        let hp = BiquadState()
        let lp = BiquadState()
    }

    // Immortal per-deck filter states so tap clientInfo pointers remain valid for the app lifetime
    private let slots = [DeckFilterState(), DeckFilterState()]

    func setCutoffs(slot: Int32, highPassHz: Float, lowPassHz: Float) {
        let idx = slot == 0 ? 0 : 1
        let state = slots[idx]
        os_unfair_lock_lock(&state.lock)
        state.targetHpHz = highPassHz
        state.targetLpHz = lowPassHz
        os_unfair_lock_unlock(&state.lock)
    }

    func attach(item: AVPlayerItem, slot: Int32) {
        let idx = slot == 0 ? 0 : 1
        let state = slots[idx]
        os_unfair_lock_lock(&state.lock)
        state.targetHpHz = 10
        state.targetLpHz = 20000
        state.lastHpHz = -1
        state.lastLpHz = -1
        state.hp.reset()
        state.lp.reset()
        os_unfair_lock_unlock(&state.lock)

        Task {
            guard let tracks = try? await item.asset.loadTracks(withMediaType: .audio),
                  let track = tracks.first else { return }
            var callbacks = MTAudioProcessingTapCallbacks(
                version: kMTAudioProcessingTapCallbacksVersion_0,
                clientInfo: Unmanaged.passUnretained(state).toOpaque(),
                init: tapInit,
                finalize: tapFinalize,
                prepare: tapPrepare,
                unprepare: tapUnprepare,
                process: tapProcess
            )
            #if compiler(>=6.2)
            var tapOpt: MTAudioProcessingTap?
            let status = MTAudioProcessingTapCreate(
                kCFAllocatorDefault,
                &callbacks,
                kMTAudioProcessingTapCreationFlag_PostEffects,
                &tapOpt
            )
            guard status == noErr, let tap = tapOpt else { return }
            #else
            var tapUnmanaged: Unmanaged<MTAudioProcessingTap>?
            let status = MTAudioProcessingTapCreate(
                kCFAllocatorDefault,
                &callbacks,
                kMTAudioProcessingTapCreationFlag_PostEffects,
                &tapUnmanaged
            )
            guard status == noErr, let tap = tapUnmanaged?.takeRetainedValue() else { return }
            #endif
            let params = AVMutableAudioMixInputParameters(track: track)
            params.audioTapProcessor = tap
            let mix = AVMutableAudioMix()
            mix.inputParameters = [params]
            await MainActor.run {
                item.audioMix = mix
            }
        }
    }

    private let tapInit: MTAudioProcessingTapInitCallback = { _, clientInfo, tapStorageOut in
        tapStorageOut.pointee = clientInfo
    }

    private let tapFinalize: MTAudioProcessingTapFinalizeCallback = { _ in
        // State is owned statically by SwiftAudioCrossover.slots
    }

    private let tapPrepare: MTAudioProcessingTapPrepareCallback = { tap, _, processingFormat in
        let storage = MTAudioProcessingTapGetStorage(tap)
        let state = Unmanaged<DeckFilterState>.fromOpaque(storage).takeUnretainedValue()
        let asbd = processingFormat.pointee
        state.sampleRate = asbd.mSampleRate > 0 ? asbd.mSampleRate : 44100
        state.isFloat = (asbd.mFormatFlags & kAudioFormatFlagIsFloat) != 0
        state.isNonInterleaved = (asbd.mFormatFlags & kAudioFormatFlagIsNonInterleaved) != 0
        state.channels = max(1, min(8, Int(asbd.mChannelsPerFrame)))
        state.hp.reset()
        state.lp.reset()
        state.lastHpHz = -1
        state.lastLpHz = -1
    }

    private let tapUnprepare: MTAudioProcessingTapUnprepareCallback = { _ in }

    private let tapProcess: MTAudioProcessingTapProcessCallback = { tap, numberFrames, _, bufferListInOut, numberFramesOut, flagsOut in
        let status = MTAudioProcessingTapGetSourceAudio(
            tap,
            numberFrames,
            bufferListInOut,
            flagsOut,
            nil,
            numberFramesOut
        )
        guard status == noErr else { return }
        let frames = Int(numberFramesOut.pointee)
        guard frames > 0 else { return }

        let storage = MTAudioProcessingTapGetStorage(tap)
        let state = Unmanaged<DeckFilterState>.fromOpaque(storage).takeUnretainedValue()
        guard state.isFloat else { return }

        var hpHz = state.lastHpHz < 0 ? 10 : state.lastHpHz
        var lpHz = state.lastLpHz < 0 ? 20000 : state.lastLpHz
        if os_unfair_lock_trylock(&state.lock) {
            hpHz = state.targetHpHz
            lpHz = state.targetLpHz
            os_unfair_lock_unlock(&state.lock)
        }

        if hpHz != state.lastHpHz {
            state.hp.configureHighPass(freq: Double(hpHz), sampleRate: state.sampleRate)
            state.lastHpHz = hpHz
        }
        if lpHz != state.lastLpHz {
            state.lp.configureLowPass(freq: Double(lpHz), sampleRate: state.sampleRate)
            state.lastLpHz = lpHz
        }

        let doHp = state.hp.active
        let doLp = state.lp.active
        guard doHp || doLp else { return }

        let buffers = UnsafeMutableAudioBufferListPointer(bufferListInOut)
        if state.isNonInterleaved {
            let count = min(buffers.count, 8)
            for ch in 0..<count {
                guard let raw = buffers[ch].mData else { continue }
                let n = min(frames, Int(buffers[ch].mDataByteSize) / MemoryLayout<Float>.size)
                let ptr = raw.assumingMemoryBound(to: Float.self)
                for i in 0..<n {
                    var s = ptr[i]
                    if doHp { s = state.hp.processSample(s, ch: ch) }
                    if doLp { s = state.lp.processSample(s, ch: ch) }
                    ptr[i] = s
                }
            }
        } else if let first = buffers.first, let raw = first.mData {
            let chCount = max(1, min(8, Int(first.mNumberChannels)))
            let totalFloats = Int(first.mDataByteSize) / MemoryLayout<Float>.size
            let nFrames = min(frames, totalFloats / chCount)
            let ptr = raw.assumingMemoryBound(to: Float.self)
            for i in 0..<nFrames {
                let base = i * chCount
                for ch in 0..<chCount {
                    var s = ptr[base + ch]
                    if doHp { s = state.hp.processSample(s, ch: ch) }
                    if doLp { s = state.lp.processSample(s, ch: ch) }
                    ptr[base + ch] = s
                }
            }
        }
    }
}
