import Accelerate
import Foundation
import UIKit
import InkMusic

/// On-device neural beat & downbeat tracker powered by CPJKU/beat_this (`beat_this_small.bin`, MIT)
/// accelerated via Apple `Accelerate` (`vDSP` + `cblas_sgemm` AMX matrix math) + Lily-ios onset phase alignment.
final class SwiftBeatTracker: NSObject, AudioBeatDriver {
    static let shared = SwiftBeatTracker()

    private static let sampleRate: Double = 22_050
    private static let fps: Double = 50
    private static let nfft = 1024
    private static let half = nfft / 2
    private static let hop = 441
    private static let mels = 128
    private static let chunkFrames = 1500
    private static let borderFrames = 6

    private let queue = DispatchQueue(label: "app.ink.music.beat", qos: .utility)
    private var weights: [String: [Float]]?
    private var transposedCache: [String: [Float]] = [:]
    private var loadAttempted = false

    private override init() {
        super.init()
        NotificationCenter.default.addObserver(
            forName: UIApplication.didReceiveMemoryWarningNotification,
            object: nil,
            queue: nil
        ) { [weak self] _ in
            self?.queue.async {
                self?.weights = nil
                self?.transposedCache.removeAll()
                self?.loadAttempted = false
            }
        }
    }

    private func modelURL() -> URL? {
        Bundle.main.url(forResource: "beat_this_small", withExtension: "bin")
    }

    func isReady() -> Bool {
        modelURL() != nil
    }

    func analyze(pcmData: Data, sampleRate: Int32, startMs: Int64) -> String? {
        let count = pcmData.count / MemoryLayout<Float>.stride
        guard count > Int(Self.sampleRate), sampleRate > 0 else { return nil }
        let inputSr = Double(sampleRate)
        let copied: [Float] = pcmData.withUnsafeBytes { raw in
            guard let base = raw.baseAddress else { return [] }
            let buf = UnsafeBufferPointer(start: base.assumingMemoryBound(to: Float.self), count: count)
            return Array(buf)
        }
        guard copied.count == count else { return nil }
        return queue.sync {
            guard ensureWeights() else { return nil }
            let mono22 = resampleTo22k(copied, from: inputSr)
            guard mono22.count >= Int(Self.sampleRate) * 8 else { return nil }
            guard let (beatLogits, downLogits) = inferLogits(mono22) else { return nil }
            let rawBeats = pickPeaks(beatLogits)
            guard rawBeats.count >= 8 else { return nil }
            let rawDowns = pickPeaks(downLogits).map { d in
                rawBeats.min(by: { abs($0 - d) < abs($1 - d) }) ?? d
            }
            let uniqueDowns = Array(Set(rawDowns)).sorted()
            guard var grid = fitGrid(beats: rawBeats, downs: uniqueDowns) else { return nil }

            // Lily-ios phase refinement: snap neural grid onto real audio transient peaks within ±40 ms
            if let refinedFirst = refinePhaseOnOnsets(mono22, periodSec: grid.period, firstSec: grid.first) {
                let shift = refinedFirst - grid.first
                grid = (grid.period, refinedFirst, grid.down + shift, grid.sure, grid.coverage)
            }

            let periodMs = grid.period * 1000.0
            let firstMs = Double(startMs) + grid.first * 1000.0
            let downMs = Double(startMs) + grid.down * 1000.0
            return "\(periodMs),\(firstMs),\(grid.sure),\(downMs),\(grid.coverage)"
        }
    }

    // MARK: - Weight Loading (BT01 float16 format)

    private func ensureWeights() -> Bool {
        if weights != nil { return true }
        if loadAttempted { return false }
        loadAttempted = true
        guard let url = modelURL(), let data = try? Data(contentsOf: url, options: .mappedIfSafe) else {
            return false
        }
        guard data.count >= 8 else { return false }
        let magic = String(data: data.subdata(in: 0..<4), encoding: .ascii)
        guard magic == "BT01" else { return false }

        var offset = 4
        func readInt32() -> Int? {
            guard offset + 4 <= data.count else { return nil }
            let v = data.withUnsafeBytes { raw -> Int32 in
                raw.loadUnaligned(fromByteOffset: offset, as: Int32.self)
            }
            offset += 4
            return Int(Int32(littleEndian: v))
        }

        guard let count = readInt32(), count > 0, count < 4096 else { return false }
        var loaded = [String: [Float]](minimumCapacity: count)
        for _ in 0..<count {
            guard let nameLen = readInt32(), nameLen > 0, offset + nameLen <= data.count else { return false }
            let nameData = data.subdata(in: offset..<(offset + nameLen))
            guard let name = String(data: nameData, encoding: .utf8) else { return false }
            offset += nameLen
            guard let ndim = readInt32(), ndim >= 0, ndim <= 8 else { return false }
            var total = 1
            for _ in 0..<ndim {
                guard let d = readInt32(), d > 0 else { return false }
                total *= d
            }
            let byteCount = total * 2
            guard offset + byteCount <= data.count else { return false }
            var floats = [Float](repeating: 0, count: total)
            data.withUnsafeBytes { raw in
                let base = raw.baseAddress!.advanced(by: offset).assumingMemoryBound(to: UInt16.self)
                for i in 0..<total {
                    floats[i] = halfToFloat(UInt16(littleEndian: base[i]))
                }
            }
            offset += byteCount
            loaded[name] = floats
        }
        weights = loaded
        transposedCache.removeAll()
        return true
    }

