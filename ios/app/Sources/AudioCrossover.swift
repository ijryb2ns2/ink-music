import AVFoundation
import Accelerate
import Foundation
import MediaToolbox
import os.lock
import InkMusic

/// Real-time DJ DSP processor (AutoMix V3, adapted from Lily-ios) attached to each AVPlayerItem via MTAudioProcessingTap:
/// - 24 dB/oct Linkwitz-Riley / cascaded Butterworth TPT-SVF HPF & LPF crossovers (unconditionally stable on sweeps)
/// - 2.2 kHz peaking vocal-pocket presence EQ (avoids vocal-on-vocal masking)
/// - Tempo-synced damped stereo dub Echo-Out ring buffer (4 kHz LP + 150 Hz HP feedback damping, zero real-time allocations)
/// - Signalsmith Stretch (MIT) ±1 semitone harmonic key-lock pitch shifter
///
/// Each MTAudioProcessingTap owns an isolated TapProcessor instance (retained at tapInit and released at tapFinalize),
/// while SlotControls holds only lock-guarded parameter targets + active generation IDs. This prevents cross-song
/// data races, stale resets, and NaN/Inf propagation across consecutive AutoMix transitions.
final class SwiftAudioCrossover: NSObject, AudioCrossoverDriver {
    static let shared = SwiftAudioCrossover()

    /// Stereo TPT state-variable 2nd-order Butterworth stage in Double (unconditionally stable through fast sweeps).
    private final class TptFilter4State {
        private static let butterworthK = 2.0.squareRoot()
        private var a1: Double = 0
        private var a2: Double = 0
        private var a3: Double = 0
        private let z0a = UnsafeMutablePointer<Double>.allocate(capacity: 8)
        private let z1a = UnsafeMutablePointer<Double>.allocate(capacity: 8)
        private let z0b = UnsafeMutablePointer<Double>.allocate(capacity: 8)
        private let z1b = UnsafeMutablePointer<Double>.allocate(capacity: 8)
        private var isHighPass = false
        private var dryBlend: Float = 0
        var active = false

        init() {
            reset()
        }

        deinit {
            z0a.deallocate()
            z1a.deallocate()
            z0b.deallocate()
            z1b.deallocate()
        }

        func reset() {
            memset(z0a, 0, 8 * MemoryLayout<Double>.stride)
            memset(z1a, 0, 8 * MemoryLayout<Double>.stride)
            memset(z0b, 0, 8 * MemoryLayout<Double>.stride)
            memset(z1b, 0, 8 * MemoryLayout<Double>.stride)
        }

        private func updateCoeffs(fc: Double, sampleRate: Double) {
            let g = tan(Double.pi * min(fc, 0.45 * sampleRate) / sampleRate)
            a1 = 1.0 / (1.0 + g * (g + Self.butterworthK))
            a2 = g * a1
            a3 = g * a2
        }

        func configureHighPass(freq: Double, sampleRate: Double) {
            if freq <= 15.0 || sampleRate <= 0 {
                if active { reset() }
                active = false
                dryBlend = 0
                return
            }
            let fc = min(max(freq, 15.0), sampleRate * 0.45)
            isHighPass = true
            updateCoeffs(fc: fc, sampleRate: sampleRate)
            // Lily-style dry tail blend between 15 Hz..36 Hz so opening HPF leaves zero corner notch
            dryBlend = fc < 36.0 ? Float((36.0 - fc) / 21.0).clamped01 : 0
            if !active { reset() }
            active = true
        }

        func configureLowPass(freq: Double, sampleRate: Double) {
            if sampleRate <= 0 || freq >= min(19500.0, sampleRate * 0.45) {
                if active { reset() }
                active = false
                dryBlend = 0
                return
            }
            let fc = min(max(freq, 80.0), sampleRate * 0.45)
            isHighPass = false
            dryBlend = 0
            updateCoeffs(fc: fc, sampleRate: sampleRate)
            if !active { reset() }
            active = true
        }

        @inline(__always)
        private func stepHigh(_ x: Double, _ z0: inout Double, _ z1: inout Double) -> Double {
            let v3 = x - z1
            let v1 = a1 * z0 + a2 * v3
            let v2 = z1 + a2 * z0 + a3 * v3
            z0 = 2.0 * v1 - z0
            z1 = 2.0 * v2 - z1
            return x - Self.butterworthK * v1 - v2
        }

        @inline(__always)
        private func stepLow(_ x: Double, _ z0: inout Double, _ z1: inout Double) -> Double {
            let v3 = x - z1
            let v1 = a1 * z0 + a2 * v3
            let v2 = z1 + a2 * z0 + a3 * v3
            z0 = 2.0 * v1 - z0
            z1 = 2.0 * v2 - z1
            return v2
        }

        @inline(__always)
        func processSample(_ x: Float, ch: Int) -> Float {
            guard ch >= 0 && ch < 8 else { return x.isFinite ? x : 0 }
            if !x.isFinite {
                reset()
                return 0
            }
            let xd = Double(x)
            let out: Double
            if isHighPass {
                let s1 = stepHigh(xd, &z0a[ch], &z1a[ch])
                out = stepHigh(s1, &z0b[ch], &z1b[ch])
            } else {
                let s1 = stepLow(xd, &z0a[ch], &z1a[ch])
                out = stepLow(s1, &z0b[ch], &z1b[ch])
            }
            if !out.isFinite || !z0a[ch].isFinite || !z1b[ch].isFinite {
                reset()
                return x
            }
            var yf = Float(out)
            if dryBlend > 0 {
                yf = yf + (x - yf) * dryBlend
            }
            return yf
        }
    }

    private final class PeakingBiquadState {
        var b0: Float = 1
        var b1: Float = 0
        var b2: Float = 0
        var a1: Float = 0
        var a2: Float = 0
        private let z1 = UnsafeMutablePointer<Float>.allocate(capacity: 8)
        private let z2 = UnsafeMutablePointer<Float>.allocate(capacity: 8)
        var active = false

        init() { reset() }
        deinit { z1.deallocate(); z2.deallocate() }

        func reset() {
            memset(z1, 0, 8 * MemoryLayout<Float>.stride)
            memset(z2, 0, 8 * MemoryLayout<Float>.stride)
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
            guard ch >= 0 && ch < 8 else { return x.isFinite ? x : 0 }
            if !x.isFinite {
                reset()
                return 0
            }
            let y = b0 * x + z1[ch]
            z1[ch] = b1 * x - a1 * y + z2[ch]
            z2[ch] = b2 * x - a2 * y
            if !y.isFinite || !z1[ch].isFinite || !z2[ch].isFinite {
                reset()
                return x
            }
            return y
        }
    }

    /// Audio EQ Cookbook low-shelf / high-shelf biquad for live user tone shaping (zero allocations).
    private final class ShelfBiquadState {
        var b0: Float = 1
        var b1: Float = 0
        var b2: Float = 0
        var a1: Float = 0
        var a2: Float = 0
        private let z1 = UnsafeMutablePointer<Float>.allocate(capacity: 8)
        private let z2 = UnsafeMutablePointer<Float>.allocate(capacity: 8)
        var active = false

        init() { reset() }
        deinit { z1.deallocate(); z2.deallocate() }

