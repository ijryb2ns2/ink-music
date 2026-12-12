import AVFoundation
import Accelerate
import Foundation
import MediaToolbox
import os.lock
import InkMusic

/// Real-time DJ DSP processor attached to each AVPlayerItem via MTAudioProcessingTap:
/// - 2nd-order Butterworth HPF & LPF crossovers
/// - 2.2 kHz peaking vocal-pocket presence EQ (avoids vocal-on-vocal masking)
/// - Tempo-synced stereo dub Echo-Out ring buffer (zero real-time allocations)
/// - Signalsmith Stretch (MIT) ±1 semitone harmonic key-lock pitch shifter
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

        func configurePeaking(freq: Double, q: Double, gainDb: Double, sampleRate: Double) {
            if abs(gainDb) <= 0.1 || sampleRate <= 0 {
                if active { reset() }
                active = false
                return
            }
            let fc = min(max(freq, 100.0), sampleRate * 0.45)
            let a = pow(10.0, gainDb / 40.0)
            let w0 = 2.0 * Double.pi * fc / sampleRate
            let cosW0 = cos(w0)
            let alpha = sin(w0) / (2.0 * max(0.2, q))
            let a0 = 1.0 + alpha / a
            b0 = Float((1.0 + alpha * a) / a0)
            b1 = Float((-2.0 * cosW0) / a0)
            b2 = Float((1.0 - alpha * a) / a0)
            a1 = Float((-2.0 * cosW0) / a0)
            a2 = Float((1.0 - alpha / a) / a0)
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

    private final class StereoEchoState {
        static let maxDelay = 32768 // power of 2 (~680 ms at 48 kHz)
        static let mask = maxDelay - 1
        var buffers = (0..<8).map { _ in [Float](repeating: 0, count: maxDelay) }
        var lp = [Float](repeating: 0, count: 8)
        var writeIdx: Int = 0
        var active = false

        func reset() {
            for c in 0..<8 {
                for i in 0..<StereoEchoState.maxDelay { buffers[c][i] = 0 }
                lp[c] = 0
            }
            writeIdx = 0
            active = false
        }

        @inline(__always)
        func processSample(_ dry: Float, ch: Int, dryGain: Float, wet: Float, delaySamples: Int, feedback: Float, advance: Bool) -> Float {
            let readIdx = (writeIdx - delaySamples) & StereoEchoState.mask
            let d = buffers[ch][readIdx]
            // Gentle cross-channel warmth for stereo space
            let crossCh = ch < 2 ? 1 - ch : ch
            let dCross = buffers[crossCh][readIdx]
            let fbIn = (d * 0.82 + dCross * 0.18) * feedback
            // Warm dub 1-pole low-pass inside feedback loop
            lp[ch] += 0.24 * (fbIn - lp[ch])
            let stored = max(-1.5, min(1.5, dry * dryGain + lp[ch]))
            buffers[ch][writeIdx] = stored
            if advance {
                writeIdx = (writeIdx + 1) & StereoEchoState.mask
            }
            return dry * dryGain + lp[ch] * wet
        }
    }

    private final class DeckFilterState {
        var lock = os_unfair_lock()
        var targetHpHz: Float = 10
        var targetLpHz: Float = 20000
        var targetVocalCutDb: Float = 0
        var targetDryGain: Float = 1
        var targetEchoWet: Float = 0
        var targetEchoDelayMs: Float = 375
        var targetEchoFeedback: Float = 0
        var targetPitchSemitones: Float = 0
        var targetPitchEngaged: Bool = false

        var lastHpHz: Float = 10
        var lastLpHz: Float = 20000
        var lastVocalCutDb: Float = 0
        var sampleRate: Double = 44100
        var isFloat: Bool = true
        var isNonInterleaved: Bool = true
        var channels: Int = 2
        var pitchNode: SignalsmithPitchNode?
        var nonInterleavedPtrs = [UnsafeMutablePointer<Float>?](repeating: nil, count: 8)

        let hp = BiquadState()
        let lp = BiquadState()
        let vocalBell = BiquadState()
        let echo = StereoEchoState()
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

    func setMixEffects(
        slot: Int32,
        vocalCutDb: Float,
        dryGain: Float,
        echoWet: Float,
        echoDelayMs: Float,
        echoFeedback: Float,
        pitchSemitones: Float,
        pitchEngaged: Bool
    ) {
        let idx = slot == 0 ? 0 : 1
        let state = slots[idx]
        os_unfair_lock_lock(&state.lock)
        state.targetVocalCutDb = vocalCutDb
        state.targetDryGain = dryGain
        state.targetEchoWet = echoWet
        state.targetEchoDelayMs = echoDelayMs
        state.targetEchoFeedback = echoFeedback
        state.targetPitchSemitones = pitchSemitones
        state.targetPitchEngaged = pitchEngaged
        os_unfair_lock_unlock(&state.lock)
    }

    func pitchLatencyMs(slot: Int32) -> Double {
        let idx = slot == 0 ? 0 : 1
        let state = slots[idx]
        os_unfair_lock_lock(&state.lock)
        let sr = state.sampleRate > 0 ? state.sampleRate : 44100.0
        let lat = state.pitchNode?.latencyMs() ?? (4096.0 * 1000.0 / sr)
        os_unfair_lock_unlock(&state.lock)
        return lat
    }

    func attach(item: AVPlayerItem, slot: Int32) {
        let idx = slot == 0 ? 0 : 1
        let state = slots[idx]
        os_unfair_lock_lock(&state.lock)
        state.targetHpHz = 10
        state.targetLpHz = 20000
        state.targetVocalCutDb = 0
        state.targetDryGain = 1
        state.targetEchoWet = 0
        state.targetEchoDelayMs = 375
        state.targetEchoFeedback = 0
        state.targetPitchSemitones = 0
        state.targetPitchEngaged = false
        state.lastHpHz = -1
        state.lastLpHz = -1
        state.lastVocalCutDb = -999
        state.hp.reset()
        state.lp.reset()
        state.vocalBell.reset()
        state.echo.reset()
        state.pitchNode?.reset()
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
        let sr = asbd.mSampleRate > 0 ? asbd.mSampleRate : 44100
        let ch = max(1, min(8, Int(asbd.mChannelsPerFrame)))
        state.sampleRate = sr
        state.isFloat = (asbd.mFormatFlags & kAudioFormatFlagIsFloat) != 0
        state.isNonInterleaved = (asbd.mFormatFlags & kAudioFormatFlagIsNonInterleaved) != 0
        state.channels = ch
        state.hp.reset()
        state.lp.reset()
        state.vocalBell.reset()
        state.echo.reset()
        state.lastHpHz = -1
        state.lastLpHz = -1
        state.lastVocalCutDb = -999
        state.pitchNode = SignalsmithPitchNode(sampleRate: sr, channels: Int32(ch))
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
        var vocalCutDb = state.lastVocalCutDb < -100 ? 0 : state.lastVocalCutDb
        var dryGain: Float = 1
        var echoWet: Float = 0
        var echoDelayMs: Float = 375
        var echoFeedback: Float = 0
        var pitchSemitones: Float = 0
        var pitchEngaged = false

        if os_unfair_lock_trylock(&state.lock) {
            hpHz = state.targetHpHz
            lpHz = state.targetLpHz
            vocalCutDb = state.targetVocalCutDb
            dryGain = state.targetDryGain
            echoWet = state.targetEchoWet
            echoDelayMs = state.targetEchoDelayMs
            echoFeedback = state.targetEchoFeedback
            pitchSemitones = state.targetPitchSemitones
            pitchEngaged = state.targetPitchEngaged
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
        if abs(vocalCutDb - state.lastVocalCutDb) > 0.05 {
            state.vocalBell.configurePeaking(freq: 2200.0, q: 1.1, gainDb: Double(vocalCutDb), sampleRate: state.sampleRate)
            state.lastVocalCutDb = vocalCutDb
        }

        let buffers = UnsafeMutableAudioBufferListPointer(bufferListInOut)

        // 1) Signalsmith polyphonic harmonic key-lock pitch shift (only active when shift needed)
        if pitchEngaged, let pNode = state.pitchNode {
            pNode.setSemitones(pitchSemitones)
            if state.isNonInterleaved {
                let count = min(buffers.count, 8)
                var valid = 0
                for ch in 0..<count {
                    if let raw = buffers[ch].mData {
                        state.nonInterleavedPtrs[ch] = raw.assumingMemoryBound(to: Float.self)
                        valid += 1
                    } else {
                        state.nonInterleavedPtrs[ch] = nil
                    }
                }
                if valid > 0 {
                    state.nonInterleavedPtrs.withUnsafeMutableBufferPointer { ptrBuf in
                        if let base = ptrBuf.baseAddress {
                            pNode.processNonInterleaved(base, channelCount: Int32(valid), frames: Int32(frames))
                        }
                    }
                }
            } else if let first = buffers.first, let raw = first.mData {
                let chCount = max(1, min(8, Int(first.mNumberChannels)))
                pNode.processInterleaved(raw.assumingMemoryBound(to: Float.self), channelCount: Int32(chCount), frames: Int32(frames))
            }
        }

        let doHp = state.hp.active
        let doLp = state.lp.active
        let doVocal = state.vocalBell.active
        let doEcho = echoWet > 0.002 || dryGain < 0.998 || state.echo.active
        if !doEcho && state.echo.active { state.echo.reset() }
        guard doHp || doLp || doVocal || doEcho else { return }

        if doEcho && !state.echo.active { state.echo.active = true }
        let delaySamples = max(64, min(StereoEchoState.maxDelay - 2, Int(Double(echoDelayMs) * state.sampleRate / 1000.0)))
        let fbClamped = max(0, min(0.72, echoFeedback))

        if state.isNonInterleaved {
            let count = min(buffers.count, 8)
            if doEcho {
                let n = min(frames, count > 0 ? Int(buffers[0].mDataByteSize) / MemoryLayout<Float>.size : 0)
                for i in 0..<n {
                    for ch in 0..<count {
                        guard let raw = buffers[ch].mData else { continue }
                        let ptr = raw.assumingMemoryBound(to: Float.self)
                        var s = ptr[i]
                        if doHp { s = state.hp.processSample(s, ch: ch) }
                        if doLp { s = state.lp.processSample(s, ch: ch) }
                        if doVocal { s = state.vocalBell.processSample(s, ch: ch) }
                        s = state.echo.processSample(s, ch: ch, dryGain: dryGain, wet: echoWet, delaySamples: delaySamples, feedback: fbClamped, advance: ch == count - 1)
                        ptr[i] = s
                    }
                }
            } else {
                for ch in 0..<count {
                    guard let raw = buffers[ch].mData else { continue }
                    let n = min(frames, Int(buffers[ch].mDataByteSize) / MemoryLayout<Float>.size)
                    let ptr = raw.assumingMemoryBound(to: Float.self)
                    for i in 0..<n {
                        var s = ptr[i]
                        if doHp { s = state.hp.processSample(s, ch: ch) }
                        if doLp { s = state.lp.processSample(s, ch: ch) }
                        if doVocal { s = state.vocalBell.processSample(s, ch: ch) }
                        ptr[i] = s
                    }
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
                    if doVocal { s = state.vocalBell.processSample(s, ch: ch) }
                    if doEcho {
                        s = state.echo.processSample(s, ch: ch, dryGain: dryGain, wet: echoWet, delaySamples: delaySamples, feedback: fbClamped, advance: ch == chCount - 1)
                    }
                    ptr[base + ch] = s
                }
            }
        }
    }
}