    @inline(__always)
    private func halfToFloat(_ h: UInt16) -> Float {
        let s = (h >> 15) & 1
        let e = (h >> 10) & 0x1F
        let m = h & 0x3FF
        let val: Float
        if e == 0 {
            val = Float(m) / 1024.0 * 6.1035156e-5
        } else if e == 31 {
            val = m == 0 ? Float.infinity : Float.nan
        } else {
            let bits = (UInt32(Int(e) - 15 + 127) << 23) | (UInt32(m) << 13)
            val = Float(bitPattern: bits)
        }
        return s == 1 ? -val : val
    }

    private func w(_ name: String) -> [Float]? {
        weights?[name]
    }

    /// Returns transposed matrix [in][out] cached once for fast cblas_sgemm.
    private func wt(_ name: String, outs: Int) -> [Float]? {
        if let hit = transposedCache[name] { return hit }
        guard let m = weights?[name], outs > 0, m.count % outs == 0 else { return nil }
        let ins = m.count / outs
        var out = [Float](repeating: 0, count: m.count)
        vDSP_mtrans(m, 1, &out, 1, vDSP_Length(ins), vDSP_Length(outs))
        transposedCache[name] = out
        return out
    }

    // MARK: - Resampling & Log-Mel Spectrogram (vDSP accelerated)

    private func resampleTo22k(_ x: [Float], from rate: Double) -> [Float] {
        if abs(rate - Self.sampleRate) < 1.0 { return x }
        let step = rate / Self.sampleRate
        let n = Int(Double(x.count) / step)
        guard n > 0 else { return [] }
        let src: [Float]
        if rate > Self.sampleRate {
            let fc = 0.5 / step * 0.95
            let halfTap = 16
            var h = [Float](repeating: 0, count: 2 * halfTap + 1)
            for i in 0..<h.count {
                let k = i - halfTap
                let s = k == 0 ? 2.0 * fc : sin(2.0 * .pi * fc * Double(k)) / (.pi * Double(k))
                h[i] = Float(s * (0.54 - 0.46 * cos(2.0 * .pi * Double(i) / Double(2 * halfTap))))
            }
            var hSum: Float = 0
            vDSP_sve(h, 1, &hSum, vDSP_Length(h.count))
            if hSum > 0 { vDSP_vsdiv(h, 1, &hSum, &h, 1, vDSP_Length(h.count)) }
            var filtered = [Float](repeating: 0, count: x.count)
            for i in 0..<x.count {
                var a: Float = 0
                for k in 0..<h.count {
                    let j = i + k - halfTap
                    if j >= 0 && j < x.count { a += x[j] * h[k] }
                }
                filtered[i] = a
            }
            src = filtered
        } else {
            src = x
        }
        var out = [Float](repeating: 0, count: n)
        for i in 0..<n {
            let t = Double(i) * step
            let j = min(Int(t), src.count - 1)
            let f = Float(t - Double(j))
            let a = src[j]
            let b = src[min(j + 1, src.count - 1)]
            out[i] = a + (b - a) * f
        }
        return out
    }

    private static let sharedFFT: FFTSetup? = vDSP_create_fftsetup(10, FFTRadix(kFFTRadix2))

    private static let hannWindow: [Float] = {
        let norm = Float(2.0 * Double(nfft).squareRoot())
        return (0..<nfft).map { i in
            Float(0.5 - 0.5 * cos(2.0 * .pi * Double(i) / Double(nfft))) / norm
        }
    }()

    private static let melBank: (bins: [Int], counts: [Int], offsets: [Int], weights: [Float]) = {
        let logStep = log(6.4) / 27.0
        func mel(_ hz: Double) -> Double { hz < 1000.0 ? hz * 3.0 / 200.0 : 15.0 + log(hz / 1000.0) / logStep }
        func hz(_ m: Double) -> Double { m < 15.0 ? m * 200.0 / 3.0 : 1000.0 * exp(logStep * (m - 15.0)) }
        let lo = mel(30.0)
        let hi = mel(11_000.0)
        let pts = (0...(mels + 1)).map { hz(lo + (hi - lo) * Double($0) / Double(mels + 1)) }
        var bins = [Int]()
        var counts = [Int]()
        var offsets = [Int]()
        var w = [Float]()
        let totalBins = half + 1
        for m in 0..<mels {
            let (left, centre, right) = (pts[m], pts[m + 1], pts[m + 2])
            var first = -1
            var cnt = 0
            let off = w.count
            for b in 0..<totalBins {
                let fr = Double(b) * (sampleRate / 2.0) / Double(half)
                let down = (fr - left) / (centre - left)
                let up = (right - fr) / (right - centre)
                let val = Float(max(0.0, min(down, up)))
                if val > 0 {
                    if first < 0 { first = b }
                    cnt += 1
                    w.append(val)
                } else if first >= 0 {
                    break
                }
            }
            bins.append(max(0, first))
            counts.append(cnt)
            offsets.append(off)
        }
        return (bins, counts, offsets, w)
    }()