        func reset() {
            memset(z1, 0, 8 * MemoryLayout<Float>.stride)
            memset(z2, 0, 8 * MemoryLayout<Float>.stride)
        }

        func configureShelf(highShelf: Bool, freq: Double, gainDb: Double, sampleRate: Double) {
            if abs(gainDb) <= 0.1 || sampleRate <= 0 {
                if active { reset() }
                active = false
                return
            }
            let fc = min(max(freq, 40.0), sampleRate * 0.45)
            let clampedGain = min(max(gainDb, -9.0), 9.0)
            let a = pow(10.0, clampedGain / 40.0)
            let w0 = 2.0 * Double.pi * fc / sampleRate
            let cosW0 = cos(w0)
            let sinW0 = sin(w0)
            let sqrtA2 = 2.0 * sqrt(a) * (sinW0 / 2.0 * 2.0.squareRoot())
            let a0: Double
            if highShelf {
                a0 = (a + 1.0) - (a - 1.0) * cosW0 + sqrtA2
                b0 = Float((a * ((a + 1.0) + (a - 1.0) * cosW0 + sqrtA2)) / a0)
                b1 = Float((-2.0 * a * ((a - 1.0) + (a + 1.0) * cosW0)) / a0)
                b2 = Float((a * ((a + 1.0) + (a - 1.0) * cosW0 - sqrtA2)) / a0)
                a1 = Float((2.0 * ((a - 1.0) - (a + 1.0) * cosW0)) / a0)
                a2 = Float(((a + 1.0) - (a - 1.0) * cosW0 - sqrtA2) / a0)
            } else {
                a0 = (a + 1.0) + (a - 1.0) * cosW0 + sqrtA2
                b0 = Float((a * ((a + 1.0) - (a - 1.0) * cosW0 + sqrtA2)) / a0)
                b1 = Float((2.0 * a * ((a - 1.0) - (a + 1.0) * cosW0)) / a0)
                b2 = Float((a * ((a + 1.0) - (a - 1.0) * cosW0 - sqrtA2)) / a0)
                a1 = Float((-2.0 * ((a - 1.0) + (a + 1.0) * cosW0)) / a0)
                a2 = Float(((a + 1.0) + (a - 1.0) * cosW0 - sqrtA2) / a0)
            }
            if !active { reset() }
            active = true
        }

        @inline(__always)
        func processSample(_ x: Float, ch: Int) -> Float {
            guard ch >= 0 && ch < 8 else { return x.isFinite ? x : 0 }
            if !x.isFinite {
                reset()
                return 0
            }
            let y = b0 * x + z1[ch]
            z1[ch] = b1 * x - a1 * y + z2[ch]
            z2[ch] = b2 * x - a2 * y
            if !y.isFinite || !z1[ch].isFinite || !z2[ch].isFinite {
                reset()
                return x
            }
            return y
        }
    }

    /// Lily-ios inspired damped stereo echo loop: cascaded 2-stage 4 kHz low-pass + 150 Hz high-pass damping per repeat.
    private final class StereoEchoState {
        static let maxDelay = 65536 // power of 2 (~1.36 s at 48 kHz)
        static let mask = maxDelay - 1
        private let buffers = UnsafeMutablePointer<Float>.allocate(capacity: 2 * maxDelay)
        private let lpA = UnsafeMutablePointer<Float>.allocate(capacity: 2)
        private let lpB = UnsafeMutablePointer<Float>.allocate(capacity: 2)
        private let hpA = UnsafeMutablePointer<Float>.allocate(capacity: 2)
        private let hpB = UnsafeMutablePointer<Float>.allocate(capacity: 2)
        var lpCoeff: Float = 0.45
        var hpCoeff: Float = 0.02
        var configuredSr: Double = 0
        var writeIdx: Int = 0
        var seamSamples: Int = 0
        var active = false

        init() {
            reset()
        }

        deinit {
            buffers.deallocate()
            lpA.deallocate(); lpB.deallocate()
            hpA.deallocate(); hpB.deallocate()
        }

        func reset() {
            memset(buffers, 0, 2 * StereoEchoState.maxDelay * MemoryLayout<Float>.stride)
            memset(lpA, 0, 2 * MemoryLayout<Float>.stride)
            memset(lpB, 0, 2 * MemoryLayout<Float>.stride)
            memset(hpA, 0, 2 * MemoryLayout<Float>.stride)
            memset(hpB, 0, 2 * MemoryLayout<Float>.stride)
            writeIdx = 0
            seamSamples = 0
            active = false
        }

        func configure(sampleRate: Double) {
            guard sampleRate > 0 && abs(sampleRate - configuredSr) > 1.0 else { return }
            configuredSr = sampleRate
            lpCoeff = 1.0 - exp(-2.0 * Float.pi * 4000.0 / Float(sampleRate))
            hpCoeff = 1.0 - exp(-2.0 * Float.pi * 150.0 / Float(sampleRate))
        }

        @inline(__always)
        func processSample(_ dry: Float, ch: Int, dryGain: Float, wet: Float, delaySamples: Int, feedback: Float) -> Float {
            guard ch >= 0 && ch < 2 else { return dry.isFinite ? dry : 0 }
            let safeDry = dry.isFinite ? dry : 0
            let readIdx = (writeIdx - delaySamples) & StereoEchoState.mask
            let d = buffers[ch * StereoEchoState.maxDelay + readIdx]
            let dCross = buffers[(1 - ch) * StereoEchoState.maxDelay + readIdx]
            let echoSample = d * 0.84 + dCross * 0.16
            let ramp = seamSamples < 441 ? Float(seamSamples) / 441.0 : 1.0
            let inputSend = safeDry * dryGain * ramp + echoSample * feedback
            lpA[ch] += lpCoeff * (inputSend - lpA[ch])
            lpB[ch] += lpCoeff * (lpA[ch] - lpB[ch])
            hpA[ch] += hpCoeff * (lpB[ch] - hpA[ch])
            hpB[ch] += hpCoeff * (hpA[ch] - hpB[ch])
            let damped = lpB[ch] - hpB[ch]
            let clamped = damped.isFinite ? max(-1.5, min(1.5, damped)) : 0
            buffers[ch * StereoEchoState.maxDelay + writeIdx] = clamped
            let out = safeDry * dryGain + echoSample * wet
            return out.isFinite ? out : safeDry
        }

        @inline(__always)
        func advanceSample() {
            writeIdx = (writeIdx + 1) & StereoEchoState.mask
            if seamSamples < 441 { seamSamples += 1 }
        }
    }

    /// Zero-allocation Schroeder-Moorer stereo reverb (4 damped combs + 2 allpass diffusers per channel).
    private final class StereoReverbState {
        private static let combBase = [1116, 1188, 1277, 1356]
        private static let apBase = [225, 556]
        private static let stereoSpread = 23
        private static let maxCombCap = 4096
        private static let maxApCap = 2048

        private let combBuf = UnsafeMutablePointer<Float>.allocate(capacity: 2 * 4 * maxCombCap)
        private let combIdx = UnsafeMutablePointer<Int>.allocate(capacity: 2 * 4)
        private let combLen = UnsafeMutablePointer<Int>.allocate(capacity: 2 * 4)
        private let combFilter = UnsafeMutablePointer<Float>.allocate(capacity: 2 * 4)