    private func computeSpect(_ x: [Float]) -> [Float] {
        guard let fft = Self.sharedFFT else { return [] }
        let frames = 1 + x.count / Self.hop
        var out = [Float](repeating: 0, count: frames * Self.mels)
        var frameBuf = [Float](repeating: 0, count: Self.nfft)
        var real = [Float](repeating: 0, count: Self.half)
        var imag = [Float](repeating: 0, count: Self.half)
        var mags = [Float](repeating: 0, count: Self.half + 1)
        let win = Self.hannWindow
        let bank = Self.melBank

        for t in 0..<frames {
            let c = t * Self.hop - Self.half
            for i in 0..<Self.nfft {
                var j = c + i
                if x.count > 1 {
                    while j < 0 || j >= x.count {
                        j = j < 0 ? -j : 2 * (x.count - 1) - j
                    }
                } else {
                    j = 0
                }
                frameBuf[i] = x.isEmpty ? 0 : x[j] * win[i]
            }
            real.withUnsafeMutableBufferPointer { rBuf in
                imag.withUnsafeMutableBufferPointer { iBuf in
                    var split = DSPSplitComplex(realp: rBuf.baseAddress!, imagp: iBuf.baseAddress!)
                    frameBuf.withUnsafeBufferPointer { fBuf in
                        fBuf.baseAddress!.withMemoryRebound(to: DSPComplex.self, capacity: Self.half) { cPtr in
                            vDSP_ctoz(cPtr, 2, &split, 1, vDSP_Length(Self.half))
                        }
                    }
                    vDSP_fft_zrip(fft, &split, 1, 10, FFTDirection(kFFTDirection_Forward))
                    let dc = abs(rBuf[0])
                    let nyq = abs(iBuf[0])
                    vDSP_zvabs(&split, 1, &mags, 1, vDSP_Length(Self.half))
                    mags[0] = dc
                    mags[Self.half] = nyq
                }
            }
            let rowOff = t * Self.mels
            mags.withUnsafeBufferPointer { mPtr in
                bank.weights.withUnsafeBufferPointer { wPtr in
                    for m in 0..<Self.mels {
                        let cnt = bank.counts[m]
                        if cnt == 0 { continue }
                        var sum: Float = 0
                        vDSP_dotpr(mPtr.baseAddress! + bank.bins[m], 1, wPtr.baseAddress! + bank.offsets[m], 1, &sum, vDSP_Length(cnt))
                        out[rowOff + m] = sum
                    }
                }
            }
        }
        var scale: Float = 1000.0
        var n = Int32(out.count)
        var scaled = [Float](repeating: 0, count: out.count)
        vDSP_vsmul(out, 1, &scale, &scaled, 1, vDSP_Length(out.count))
        var logged = [Float](repeating: 0, count: out.count)
        vvlog1pf(&logged, scaled, &n)
        return logged
    }

    // MARK: - Model Forward Pass (cblas_sgemm accelerated)

    private func inferLogits(_ mono: [Float]) -> ([Float], [Float])? {
        let spect = computeSpect(mono)
        let total = spect.count / Self.mels
        guard total > 0 else { return nil }
        var beat = [Float](repeating: -1000, count: total)
        var down = [Float](repeating: -1000, count: total)
        if total <= Self.chunkFrames {
            guard let (b, d) = forward(spect: spect, startFrame: 0, count: total) else { return nil }
            return (b, d)
        }
        var starts = [Int]()
        var st = -Self.borderFrames
        while st < total - Self.borderFrames {
            starts.append(st)
            st += Self.chunkFrames - 2 * Self.borderFrames
        }
        starts[starts.count - 1] = total - (Self.chunkFrames - Self.borderFrames)
        for start in starts.reversed() {
            let a = max(start, 0)
            let e = min(start + Self.chunkFrames, total)
            let padL = max(0, -start)
            let padR = max(0, min(Self.borderFrames, start + Self.chunkFrames - total))
            let rowsCount = padL + (e - a) + padR
            var chunk = [Float](repeating: 0, count: rowsCount * Self.mels)
            spect.withUnsafeBufferPointer { src in
                chunk.withUnsafeMutableBufferPointer { dst in
                    for i in 0..<(e - a) {
                        (dst.baseAddress! + (padL + i) * Self.mels).initialize(
                            from: src.baseAddress! + (a + i) * Self.mels,
                            count: Self.mels
                        )
                    }
                }
            }
            guard let (b, d) = forward(spect: chunk, startFrame: 0, count: rowsCount) else { return nil }
            for i in Self.borderFrames..<(rowsCount - Self.borderFrames) {
                let t = start + i
                if t >= 0 && t < total {
                    beat[t] = b[i]
                    down[t] = d[i]
                }
            }
        }
        return (beat, down)
    }