        private let apBuf = UnsafeMutablePointer<Float>.allocate(capacity: 2 * 2 * maxApCap)
        private let apIdx = UnsafeMutablePointer<Int>.allocate(capacity: 2 * 2)
        private let apLen = UnsafeMutablePointer<Int>.allocate(capacity: 2 * 2)

        private var configuredSr: Double = 0
        var active = false

        init() {
            for i in 0..<(2 * 4) { combLen[i] = 1200 }
            for i in 0..<(2 * 2) { apLen[i] = 300 }
            reset()
        }

        deinit {
            combBuf.deallocate(); combIdx.deallocate(); combLen.deallocate(); combFilter.deallocate()
            apBuf.deallocate(); apIdx.deallocate(); apLen.deallocate()
        }

        func reset() {
            memset(combBuf, 0, 2 * 4 * Self.maxCombCap * MemoryLayout<Float>.stride)
            memset(combIdx, 0, 2 * 4 * MemoryLayout<Int>.stride)
            memset(combFilter, 0, 2 * 4 * MemoryLayout<Float>.stride)
            memset(apBuf, 0, 2 * 2 * Self.maxApCap * MemoryLayout<Float>.stride)
            memset(apIdx, 0, 2 * 2 * MemoryLayout<Int>.stride)
            active = false
        }

        func configure(sampleRate: Double) {
            guard sampleRate > 0 && abs(sampleRate - configuredSr) > 1.0 else { return }
            configuredSr = sampleRate
            let ratio = sampleRate / 44100.0
            for c in 0..<2 {
                let spread = c == 1 ? Self.stereoSpread : 0
                for k in 0..<4 {
                    combLen[c * 4 + k] = max(64, min(Self.maxCombCap - 1, Int((Double(Self.combBase[k] + spread) * ratio).rounded())))
                    combIdx[c * 4 + k] = 0
                }
                for k in 0..<2 {
                    apLen[c * 2 + k] = max(32, min(Self.maxApCap - 1, Int((Double(Self.apBase[k] + spread) * ratio).rounded())))
                    apIdx[c * 2 + k] = 0
                }
            }
        }

        @inline(__always)
        func processSample(_ dry: Float, ch: Int, wet: Float, decay: Float) -> Float {
            guard ch >= 0 && ch < 2 else { return dry.isFinite ? dry : 0 }
            let safeDry = dry.isFinite ? dry : 0
            let input = safeDry * 0.18
            let fb = max(0.25, min(0.92, decay))
            let damp: Float = 0.28
            let dampInv: Float = 1.0 - damp
            var sum: Float = 0
            let combMetaBase = ch * 4

            for k in 0..<4 {
                let meta = combMetaBase + k
                let len = combLen[meta]
                let idx = combIdx[meta]
                let slotBase = meta * Self.maxCombCap
                let bufOut = combBuf[slotBase + idx]
                let lp = bufOut * dampInv + combFilter[meta] * damp
                combFilter[meta] = abs(lp) < 1e-18 ? 0 : lp
                let nextVal = input + combFilter[meta] * fb
                combBuf[slotBase + idx] = nextVal.isFinite ? max(-2.0, min(2.0, nextVal)) : 0
                combIdx[meta] = (idx + 1) >= len ? 0 : idx + 1
                sum += bufOut
            }

            var out = sum
            let apMetaBase = ch * 2
            for k in 0..<2 {
                let meta = apMetaBase + k
                let len = apLen[meta]
                let idx = apIdx[meta]
                let slotBase = meta * Self.maxApCap
                let bufOut = apBuf[slotBase + idx]
                let y = -out + bufOut
                let nextVal = out + bufOut * 0.5
                apBuf[slotBase + idx] = nextVal.isFinite ? max(-2.0, min(2.0, nextVal)) : 0
                apIdx[meta] = (idx + 1) >= len ? 0 : idx + 1
                out = y
            }

            let w = wet.clamped01
            let mixed = safeDry + out * w * 0.65
            return mixed.isFinite ? mixed : safeDry
        }
    }

    /// Zero-allocation beat-synced stutter repeater (captures one clean live slice on engagement & loops click-free).
    private final class BeatRepeaterState {
        static let maxCap = 65536
        private let ring = UnsafeMutablePointer<Float>.allocate(capacity: 2 * maxCap)
        private var loopLen: Int = 11025
        private var capturePos: Int = 0
        private var captured: Bool = false
        private var loopPos: Int = 0
        private var engaged: Bool = false

        init() {
            memset(ring, 0, 2 * Self.maxCap * MemoryLayout<Float>.stride)
        }

        deinit {
            ring.deallocate()
        }

        func reset() {
            loopLen = 11025
            capturePos = 0
            captured = false
            loopPos = 0
            engaged = false
        }

        @inline(__always)
        func processSample(_ dry: Float, ch: Int, mix: Float, sliceSamples: Int) -> Float {
            guard ch >= 0 && ch < 2 else { return dry.isFinite ? dry : 0 }
            let safeDry = dry.isFinite ? dry : 0
            let clampedSlice = max(256, min(Self.maxCap - 128, sliceSamples))
            if mix <= 0.002 {
                if ch == 0 {
                    engaged = false
                    captured = false
                    capturePos = 0
                    loopPos = 0
                }
                return safeDry
            }
            if ch == 0 && !engaged {
                engaged = true
                captured = false
                capturePos = 0
                loopPos = 0
                loopLen = clampedSlice
            }
            let chBase = ch * Self.maxCap
            if !captured {
                let idx = min(Self.maxCap - 1, capturePos)
                ring[chBase + idx] = safeDry
                return safeDry
            }
            if ch == 0 && clampedSlice < loopLen && loopPos >= clampedSlice {
                loopLen = clampedSlice
                loopPos = loopPos % loopLen
            } else if ch == 0 && clampedSlice != loopLen && loopPos == 0 {
                loopLen = clampedSlice
            }

            let idx = min(Self.maxCap - 1, loopPos)
            var looped = ring[chBase + idx]
            // 64-sample linear seam crossfade at loop wraparound for click-free repeats
            if loopPos < 64 && loopLen > 64 {
                let tailIdx = loopLen - 64 + loopPos
                let a = Float(loopPos) / 64.0
                looped = ring[chBase + tailIdx] * (1.0 - a) + looped * a
            }
            let m = mix.clamped01
            let out = safeDry * (1.0 - m) + looped * m
            return out.isFinite ? out : safeDry
        }

        @inline(__always)
        func advanceSample(engagedNow: Bool) {
            guard engagedNow && engaged else { return }
            if !captured {
                capturePos += 1
                if capturePos >= loopLen {
                    captured = true
                    loopPos = 0
                }
            } else {
                loopPos += 1
                if loopPos >= loopLen { loopPos = 0 }
            }
        }
    }

    /// Immortal per-deck parameter target holder (2 instances, slots 0 and 1).
    private final class SlotControls {
        var lock = os_unfair_lock()
        var generation: UInt64 = 0
        var tapResolvedGen: UInt64 = 0
        var spareReadyGen: UInt64 = 0
        var targetHpHz: Float = 10
        var targetLpHz: Float = 20000
        var targetVocalCutDb: Float = 0
        var targetDryGain: Float = 1
        var targetEchoWet: Float = 0
        var targetEchoDelayMs: Float = 375
        var targetEchoFeedback: Float = 0
        var targetReverbWet: Float = 0
        var targetReverbDecay: Float = 0.72
        var targetRepeaterMix: Float = 0
        var targetRepeaterSliceMs: Float = 375
        var targetPitchSemitones: Float = 0
        var targetPitchEngaged: Bool = false
        var measuredSampleRate: Double = 44100
        var measuredChannels: Int = 2
        var measuredPitchLatencyMs: Double = 0
        var preparedPitchNode: SignalsmithPitchNode?
        var preparedPitchSr: Double = 0
        var preparedPitchCh: Int = 0
        var pitchBuildInFlight: Bool = false
    }