    private func forward(spect: [Float], startFrame: Int, count T: Int) -> ([Float], [Float])? {
        guard let bnM = w("frontend.stem.bn1d.running_mean"),
              let bnV = w("frontend.stem.bn1d.running_var"),
              let bnW = w("frontend.stem.bn1d.weight"),
              let bnB = w("frontend.stem.bn1d.bias"),
              let stemCw = w("frontend.stem.conv2d.weight") else { return nil }

        // x0: [MELS][T]
        var x0 = [Float](repeating: 0, count: Self.mels * T)
        for m in 0..<Self.mels {
            let k = bnW[m] / sqrt(bnV[m] + 1e-5)
            let mean = bnM[m]
            let bias = bnB[m]
            let rowOff = m * T
            for t in 0..<T {
                x0[rowOff + t] = (spect[(startFrame + t) * Self.mels + m] - mean) * k + bias
            }
        }

        let C_init = 32
        var C = C_init
        var F = Self.mels / 4
        let stemKey = "frontend.stem.conv2d.wp"
        let stemWp: [Float]
        if let hit = transposedCache[stemKey] {
            stemWp = hit
        } else {
            var built = [Float](repeating: 0, count: 12 * C_init)
            for c in 0..<C_init {
                for kf in 0..<4 {
                    for kt in 0..<3 {
                        built[(kf * 3 + kt) * C_init + c] = stemCw[(c * 4 + kf) * 3 + kt]
                    }
                }
            }
            transposedCache[stemKey] = built
            stemWp = built
        }
        var stemCol = [Float](repeating: 0, count: F * T * 12)
        for f in 0..<F {
            for t in 0..<T {
                let dstBase = (f * T + t) * 12
                for kf in 0..<4 {
                    let rOff = (f * 4 + kf) * T
                    for kt in 0..<3 {
                        let tt = t + kt - 1
                        if tt >= 0 && tt < T {
                            stemCol[dstBase + kf * 3 + kt] = x0[rOff + tt]
                        }
                    }
                }
            }
        }
        var x = [Float](repeating: 0, count: F * T * C) // [f][t][c]
        gemm(M: F * T, N: C, K: 12, A: stemCol, aOff: 0, B: stemWp, C: &x, cOff: 0)
        guard bnGelu(&x, C: C, prefix: "frontend.stem.bn2d") else { return nil }

        for blk in 0..<3 {
            let p = "frontend.blocks.\(blk).partial."
            guard let aF = attnW(p + "attnF", C: C),
                  let fF = ffW(p + "ffF", C: C),
                  let aT = attnW(p + "attnT", C: C),
                  let fT = ffW(p + "ffT", C: C) else { return nil }

            // Across frequencies: each frame is sequence of F tokens
            var seq = [Float](repeating: 0, count: F * C)
            for t in 0..<T {
                for f in 0..<F {
                    let srcOff = (f * T + t) * C
                    let dstOff = f * C
                    for c in 0..<C { seq[dstOff + c] = x[srcOff + c] }
                }
                runLayer(&seq, offset: 0, L: F, C: C, a: aF, f: fF)
                for f in 0..<F {
                    let dstOff = (f * T + t) * C
                    let srcOff = f * C
                    for c in 0..<C { x[dstOff + c] = seq[srcOff + c] }
                }
            }

            // Across time: each frequency is sequence of T tokens
            for f in 0..<F {
                runLayer(&x, offset: f * T * C, L: T, C: C, a: aT, f: fT)
            }

            // Downsample Conv2D [2C][C][2][3] via im2col + cblas_sgemm
            guard let cw = w("frontend.blocks.\(blk).conv2d.weight") else { return nil }
            let Co = 2 * C
            let Fo = F / 2
            let wpKey = "frontend.blocks.\(blk).conv2d.wp"
            let wp: [Float]
            if let hit = transposedCache[wpKey] {
                wp = hit
            } else {
                var built = [Float](repeating: 0, count: 6 * C * Co)
                for co in 0..<Co {
                    for ci in 0..<C {
                        for kf in 0..<2 {
                            for kt in 0..<3 {
                                built[((kf * 3 + kt) * C + ci) * Co + co] = cw[((co * C + ci) * 2 + kf) * 3 + kt]
                            }
                        }
                    }
                }
                transposedCache[wpKey] = built
                wp = built
            }

            let patchDim = 6 * C
            let patches = Fo * T
            var col = [Float](repeating: 0, count: patches * patchDim)
            for fo in 0..<Fo {
                for t in 0..<T {
                    let cBase = (fo * T + t) * patchDim
                    for kf in 0..<2 {
                        let fi = fo * 2 + kf
                        for kt in 0..<3 {
                            let tt = t + kt - 1
                            if tt >= 0 && tt < T {
                                let srcOff = (fi * T + tt) * C
                                let dstOff = cBase + (kf * 3 + kt) * C
                                for ci in 0..<C { col[dstOff + ci] = x[srcOff + ci] }
                            }
                        }
                    }
                }
            }
            var y = [Float](repeating: 0, count: patches * Co)
            gemm(M: patches, N: Co, K: patchDim, A: col, aOff: 0, B: wp, C: &y, cOff: 0)
            x = y
            C = Co
            F = Fo
            guard bnGelu(&x, C: C, prefix: "frontend.blocks.\(blk).norm") else { return nil }
        }

        // Linear projection [T][C*F] -> [T][128]
        let D = 128
        guard let lw = wt("frontend.linear.weight", outs: D),
              let lb = w("frontend.linear.bias") else { return nil }
        var cf = [Float](repeating: 0, count: T * C * F)
        for t in 0..<T {
            let base = t * C * F
            for c in 0..<C {
                for f in 0..<F {
                    cf[base + c * F + f] = x[(f * T + t) * C + c]
                }
            }
        }
        var h = [Float](repeating: 0, count: T * D)
        gemm(M: T, N: D, K: C * F, A: cf, aOff: 0, B: lw, C: &h, cOff: 0, bias: lb)

        for l in 0..<6 {
            let p = "transformer_blocks.layers.\(l)."
            guard let a = attnW(p + "0", C: D), let f = ffW(p + "1", C: D) else { return nil }
            runLayer(&h, offset: 0, L: T, C: D, a: a, f: f)
        }

        guard let normGamma = w("transformer_blocks.norm.gamma"),
              let hw = w("task_heads.beat_downbeat_lin.weight"),
              let hb = w("task_heads.beat_downbeat_lin.bias") else { return nil }
        rmsNorm(&h, offset: 0, L: T, C: D, gamma: normGamma)

        var beat = [Float](repeating: 0, count: T)
        var down = [Float](repeating: 0, count: T)
        for t in 0..<T {
            var b = hb[0]
            var d = hb[1]
            let off = t * D
            for i in 0..<D {
                let hv = h[off + i]
                b += hw[i] * hv
                d += hw[D + i] * hv
            }
            beat[t] = b + d
            down[t] = d
        }
        return (beat, down)
    }