    private final class ToneControls {
        var lock = os_unfair_lock()
        var bassDb: Float = 0
        var midDb: Float = 0
        var trebleDb: Float = 0
        var spaceWet: Float = 0
    }

    private final class LiveFxControls {
        var lock = os_unfair_lock()
        var filterNorm: Float = 0      // -1 = low-pass sweep, 0 = bypass, +1 = high-pass sweep
        var echoWet: Float = 0         // 0..0.75
        var reverbWet: Float = 0       // 0..0.75
        var pitchSemitones: Float = 0  // -6..+6
        var stutterMix: Float = 0      // 0 or 1
        var stutterSliceMs: Float = 250
        var meterLevel: Float = 0      // smoothed peak amplitude 0..1 for real-time waveform
    }

    /// Isolated DSP processor owned 1:1 by a single MTAudioProcessingTap (created in attach, released in tapFinalize).
    private final class TapProcessor {
        unowned let controls: SlotControls
        unowned let tone: ToneControls
        unowned let liveFx: LiveFxControls
        let generation: UInt64

        var appliedHpHz: Float = -1
        var appliedLpHz: Float = -1
        var appliedVocalCutDb: Float = -999
        var appliedUserBassDb: Float = -999
        var appliedUserMidDb: Float = -999
        var appliedUserTrebleDb: Float = -999
        var lastHpHz: Float = 10
        var lastLpHz: Float = 20000
        var lastVocalCutDb: Float = 0
        var lastDryGain: Float = 1
        var lastEchoWet: Float = 0
        var lastEchoDelayMs: Float = 375
        var lastEchoFeedback: Float = 0
        var lastReverbWet: Float = 0
        var lastReverbDecay: Float = 0.72
        var lastRepeaterMix: Float = 0
        var lastRepeaterSliceMs: Float = 375
        var lastPitchSemitones: Float = 0
        var lastPitchEngaged: Bool = false
        var wasPitchEngaged: Bool = false
        var lastUserBassDb: Float = 0
        var lastUserMidDb: Float = 0
        var lastUserTrebleDb: Float = 0
        var lastUserSpaceWet: Float = 0
        var lastLiveFilter: Float = 0
        var lastLiveEchoWet: Float = 0
        var lastLiveReverbWet: Float = 0
        var lastLivePitch: Float = 0
        var lastLiveStutterMix: Float = 0
        var lastLiveStutterSliceMs: Float = 250

        var sampleRate: Double = 44100
        var isFloat: Bool = true
        var isNonInterleaved: Bool = true
        var channels: Int = 2
        var pitchNode: SignalsmithPitchNode?
        var nonInterleavedPtrs = [UnsafeMutablePointer<Float>?](repeating: nil, count: 8)

        let hp = TptFilter4State()
        let lp = TptFilter4State()
        let vocalBell = PeakingBiquadState()
        let userBass = ShelfBiquadState()
        let userMid = PeakingBiquadState()
        let userTreble = ShelfBiquadState()
        let echo = StereoEchoState()
        let reverb = StereoReverbState()
        let repeater = BeatRepeaterState()

        init(controls: SlotControls, tone: ToneControls, liveFx: LiveFxControls, generation: UInt64) {
            self.controls = controls
            self.tone = tone
            self.liveFx = liveFx
            self.generation = generation
        }
    }

    private let slots = [SlotControls(), SlotControls()]
    private let toneControls = ToneControls()
    private let liveFxControls = LiveFxControls()
    private let pitchPrepQueue = DispatchQueue(label: "app.ink.music.pitchprep", qos: .userInitiated)

    private func ensurePitchNodeAsync(_ c: SlotControls) {
        var sr: Double = 44100
        var ch: Int = 2
        var shouldLaunch = false
        os_unfair_lock_lock(&c.lock)
        sr = c.measuredSampleRate > 0 ? c.measuredSampleRate : 44100
        ch = c.measuredChannels > 0 ? c.measuredChannels : 2
        if !c.pitchBuildInFlight && (c.preparedPitchNode == nil || c.preparedPitchSr != sr || c.preparedPitchCh != ch) {
            c.pitchBuildInFlight = true
            shouldLaunch = true
        }
        os_unfair_lock_unlock(&c.lock)
        guard shouldLaunch else { return }
        pitchPrepQueue.async {
            let built = SignalsmithPitchNode(sampleRate: sr, channels: Int32(ch))
            let lat = built.latencyMs()
            os_unfair_lock_lock(&c.lock)
            if c.preparedPitchNode == nil || c.preparedPitchSr != sr || c.preparedPitchCh != ch {
                c.preparedPitchNode = built
                c.preparedPitchSr = sr
                c.preparedPitchCh = ch
                c.measuredPitchLatencyMs = lat
            }
            c.pitchBuildInFlight = false
            os_unfair_lock_unlock(&c.lock)
        }
    }

    func setToneEq(bassDb: Float, midDb: Float, trebleDb: Float, spaceWet: Float) {
        os_unfair_lock_lock(&toneControls.lock)
        toneControls.bassDb = min(max(bassDb, -9), 9)
        toneControls.midDb = min(max(midDb, -9), 9)
        toneControls.trebleDb = min(max(trebleDb, -9), 9)
        toneControls.spaceWet = min(max(spaceWet, 0), 0.40)
        os_unfair_lock_unlock(&toneControls.lock)
    }

    func setLiveFx(
        filterNorm: Float,
        echoWet: Float,
        reverbWet: Float,
        pitchSemitones: Float,
        stutterMix: Float,
        stutterSliceMs: Float
    ) {
        let clampedPitch = min(max(pitchSemitones, -6), 6)
        os_unfair_lock_lock(&liveFxControls.lock)
        liveFxControls.filterNorm = min(max(filterNorm, -1), 1)
        liveFxControls.echoWet = min(max(echoWet, 0), 0.75)
        liveFxControls.reverbWet = min(max(reverbWet, 0), 0.75)
        liveFxControls.pitchSemitones = clampedPitch
        liveFxControls.stutterMix = min(max(stutterMix, 0), 1)
        liveFxControls.stutterSliceMs = min(max(stutterSliceMs, 45), 900)
        os_unfair_lock_unlock(&liveFxControls.lock)
        if abs(clampedPitch) > 0.05 {
            for c in slots {
                ensurePitchNodeAsync(c)
            }
        }
    }

    func currentAudioLevel() -> Float {
        var lvl: Float = 0
        if os_unfair_lock_trylock(&liveFxControls.lock) {
            lvl = liveFxControls.meterLevel
            os_unfair_lock_unlock(&liveFxControls.lock)
        }
        return lvl
    }