    private struct AttnW {
        let gamma: [Float]
        let qkv: [Float]
        let gates: [Float]
        let gb: [Float]
        let out: [Float]
        let freqs: [Float]
    }

    private struct FfW {
        let gamma: [Float]
        let w1: [Float]
        let b1: [Float]
        let w2: [Float]
        let b2: [Float]
    }

    private func attnW(_ p: String, C: Int) -> AttnW? {
        guard let gamma = w("\(p).norm.gamma"),
              let qkv = wt("\(p).to_qkv.weight", outs: 3 * C),
              let gates = wt("\(p).to_gates.weight", outs: C / 32),
              let gb = w("\(p).to_gates.bias"),
              let out = wt("\(p).to_out.0.weight", outs: C),
              let freqs = w("\(p).rotary_embed.freqs") else { return nil }
        return AttnW(gamma: gamma, qkv: qkv, gates: gates, gb: gb, out: out, freqs: freqs)
    }

    private func ffW(_ p: String, C: Int) -> FfW? {
        guard let gamma = w("\(p).net.0.gamma"),
              let w1 = wt("\(p).net.1.weight", outs: 4 * C),
              let b1 = w("\(p).net.1.bias"),
              let w2 = wt("\(p).net.4.weight", outs: C),
              let b2 = w("\(p).net.4.bias") else { return nil }
        return FfW(gamma: gamma, w1: w1, b1: b1, w2: w2, b2: b2)
    }

    @inline(__always)
    private func gemm(
        M: Int, N: Int, K: Int,
        A: [Float], aOff: Int,
        B: [Float],
        C: inout [Float], cOff: Int,
        bias: [Float]? = nil
    ) {
        if let bias {
            for r in 0..<M {
                let dst = cOff + r * N
                for c in 0..<N { C[dst + c] = bias[c] }
            }
        }
        let beta: Float = bias != nil ? 1.0 : 0.0
        A.withUnsafeBufferPointer { aPtr in
            B.withUnsafeBufferPointer { bPtr in
                C.withUnsafeMutableBufferPointer { cPtr in
                    cblas_sgemm(
                        CblasRowMajor, CblasNoTrans, CblasNoTrans,
                        Int32(M), Int32(N), Int32(K),
                        1.0,
                        aPtr.baseAddress! + aOff, Int32(K),
                        bPtr.baseAddress!, Int32(N),
                        beta,
                        cPtr.baseAddress! + cOff, Int32(N)
                    )
                }
            }
        }
    }