    func setCutoffs(slot: Int32, highPassHz: Float, lowPassHz: Float) {
        let idx = slot == 0 ? 0 : 1
        let c = slots[idx]
        os_unfair_lock_lock(&c.lock)
        c.targetHpHz = highPassHz
        c.targetLpHz = lowPassHz
        os_unfair_lock_unlock(&c.lock)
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
        let c = slots[idx]
        os_unfair_lock_lock(&c.lock)
        c.targetVocalCutDb = vocalCutDb
        c.targetDryGain = dryGain
        c.targetEchoWet = echoWet
        c.targetEchoDelayMs = echoDelayMs
        c.targetEchoFeedback = echoFeedback
        c.targetPitchSemitones = pitchSemitones
        c.targetPitchEngaged = pitchEngaged
        os_unfair_lock_unlock(&c.lock)
        if pitchEngaged {
            ensurePitchNodeAsync(c)
        }
    }

    func setRemixFx(
        slot: Int32,
        reverbWet: Float,
        reverbDecay: Float,
        repeaterMix: Float,
        repeaterSliceMs: Float
    ) {
        let idx = slot == 0 ? 0 : 1
        let c = slots[idx]
        os_unfair_lock_lock(&c.lock)
        c.targetReverbWet = reverbWet
        c.targetReverbDecay = reverbDecay
        c.targetRepeaterMix = repeaterMix
        c.targetRepeaterSliceMs = repeaterSliceMs
        os_unfair_lock_unlock(&c.lock)
    }

    func pitchLatencyMs(slot: Int32) -> Double {
        let idx = slot == 0 ? 0 : 1
        let c = slots[idx]
        os_unfair_lock_lock(&c.lock)
        let sr = c.measuredSampleRate > 0 ? c.measuredSampleRate : 44100.0
        let lat = c.measuredPitchLatencyMs > 0 ? c.measuredPitchLatencyMs : (2560.0 * 1000.0 / sr)
        os_unfair_lock_unlock(&c.lock)
        return lat
    }

    func isItemReady(item: AVPlayerItem, requireBuffered: Bool) -> Bool {
        guard item.status == .readyToPlay else { return false }
        if !requireBuffered || item.isPlaybackLikelyToKeepUp { return true }
        // Even if isPlaybackLikelyToKeepUp momentarily flickers false, consider ready if >= 4s is buffered ahead
        let curSec = CMTimeGetSeconds(item.currentTime())
        guard curSec.isFinite else { return false }
        for v in item.loadedTimeRanges {
            let r = v.timeRangeValue
            let start = CMTimeGetSeconds(r.start)
            let end = start + CMTimeGetSeconds(r.duration)
            if start.isFinite && end.isFinite && curSec >= start - 0.5 && (end - curSec) >= 4.0 {
                return true
            }
        }
        return false
    }

    func isTapReady(slot: Int32) -> Bool {
        let idx = slot == 0 ? 0 : 1
        let c = slots[idx]
        os_unfair_lock_lock(&c.lock)
        let ready = c.generation == 0 || c.tapResolvedGen == c.generation
        os_unfair_lock_unlock(&c.lock)
        return ready
    }

    func isSpareReady(slot: Int32) -> Bool {
        let idx = slot == 0 ? 0 : 1
        let c = slots[idx]
        os_unfair_lock_lock(&c.lock)
        let ready = c.generation > 0 && c.spareReadyGen == c.generation
        os_unfair_lock_unlock(&c.lock)
        return ready
    }

    func startPrepared(player: AVPlayer, rate: Float) {
        let clampedRate = max(0.5, min(2.0, rate))
        player.playImmediately(atRate: clampedRate)
    }

    private func readSlotGen(_ c: SlotControls) -> (gen: UInt64, tapGen: UInt64) {
        os_unfair_lock_lock(&c.lock)
        let res = (c.generation, c.tapResolvedGen)
        os_unfair_lock_unlock(&c.lock)
        return res
    }

    private func markTapResolved(_ c: SlotControls, gen: UInt64) {
        os_unfair_lock_lock(&c.lock)
        if c.generation == gen { c.tapResolvedGen = gen }
        os_unfair_lock_unlock(&c.lock)
    }

    private func markSpareReady(_ c: SlotControls, gen: UInt64) {
        os_unfair_lock_lock(&c.lock)
        if c.generation == gen { c.spareReadyGen = gen }
        os_unfair_lock_unlock(&c.lock)
    }

    func prepareSpare(player: AVPlayer, item: AVPlayerItem, slot: Int32, seekSeconds: Double, rate: Float) {
        let idx = slot == 0 ? 0 : 1
        let controls = slots[idx]
        var wantPitch = false
        os_unfair_lock_lock(&controls.lock)
        let gen = controls.generation
        controls.spareReadyGen = 0
        wantPitch = controls.targetPitchEngaged
        os_unfair_lock_unlock(&controls.lock)
        if wantPitch {
            ensurePitchNodeAsync(controls)
        }

        let clampedRate = max(0.5, min(2.0, rate))
        Task { @MainActor in
            // 1. Wait up to 3s for MTAudioProcessingTap attach so audioMix is set BEFORE seek & preroll
            for _ in 0..<120 {
                let st = readSlotGen(controls)
                if st.gen != gen || player.currentItem !== item || item.status == .failed { return }
                if st.tapGen == gen { break }
                try? await Task.sleep(nanoseconds: 25_000_000)
            }
            // 2. Wait up to 6s for AVPlayer & AVPlayerItem readyToPlay
            for _ in 0..<240 {
                let st = readSlotGen(controls)
                if st.gen != gen || player.currentItem !== item || item.status == .failed { return }
                if player.status == .readyToPlay && item.status == .readyToPlay { break }
                try? await Task.sleep(nanoseconds: 25_000_000)
            }
            guard player.status == .readyToPlay, player.currentItem === item, item.status == .readyToPlay else { return }

            // 3. Seek cleanly to target entry point if needed
            if seekSeconds > 0.05 {
                let target = CMTimeMakeWithSeconds(seekSeconds, preferredTimescale: 600)
                let tol = CMTimeMakeWithSeconds(0.05, preferredTimescale: 600)
                _ = await withCheckedContinuation { (cont: CheckedContinuation<Bool, Never>) in
                    player.seek(to: target, toleranceBefore: tol, toleranceAfter: tol) { finished in
                        cont.resume(returning: finished)
                    }
                }
            }
            guard readSlotGen(controls).gen == gen, player.status == .readyToPlay, player.currentItem === item, item.status == .readyToPlay else { return }

            // 4. Preroll CoreAudio decoder & tap buffers while paused so playImmediately starts on frame 0 with zero stutter
            if player.rate == 0 {
                _ = await withCheckedContinuation { (cont: CheckedContinuation<Bool, Never>) in
                    player.preroll(atRate: clampedRate) { ok in
                        cont.resume(returning: ok)
                    }
                }
            }
            if readSlotGen(controls).gen == gen && player.currentItem === item && item.status == .readyToPlay {
                markSpareReady(controls, gen: gen)
            }
        }
    }