    private func bnGelu(_ x: inout [Float], C: Int, prefix p: String) -> Bool {
        guard let m = w("\(p).running_mean"),
              let v = w("\(p).running_var"),
              let g = w("\(p).weight"),
              let b = w("\(p).bias") else { return false }
        let k = (0..<C).map { g[$0] / sqrt(v[$0] + 1e-5) }
        let n = x.count / C
        for i in 0..<n {
            let o = i * C
            for c in 0..<C {
                x[o + c] = (x[o + c] - m[c]) * k[c] + b[c]
            }
        }
        geluInPlace(&x)
        return true
    }

    private func rmsNorm(_ x: inout [Float], offset: Int, L: Int, C: Int, gamma: [Float]) {
        let sc = sqrt(Float(C))
        x.withUnsafeMutableBufferPointer { ptr in
            guard let base = ptr.baseAddress else { return }
            for n in 0..<L {
                let xo = offset + n * C
                var ss: Float = 0
                vDSP_svesq(base + xo, 1, &ss, vDSP_Length(C))
                let k = sc / max(sqrt(ss), 1e-12)
                for c in 0..<C { base[xo + c] = base[xo + c] * k * gamma[c] }
            }
        }
    }

    private func runLayer(_ x: inout [Float], offset: Int, L: Int, C: Int, a: AttnW, f: FfW) {
        let H = C / 32
        let D = 32
        var xn = [Float](repeating: 0, count: L * C)
        let sc0 = sqrt(Float(C))
        x.withUnsafeBufferPointer { xPtr in
            for n in 0..<L {
                let xo = offset + n * C
                let yo = n * C
                var ss: Float = 0
                vDSP_svesq(xPtr.baseAddress! + xo, 1, &ss, vDSP_Length(C))
                let k = sc0 / max(sqrt(ss), 1e-12)
                for c in 0..<C { xn[yo + c] = xPtr[xo + c] * k * a.gamma[c] }
            }
        }

        var qkv = [Float](repeating: 0, count: L * 3 * C)
        gemm(M: L, N: 3 * C, K: C, A: xn, aOff: 0, B: a.qkv, C: &qkv, cOff: 0)

        var gates = [Float](repeating: 0, count: L * H)
        gemm(M: L, N: H, K: C, A: xn, aOff: 0, B: a.gates, C: &gates, cOff: 0, bias: a.gb)
        for i in 0..<gates.count {
            gates[i] = 1.0 / (1.0 + exp(-gates[i]))
        }

        var q = [Float](repeating: 0, count: H * L * D)
        var k = [Float](repeating: 0, count: H * L * D)
        var v = [Float](repeating: 0, count: H * L * D)
        for n in 0..<L {
            let qkvOff = n * 3 * C
            for hh in 0..<H {
                let b = hh * D
                let dst = (hh * L + n) * D
                for i in 0..<(D / 2) {
                    let th = Float(n) * a.freqs[i]
                    let cs = cos(th)
                    let sn = sin(th)
                    let q0 = qkv[qkvOff + b + 2 * i]
                    let q1 = qkv[qkvOff + b + 2 * i + 1]
                    q[dst + 2 * i] = q0 * cs - q1 * sn
                    q[dst + 2 * i + 1] = q1 * cs + q0 * sn
                    let k0 = qkv[qkvOff + C + b + 2 * i]
                    let k1 = qkv[qkvOff + C + b + 2 * i + 1]
                    k[dst + 2 * i] = k0 * cs - k1 * sn
                    k[dst + 2 * i + 1] = k1 * cs + k0 * sn
                }
                for d in 0..<D {
                    v[dst + d] = qkv[qkvOff + 2 * C + b + d]
                }
            }
        }

        let scale = 1.0 / sqrt(Float(D))
        var scores = [Float](repeating: 0, count: L * L)
        var rowShift = [Float](repeating: 0, count: L)
        var rowExp = [Float](repeating: 0, count: L)
        var rowN = Int32(L)
        var headOut = [Float](repeating: 0, count: L * D)
        var att = [Float](repeating: 0, count: L * C)

        q.withUnsafeBufferPointer { qPtr in
            k.withUnsafeBufferPointer { kPtr in
                v.withUnsafeBufferPointer { vPtr in
                    for hh in 0..<H {
                        let hBase = hh * L * D
                        scores.withUnsafeMutableBufferPointer { sPtr in
                            cblas_sgemm(
                                CblasRowMajor, CblasNoTrans, CblasTrans,
                                Int32(L), Int32(L), Int32(D),
                                scale,
                                qPtr.baseAddress! + hBase, Int32(D),
                                kPtr.baseAddress! + hBase, Int32(D),
                                0.0,
                                sPtr.baseAddress!, Int32(L)
                            )
                        }
                        scores.withUnsafeMutableBufferPointer { sPtr in
                            rowShift.withUnsafeMutableBufferPointer { shPtr in
                                rowExp.withUnsafeMutableBufferPointer { exPtr in
                                    let sBase = sPtr.baseAddress!
                                    let shBase = shPtr.baseAddress!
                                    let exBase = exPtr.baseAddress!
                                    for r in 0..<L {
                                        let rowPtr = sBase + r * L
                                        var mx: Float = 0
                                        vDSP_maxv(rowPtr, 1, &mx, vDSP_Length(L))
                                        var negMx = -mx
                                        vDSP_vsadd(rowPtr, 1, &negMx, shBase, 1, vDSP_Length(L))
                                        vvexpf(exBase, shBase, &rowN)
                                        var sum: Float = 0
                                        vDSP_sve(exBase, 1, &sum, vDSP_Length(L))
                                        var g = gates[r * H + hh] / max(sum, 1e-12)
                                        vDSP_vsmul(exBase, 1, &g, rowPtr, 1, vDSP_Length(L))
                                    }
                                }
                            }
                        }
                        scores.withUnsafeBufferPointer { sPtr in
                            headOut.withUnsafeMutableBufferPointer { oPtr in
                                cblas_sgemm(
                                    CblasRowMajor, CblasNoTrans, CblasNoTrans,
                                    Int32(L), Int32(D), Int32(L),
                                    1.0,
                                    sPtr.baseAddress!, Int32(L),
                                    vPtr.baseAddress! + hBase, Int32(D),
                                    0.0,
                                    oPtr.baseAddress!, Int32(D)
                                )
                            }
                        }
                        for r in 0..<L {
                            let src = r * D
                            let dst = r * C + hh * D
                            for d in 0..<D { att[dst + d] = headOut[src + d] }
                        }
                    }
                }
            }
        }

        var outProj = [Float](repeating: 0, count: L * C)
        gemm(M: L, N: C, K: C, A: att, aOff: 0, B: a.out, C: &outProj, cOff: 0)
        for n in 0..<L {
            let xo = offset + n * C
            let yo = n * C
            for c in 0..<C { x[xo + c] += outProj[yo + c] }
        }

        x.withUnsafeBufferPointer { xPtr in
            for n in 0..<L {
                let xo = offset + n * C
                let yo = n * C
                var ss: Float = 0
                vDSP_svesq(xPtr.baseAddress! + xo, 1, &ss, vDSP_Length(C))
                let k = sc0 / max(sqrt(ss), 1e-12)
                for c in 0..<C { xn[yo + c] = xPtr[xo + c] * k * f.gamma[c] }
            }
        }

        var hid = [Float](repeating: 0, count: L * 4 * C)
        gemm(M: L, N: 4 * C, K: C, A: xn, aOff: 0, B: f.w1, C: &hid, cOff: 0, bias: f.b1)
        geluInPlace(&hid)
        gemm(M: L, N: C, K: 4 * C, A: hid, aOff: 0, B: f.w2, C: &outProj, cOff: 0, bias: f.b2)
        for n in 0..<L {
            let xo = offset + n * C
            let yo = n * C
            for c in 0..<C { x[xo + c] += outProj[yo + c] }
        }
    }