    func attach(item: AVPlayerItem, slot: Int32) {
        let idx = slot == 0 ? 0 : 1
        let controls = slots[idx]
        os_unfair_lock_lock(&controls.lock)
        controls.generation &+= 1
        let gen = controls.generation
        controls.tapResolvedGen = 0
        controls.spareReadyGen = 0
        controls.targetHpHz = 10
        controls.targetLpHz = 20000
        controls.targetVocalCutDb = 0
        controls.targetDryGain = 1
        controls.targetEchoWet = 0
        controls.targetEchoDelayMs = 375
        controls.targetEchoFeedback = 0
        controls.targetReverbWet = 0
        controls.targetReverbDecay = 0.72
        controls.targetRepeaterMix = 0
        controls.targetRepeaterSliceMs = 375
        controls.targetPitchSemitones = 0
        controls.targetPitchEngaged = false
        os_unfair_lock_unlock(&controls.lock)

        Task {
            guard let tracks = try? await item.asset.loadTracks(withMediaType: .audio),
                  let track = tracks.first else {
                markTapResolved(controls, gen: gen)
                return
            }

            guard readSlotGen(controls).gen == gen else { return }

            let processor = TapProcessor(controls: controls, tone: toneControls, liveFx: liveFxControls, generation: gen)
            let unmanaged = Unmanaged.passRetained(processor)
            var callbacks = MTAudioProcessingTapCallbacks(
                version: kMTAudioProcessingTapCallbacksVersion_0,
                clientInfo: unmanaged.toOpaque(),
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
            guard status == noErr, let tap = tapOpt else {
                unmanaged.release()
                markTapResolved(controls, gen: gen)
                return
            }
            #else
            var tapUnmanaged: Unmanaged<MTAudioProcessingTap>?
            let status = MTAudioProcessingTapCreate(
                kCFAllocatorDefault,
                &callbacks,
                kMTAudioProcessingTapCreationFlag_PostEffects,
                &tapUnmanaged
            )
            guard status == noErr, let tap = tapUnmanaged?.takeRetainedValue() else {
                unmanaged.release()
                markTapResolved(controls, gen: gen)
                return
            }
            #endif

            let params = AVMutableAudioMixInputParameters(track: track)
            params.audioTapProcessor = tap
            let mix = AVMutableAudioMix()
            mix.inputParameters = [params]
            await MainActor.run {
                let activeNow = readSlotGen(controls).gen == gen
                if activeNow && item.status != .failed {
                    item.audioMix = mix
                }
                if activeNow {
                    markTapResolved(controls, gen: gen)
                }
            }
        }
    }

    private let tapInit: MTAudioProcessingTapInitCallback = { _, clientInfo, tapStorageOut in
        tapStorageOut.pointee = clientInfo
    }

    private let tapFinalize: MTAudioProcessingTapFinalizeCallback = { tap in
        let storage = MTAudioProcessingTapGetStorage(tap)
        Unmanaged<TapProcessor>.fromOpaque(storage).release()
    }

    private let tapPrepare: MTAudioProcessingTapPrepareCallback = { tap, _, processingFormat in
        let storage = MTAudioProcessingTapGetStorage(tap)
        let proc = Unmanaged<TapProcessor>.fromOpaque(storage).takeUnretainedValue()
        let asbd = processingFormat.pointee
        let sr = asbd.mSampleRate > 0 ? asbd.mSampleRate : 44100
        let ch = max(1, min(8, Int(asbd.mChannelsPerFrame)))
        proc.sampleRate = sr
        proc.isFloat = (asbd.mFormatFlags & kAudioFormatFlagIsFloat) != 0
        proc.isNonInterleaved = (asbd.mFormatFlags & kAudioFormatFlagIsNonInterleaved) != 0
        proc.channels = ch
        proc.hp.reset()
        proc.lp.reset()
        proc.vocalBell.reset()
        proc.userBass.reset()
        proc.userMid.reset()
        proc.userTreble.reset()
        proc.echo.reset()
        proc.echo.configure(sampleRate: sr)
        proc.reverb.reset()
        proc.reverb.configure(sampleRate: sr)
        proc.repeater.reset()
        proc.appliedHpHz = -1
        proc.appliedLpHz = -1
        proc.appliedVocalCutDb = -999
        proc.appliedUserBassDb = -999
        proc.appliedUserMidDb = -999
        proc.appliedUserTrebleDb = -999
        proc.lastHpHz = 10
        proc.lastLpHz = 20000
        proc.lastVocalCutDb = 0
        proc.lastUserBassDb = 0
        proc.lastUserMidDb = 0
        proc.lastUserTrebleDb = 0
        proc.lastUserSpaceWet = 0
        proc.lastReverbWet = 0
        proc.lastReverbDecay = 0.72
        proc.lastRepeaterMix = 0
        proc.lastRepeaterSliceMs = 375
        proc.lastLiveFilter = 0
        proc.lastLiveEchoWet = 0
        proc.lastLiveReverbWet = 0
        proc.lastLivePitch = 0
        proc.lastLiveStutterMix = 0
        proc.lastLiveStutterSliceMs = 250
        proc.wasPitchEngaged = false
        var wantPitch = false
        var existingNode: SignalsmithPitchNode?
        if os_unfair_lock_trylock(&proc.liveFx.lock) {
            if abs(proc.liveFx.pitchSemitones) > 0.05 { wantPitch = true }
            os_unfair_lock_unlock(&proc.liveFx.lock)
        }
        os_unfair_lock_lock(&proc.controls.lock)
        if proc.controls.generation == proc.generation {
            proc.controls.measuredSampleRate = sr
            proc.controls.measuredChannels = ch
            if proc.controls.targetPitchEngaged { wantPitch = true }
            if proc.controls.preparedPitchSr == sr && proc.controls.preparedPitchCh == ch {
                existingNode = proc.controls.preparedPitchNode
            }
        }
        os_unfair_lock_unlock(&proc.controls.lock)
        if let node = existingNode {
            node.reset()
            proc.pitchNode = node
        } else if wantPitch {
            let node = SignalsmithPitchNode(sampleRate: sr, channels: Int32(ch))
            let lat = node.latencyMs()
            proc.pitchNode = node
            os_unfair_lock_lock(&proc.controls.lock)
            if proc.controls.generation == proc.generation {
                proc.controls.preparedPitchNode = node
                proc.controls.preparedPitchSr = sr
                proc.controls.preparedPitchCh = ch
                proc.controls.measuredPitchLatencyMs = lat
            }
            os_unfair_lock_unlock(&proc.controls.lock)
        } else {
            proc.pitchNode = nil
        }
    }

    private let tapUnprepare: MTAudioProcessingTapUnprepareCallback = { tap in
        let storage = MTAudioProcessingTapGetStorage(tap)
        let proc = Unmanaged<TapProcessor>.fromOpaque(storage).takeUnretainedValue()
        proc.hp.reset()
        proc.lp.reset()
        proc.vocalBell.reset()
        proc.userBass.reset()
        proc.userMid.reset()
        proc.userTreble.reset()
        proc.echo.reset()
        proc.reverb.reset()
        proc.repeater.reset()
        proc.pitchNode?.reset()
        proc.wasPitchEngaged = false
    }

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
        let proc = Unmanaged<TapProcessor>.fromOpaque(storage).takeUnretainedValue()
        guard proc.isFloat else { return }

        var isStale = false
        if os_unfair_lock_trylock(&proc.controls.lock) {
            if proc.controls.generation != proc.generation {
                isStale = true
            } else {
                proc.lastHpHz = proc.controls.targetHpHz
                proc.lastLpHz = proc.controls.targetLpHz
                proc.lastVocalCutDb = proc.controls.targetVocalCutDb
                proc.lastDryGain = proc.controls.targetDryGain
                proc.lastEchoWet = proc.controls.targetEchoWet
                proc.lastEchoDelayMs = proc.controls.targetEchoDelayMs
                proc.lastEchoFeedback = proc.controls.targetEchoFeedback
                proc.lastReverbWet = proc.controls.targetReverbWet
                proc.lastReverbDecay = proc.controls.targetReverbDecay
                proc.lastRepeaterMix = proc.controls.targetRepeaterMix
                proc.lastRepeaterSliceMs = proc.controls.targetRepeaterSliceMs
                proc.lastPitchSemitones = proc.controls.targetPitchSemitones
                proc.lastPitchEngaged = proc.controls.targetPitchEngaged
                if proc.lastPitchEngaged && proc.pitchNode == nil &&
                    proc.controls.preparedPitchSr == proc.sampleRate &&
                    proc.controls.preparedPitchCh == proc.channels {
                    proc.pitchNode = proc.controls.preparedPitchNode
                }
            }
            os_unfair_lock_unlock(&proc.controls.lock)
        }
        // If this tap belongs to an already-replaced item, pass source audio through unmodified
        if isStale { return }

        if os_unfair_lock_trylock(&proc.tone.lock) {
            proc.lastUserBassDb = proc.tone.bassDb
            proc.lastUserMidDb = proc.tone.midDb
            proc.lastUserTrebleDb = proc.tone.trebleDb
            proc.lastUserSpaceWet = proc.tone.spaceWet
            os_unfair_lock_unlock(&proc.tone.lock)
        }

        if os_unfair_lock_trylock(&proc.liveFx.lock) {
            proc.lastLiveFilter = proc.liveFx.filterNorm
            proc.lastLiveEchoWet = proc.liveFx.echoWet
            proc.lastLiveReverbWet = proc.liveFx.reverbWet
            proc.lastLivePitch = proc.liveFx.pitchSemitones
            proc.lastLiveStutterMix = proc.liveFx.stutterMix
            proc.lastLiveStutterSliceMs = proc.liveFx.stutterSliceMs
            os_unfair_lock_unlock(&proc.liveFx.lock)
        }

        var hpHz = proc.lastHpHz
        var lpHz = proc.lastLpHz
        let vocalCutDb = proc.lastVocalCutDb
        let dryGain = proc.lastDryGain
        var echoWet = proc.lastEchoWet
        let echoDelayMs = proc.lastEchoDelayMs
        var echoFeedback = proc.lastEchoFeedback
        var reverbWet = max(proc.lastReverbWet, proc.lastUserSpaceWet)
        let reverbDecay = proc.lastReverbWet > 0.002 ? proc.lastReverbDecay : 0.68
        var repeaterMix = proc.lastRepeaterMix
        var repeaterSliceMs = proc.lastRepeaterSliceMs
        var pitchSemitones = proc.lastPitchSemitones
        var pitchEngaged = proc.lastPitchEngaged
        let userBassDb = proc.lastUserBassDb
        let userMidDb = proc.lastUserMidDb
        let userTrebleDb = proc.lastUserTrebleDb

        let automixEngaged = hpHz > 12 || lpHz < 19500 || echoWet > 0.002 || dryGain < 0.998 || pitchEngaged || repeaterMix > 0.002
        if !automixEngaged {
            if proc.lastLiveFilter < -0.02 {
                let t = Double(min(1, max(0, -proc.lastLiveFilter)))
                lpHz = Float(18_000.0 * pow(260.0 / 18_000.0, t))
            } else if proc.lastLiveFilter > 0.02 {
                let t = Double(min(1, max(0, proc.lastLiveFilter)))
                hpHz = Float(20.0 * pow(3_200.0 / 20.0, t))
            }
            if proc.lastLiveEchoWet > 0.002 {
                echoWet = proc.lastLiveEchoWet
                echoFeedback = 0.56
            }
            if proc.lastLiveReverbWet > reverbWet {
                reverbWet = proc.lastLiveReverbWet
            }
            if proc.lastLiveStutterMix > 0.002 {
                repeaterMix = proc.lastLiveStutterMix
                repeaterSliceMs = proc.lastLiveStutterSliceMs
            }
            if abs(proc.lastLivePitch) > 0.05 {
                pitchSemitones = proc.lastLivePitch
                pitchEngaged = true
                if proc.pitchNode == nil {
                    if os_unfair_lock_trylock(&proc.controls.lock) {
                        if proc.controls.preparedPitchSr == proc.sampleRate &&
                            proc.controls.preparedPitchCh == proc.channels {
                            proc.pitchNode = proc.controls.preparedPitchNode
                        }
                        os_unfair_lock_unlock(&proc.controls.lock)
                    }
                }
            }
        }

        if hpHz != proc.appliedHpHz {
            proc.hp.configureHighPass(freq: Double(hpHz), sampleRate: proc.sampleRate)
            proc.appliedHpHz = hpHz
        }
        if lpHz != proc.appliedLpHz {
            proc.lp.configureLowPass(freq: Double(lpHz), sampleRate: proc.sampleRate)
            proc.appliedLpHz = lpHz
        }
        if abs(vocalCutDb - proc.appliedVocalCutDb) > 0.05 {
            proc.vocalBell.configurePeaking(freq: 2200.0, q: 1.1, gainDb: Double(vocalCutDb), sampleRate: proc.sampleRate)
            proc.appliedVocalCutDb = vocalCutDb
        }
        if abs(userBassDb - proc.appliedUserBassDb) > 0.05 {
            proc.userBass.configureShelf(highShelf: false, freq: 115.0, gainDb: Double(userBassDb), sampleRate: proc.sampleRate)
            proc.appliedUserBassDb = userBassDb
        }
        if abs(userMidDb - proc.appliedUserMidDb) > 0.05 {
            proc.userMid.configurePeaking(freq: 2000.0, q: 0.9, gainDb: Double(userMidDb), sampleRate: proc.sampleRate)
            proc.appliedUserMidDb = userMidDb
        }
        if abs(userTrebleDb - proc.appliedUserTrebleDb) > 0.05 {
            proc.userTreble.configureShelf(highShelf: true, freq: 8500.0, gainDb: Double(userTrebleDb), sampleRate: proc.sampleRate)
            proc.appliedUserTrebleDb = userTrebleDb
        }

        let buffers = UnsafeMutableAudioBufferListPointer(bufferListInOut)

        // Lightweight peak meter envelope for real-time 1px waveform (stride-8, zero allocations)
        if let firstBuf = buffers.first, let rawFirst = firstBuf.mData {
            let count = min(frames, Int(firstBuf.mDataByteSize) / MemoryLayout<Float>.size)
            if count > 0 {
                let p = rawFirst.assumingMemoryBound(to: Float.self)
                var peak: Float = 0
                var idx = 0
                while idx < count {
                    let a = abs(p[idx])
                    if a.isFinite && a > peak { peak = a }
                    idx += 8
                }
                if os_unfair_lock_trylock(&proc.liveFx.lock) {
                    let prev = proc.liveFx.meterLevel
                    proc.liveFx.meterLevel = peak > prev ? (prev * 0.35 + peak * 0.65) : (prev * 0.80 + peak * 0.20)
                    os_unfair_lock_unlock(&proc.liveFx.lock)
                }
            }
        }

        // 1) Signalsmith polyphonic harmonic key-lock pitch shift (only active when shift needed)
        if pitchEngaged, let pNode = proc.pitchNode {
            if !proc.wasPitchEngaged {
                pNode.reset()
                proc.wasPitchEngaged = true
            }
            pNode.setSemitones(pitchSemitones)
            if proc.isNonInterleaved {
                let count = min(buffers.count, 8)
                var valid = 0
                var safeFrames = frames
                for ch in 0..<count {
                    if let raw = buffers[ch].mData {
                        let cap = Int(buffers[ch].mDataByteSize) / MemoryLayout<Float>.size
                        safeFrames = min(safeFrames, cap)
                        proc.nonInterleavedPtrs[ch] = raw.assumingMemoryBound(to: Float.self)
                        valid += 1
                    } else {
                        proc.nonInterleavedPtrs[ch] = nil
                    }
                }
                if valid > 0 && safeFrames > 0 {
                    proc.nonInterleavedPtrs.withUnsafeMutableBufferPointer { ptrBuf in
                        if let base = ptrBuf.baseAddress {
                            pNode.processNonInterleaved(base, channelCount: Int32(valid), frames: Int32(safeFrames))
                        }
                    }
                    for ch in 0..<count {
                        guard let ptr = proc.nonInterleavedPtrs[ch] else { continue }
                        for i in 0..<safeFrames where !ptr[i].isFinite {
                            ptr[i] = 0
                        }
                    }
                }
            } else if let first = buffers.first, let raw = first.mData {
                let chCount = max(1, min(8, Int(first.mNumberChannels)))
                let totalFloats = Int(first.mDataByteSize) / MemoryLayout<Float>.size
                let nFrames = min(frames, totalFloats / chCount)
                if nFrames > 0 {
                    let ptr = raw.assumingMemoryBound(to: Float.self)
                    pNode.processInterleaved(ptr, channelCount: Int32(chCount), frames: Int32(nFrames))
                    for i in 0..<(nFrames * chCount) where !ptr[i].isFinite {
                        ptr[i] = 0
                    }
                }
            }
        } else if proc.wasPitchEngaged {
            proc.pitchNode?.reset()
            proc.wasPitchEngaged = false
        }

        let doHp = proc.hp.active
        let doLp = proc.lp.active
        let doVocal = proc.vocalBell.active
        let doTone = proc.userBass.active || proc.userMid.active || proc.userTreble.active
        let doEcho = echoWet > 0.002 || dryGain < 0.998 || proc.echo.active
        let doReverb = reverbWet > 0.002
        let doRepeater = repeaterMix > 0.002
        if !doEcho && proc.echo.active { proc.echo.reset() }
        if !doReverb && proc.reverb.active { proc.reverb.reset() }
        if !doRepeater { proc.repeater.reset() }
        if doReverb && !proc.reverb.active { proc.reverb.active = true }
        guard doHp || doLp || doVocal || doTone || doEcho || doReverb || doRepeater else { return }

        let sliceSamples = max(256, min(BeatRepeaterState.maxCap - 128, Int(Double(repeaterSliceMs) * proc.sampleRate / 1000.0)))
        if doEcho && !proc.echo.active { proc.echo.active = true }
        let delaySamples = max(64, min(StereoEchoState.maxDelay - 2, Int(Double(echoDelayMs) * proc.sampleRate / 1000.0)))
        let fbClamped = max(0, min(0.72, echoFeedback))

        if proc.isNonInterleaved {
            let count = min(buffers.count, 8)
            if doEcho || doReverb || doRepeater {
                var n = frames
                for ch in 0..<count {
                    if buffers[ch].mData != nil {
                        n = min(n, Int(buffers[ch].mDataByteSize) / MemoryLayout<Float>.size)
                    }
                }
                for i in 0..<n {
                    for ch in 0..<count {
                        guard let raw = buffers[ch].mData else { continue }
                        let ptr = raw.assumingMemoryBound(to: Float.self)
                        var s = ptr[i]
                        s = proc.repeater.processSample(s, ch: ch, mix: repeaterMix, sliceSamples: sliceSamples)
                        if proc.userBass.active { s = proc.userBass.processSample(s, ch: ch) }
                        if proc.userMid.active { s = proc.userMid.processSample(s, ch: ch) }
                        if proc.userTreble.active { s = proc.userTreble.processSample(s, ch: ch) }
                        if doHp { s = proc.hp.processSample(s, ch: ch) }
                        if doLp { s = proc.lp.processSample(s, ch: ch) }
                        if doVocal { s = proc.vocalBell.processSample(s, ch: ch) }
                        if doEcho {
                            s = proc.echo.processSample(s, ch: ch, dryGain: dryGain, wet: echoWet, delaySamples: delaySamples, feedback: fbClamped)
                        }
                        if doReverb {
                            s = proc.reverb.processSample(s, ch: ch, wet: reverbWet, decay: reverbDecay)
                        }
                        ptr[i] = s.isFinite ? s : 0
                    }
                    proc.repeater.advanceSample(engagedNow: doRepeater)
                    if doEcho { proc.echo.advanceSample() }
                }
            } else {
                var n = frames
                for ch in 0..<count {
                    guard let raw = buffers[ch].mData else { continue }
                    n = min(n, Int(buffers[ch].mDataByteSize) / MemoryLayout<Float>.size)
                    let ptr = raw.assumingMemoryBound(to: Float.self)
                    for i in 0..<n {
                        var s = ptr[i]
                        if proc.userBass.active { s = proc.userBass.processSample(s, ch: ch) }
                        if proc.userMid.active { s = proc.userMid.processSample(s, ch: ch) }
                        if proc.userTreble.active { s = proc.userTreble.processSample(s, ch: ch) }
                        if doHp { s = proc.hp.processSample(s, ch: ch) }
                        if doLp { s = proc.lp.processSample(s, ch: ch) }
                        if doVocal { s = proc.vocalBell.processSample(s, ch: ch) }
                        ptr[i] = s.isFinite ? s : 0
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
                    s = proc.repeater.processSample(s, ch: ch, mix: repeaterMix, sliceSamples: sliceSamples)
                    if proc.userBass.active { s = proc.userBass.processSample(s, ch: ch) }
                    if proc.userMid.active { s = proc.userMid.processSample(s, ch: ch) }
                    if proc.userTreble.active { s = proc.userTreble.processSample(s, ch: ch) }
                    if doHp { s = proc.hp.processSample(s, ch: ch) }
                    if doLp { s = proc.lp.processSample(s, ch: ch) }
                    if doVocal { s = proc.vocalBell.processSample(s, ch: ch) }
                    if doEcho {
                        s = proc.echo.processSample(s, ch: ch, dryGain: dryGain, wet: echoWet, delaySamples: delaySamples, feedback: fbClamped)
                    }
                    if doReverb {
                        s = proc.reverb.processSample(s, ch: ch, wet: reverbWet, decay: reverbDecay)
                    }
                    ptr[base + ch] = s.isFinite ? s : 0
                }
                proc.repeater.advanceSample(engagedNow: doRepeater)
                if doEcho { proc.echo.advanceSample() }
            }
        }
    }
}

private extension Float {
    var clamped01: Float { min(max(self, 0), 1) }
}