    private func geluInPlace(_ arr: inout [Float]) {
        let count = arr.count
        guard count > 0 else { return }
        var negZ2 = [Float](repeating: 0, count: count)
        var expZ2 = [Float](repeating: 0, count: count)
        let invSqrt2: Float = 1.0 / 1.4142135
        arr.withUnsafeBufferPointer { src in
            negZ2.withUnsafeMutableBufferPointer { dst in
                for i in 0..<count {
                    let z = abs(src[i]) * invSqrt2
                    dst[i] = -(z * z)
                }
            }
        }
        var n = Int32(count)
        vvexpf(&expZ2, negZ2, &n)
        for i in 0..<count {
            let x = arr[i]
            let z = abs(x) * invSqrt2
            let t = 1.0 / (1.0 + 0.3275911 * z)
            let e = 1.0 - (((((1.0614054 * t - 1.4531521) * t) + 1.4214138) * t - 0.28449672) * t + 0.2548296) * t * expZ2[i]
            let erf = x < 0 ? -e : e
            arr[i] = 0.5 * x * (1.0 + erf)
        }
    }

    @inline(__always)
    private func gelu(_ x: Float) -> Float {
        let z = abs(x) / 1.4142135
        let t = 1.0 / (1.0 + 0.3275911 * z)
        let e = 1.0 - (((((1.0614054 * t - 1.4531521) * t) + 1.4214138) * t - 0.28449672) * t + 0.2548296) * t * exp(-z * z)
        let erf = x < 0 ? -e : e
        return 0.5 * x * (1.0 + erf)
    }

    // MARK: - Peak Picking, Grid Fitting, and Lily-ios Onset Phase Refinement

    private func pickPeaks(_ logits: [Float]) -> [Double] {
        var idx = [Int]()
        for t in 0..<logits.count {
            if logits[t] <= 0 { continue }
            var top = true
            let lo = max(0, t - 3)
            let hi = min(logits.count - 1, t + 3)
            for j in lo...hi where logits[j] > logits[t] {
                top = false
                break
            }
            if top { idx.append(t) }
        }
        var out = [Double]()
        var i = 0
        while i < idx.count {
            var p = Double(idx[i])
            var c = 1
            var last = idx[i]
            while i + 1 < idx.count && idx[i + 1] - last <= 1 {
                i += 1
                c += 1
                p += (Double(idx[i]) - p) / Double(c)
                last = idx[i]
            }
            out.append(p / Self.fps)
            i += 1
        }
        return out
    }

    private func fitGrid(beats b: [Double], downs: [Double]) -> (period: Double, first: Double, down: Double, sure: Double, coverage: Double)? {
        guard b.count >= 8 else { return nil }
        let iois = (1..<b.count).map { b[$0] - b[$0 - 1] }.sorted()
        var p = iois[iois.count / 2]
        guard p > 0.25 && p <= 1.5 else { return nil }
        var a = b[0]
        var keep = Array(b.indices)
        for _ in 0..<3 {
            let ks = keep.map { Double(( (b[$0] - a) / p ).rounded()) }
            let ts = keep.map { b[$0] }
            let n = Double(ks.count)
            let mk = ks.reduce(0, +) / n
            let mt = ts.reduce(0, +) / n
            var num = 0.0
            var den = 0.0
            for i in 0..<ks.count {
                num += (ks[i] - mk) * (ts[i] - mt)
                den += (ks[i] - mk) * (ks[i] - mk)
            }
            if den > 0 {
                p = num / den
                a = mt - p * mk
            }
            keep = b.indices.filter {
                let k = ((b[$0] - a) / p).rounded()
                return abs(b[$0] - (a + k * p)) <= 0.1 * p
            }
            guard keep.count >= 4 else { return nil }
        }
        let ks = Array(Set(keep.map { Int(((b[$0] - a) / p).rounded()) })).sorted()
        guard let k0 = ks.first, let k1 = ks.last else { return nil }
        let onGrid = Double(keep.count) / Double(b.count)
        let coverage = Double(ks.count) / Double(k1 - k0 + 1)
        let q = min(onGrid, coverage)
        let sure = (q >= 0.7 && ks.count >= 12) ? (3.5 + 3.0 * (q - 0.7) / 0.3) : (2.5 * 0.95 * q / 0.7)
        var votes = [0, 0, 0, 0]
        for d in downs {
            let k = Int(((d - a) / p).rounded())
            if abs(d - (a + Double(k) * p)) <= 0.15 * p {
                let slot = ((k - k0) % 4 + 4) % 4
                votes[slot] += 1
            }
        }
        let phase = votes.indices.max(by: { votes[$0] < votes[$1] }) ?? 0
        return (p, a + Double(k0) * p, a + Double(k0 + phase) * p, sure, coverage)
    }

    /// Lily-ios phase refinement: shifts neural grid by up to ±40 ms to lock onto real transient peaks.
    private func refinePhaseOnOnsets(_ mono: [Float], periodSec: Double, firstSec: Double) -> Double? {
        let hopS = 220 // ~10 ms steps (100 fps)
        let n = mono.count / hopS
        guard n > 50 else { return nil }
        var env = [Float](repeating: 0, count: n)
        for i in 0..<n {
            let off = i * hopS
            var s: Float = 0
            mono.withUnsafeBufferPointer { ptr in
                vDSP_svesq(ptr.baseAddress! + off, 1, &s, vDSP_Length(hopS))
            }
            env[i] = log10(max(s / Float(hopS), 1e-10))
        }
        var onset = [Float](repeating: 0, count: n)
        for i in 1..<n {
            onset[i] = max(0, env[i] - env[i - 1])
        }
        let stepSec = Double(hopS) / Self.sampleRate
        let maxShift = 0.040
        var bestScore = -1.0
        var bestShift = 0.0
        var totalScore = 0.0
        var probes = 0
        var sh = -maxShift
        while sh <= maxShift + 1e-6 {
            var sc = 0.0
            var t = firstSec + sh
            while t < 0 { t += periodSec }
            while t < Double(n) * stepSec {
                let idx = Int((t / stepSec).rounded())
                if idx >= 0 && idx < n { sc += Double(onset[idx]) }
                t += periodSec
            }
            totalScore += sc
            probes += 1
            if sc > bestScore {
                bestScore = sc
                bestShift = sh
            }
            sh += 0.004
        }
        guard probes > 0 else { return nil }
        let mean = totalScore / Double(probes)
        guard mean > 0 && bestScore > 1.35 * mean else { return nil }
        return firstSec + bestShift
    }
}
