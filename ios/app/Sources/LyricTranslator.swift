import Foundation
import NaturalLanguage
import SwiftUI
import InkMusic

#if canImport(Translation)
import Translation
#endif

#if canImport(FoundationModels)
import FoundationModels
#endif

final class SwiftLyricTranslator: NSObject, ObservableObject, LyricTranslationDriver {
    static let shared = SwiftLyricTranslator()

    @Published var translationConfigBox: Any?

    private let workLock = NSLock()
    private let pendingLock = NSLock()
    private var pendingLines: [String]?
    private var pendingResult: [String]?
    private var pendingSemaphore: DispatchSemaphore?

    func toTraditionalChinese(text: String) -> String {
        let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return "" }
        return (trimmed as NSString).applyingTransform(StringTransform("Simplified-Traditional"), reverse: false) ?? trimmed
    }

    func translateLyrics(title: String, artist: String, lines: [String], allowModel: Bool) -> [String]? {
        guard allowModel, !lines.isEmpty, !Thread.isMainThread else { return nil }
        if isChineseLyrics(lines) { return nil }

        workLock.lock()
        defer { workLock.unlock() }

        var result = Array(repeating: "", count: lines.count)

        #if canImport(FoundationModels)
        if #available(iOS 26.0, *) {
            if let poetic = translateWithFoundationModels(title: title, artist: artist, lines: lines) {
                for i in lines.indices {
                    let candidate = poetic[i]
                    if !candidate.isEmpty && !isBlockedOrCensored(candidate, original: lines[i]) {
                        result[i] = candidate
                    }
                }
            }
        }
        #endif

        // Fill any missing, guardrail-blocked, or censored lines via Apple Translation (uncensored direct NMT)
        let missingIndices = lines.indices.filter { result[$0].isEmpty && !lines[$0].trimmingCharacters(in: .whitespacesAndNewlines).isEmpty }
        if !missingIndices.isEmpty {
            #if canImport(Translation)
            if #available(iOS 18.0, *) {
                let missingTexts = missingIndices.map { lines[$0] }
                if let translatedMissing = translateWithSystemTranslation(lines: missingTexts, fullContext: lines) {
                    for (j, origIdx) in missingIndices.enumerated() where j < translatedMissing.count {
                        let t = translatedMissing[j]
                        if !t.isEmpty {
                            result[origIdx] = t
                        }
                    }
                }
            }
            #endif
        }

        return result.contains(where: { !$0.isEmpty }) ? result : nil
    }

    private func isBlockedOrCensored(_ translated: String, original: String) -> Bool {
        let lower = translated.lowercased()
        let refusals = [
            "cannot translate", "can't translate", "unable to translate",
            "cannot fulfill", "can't assist", "cannot assist",
            "against my", "violates", "inappropriate content", "explicit content",
            "i'm unable", "i am unable",
            "無法翻譯", "不能翻譯", "無法協助", "拒絕翻譯", "不適合翻譯", "包含露骨", "違反"
        ]
        if refusals.contains(where: { lower.contains($0) }) {
            return true
        }
        if !original.contains("*") && (translated.contains("**") || translated.contains("＊＊") || translated.contains("██")) {
            return true
        }
        return false
    }

    private func isChineseLyrics(_ lines: [String]) -> Bool {
        let joined = lines.joined(separator: "\n")
        var cjk = 0
        var kanaOrHangul = 0
        var latin = 0
        for scalar in joined.unicodeScalars {
            let v = scalar.value
            if (0x3040...0x30FF).contains(v) || (0xAC00...0xD7AF).contains(v) || (0x1100...0x11FF).contains(v) {
                kanaOrHangul += 1
            } else if (0x4E00...0x9FFF).contains(v) || (0x3400...0x4DBF).contains(v) {
                cjk += 1
            } else if (65...90).contains(v) || (97...122).contains(v) {
                latin += 1
            }
        }
        if kanaOrHangul > 0 { return false }
        return cjk >= 4 && cjk * 10 >= (cjk + latin) * 4
    }

    // MARK: - iOS 26+ On-Device Apple FoundationModels (Whole-Song / Verse Context Poetic Translation)

    #if canImport(FoundationModels)
    @available(iOS 26.0, *)
    private func translateWithFoundationModels(title: String, artist: String, lines: [String]) -> [String]? {
        guard case .available = SystemLanguageModel.default.availability else {
            return nil
        }

        let sem = DispatchSemaphore(value: 0)
        let partialLock = NSLock()
        var partial = Array(repeating: "", count: lines.count)

        let task = Task.detached(priority: .utility) {
            await self.runFoundationModelsChunks(title: title, artist: artist, lines: lines) { idx, text in
                partialLock.lock()
                if idx >= 0 && idx < partial.count {
                    partial[idx] = text
                }
                partialLock.unlock()
            }
            sem.signal()
        }

        let waitResult = sem.wait(timeout: .now() + 75)
        if waitResult == .timedOut {
            task.cancel()
        }
        partialLock.lock()
        let snapshot = partial
        partialLock.unlock()
        return snapshot.contains(where: { !$0.isEmpty }) ? snapshot : nil
    }

    @available(iOS 26.0, *)
    private func runFoundationModelsChunks(
        title: String,
        artist: String,
        lines: [String],
        onLine: @escaping (Int, String) -> Void
    ) async {
        let chunkSize = 14
        var finalLines = Array(repeating: "", count: lines.count)
        let instructions = """
        You are an acclaimed Taiwan lyricist translating song lyrics into natural, expressive, poetic Traditional Chinese (繁體中文).
        Rules:
        1. Write like a human Taiwanese lyricist, never stiff translationese (avoid robotic phrasing like 「我將會」「我們是」「它讓我」「我的心正在」).
        2. Understand multi-line sentences (enjambment) as a whole before splitting naturally back to each matching [index] line.
        3. Keep recurring chorus/hook translations consistent with the glossary provided.
        4. Faithfully preserve meaning, slang, intensity, and raw emotion without omitting or softening any line, and omit trailing periods.
        5. Preserve the exact [index] prefix for every line and output ONLY the [index] translated lines with no commentary or markdown.
        """

        var chorusGlossary: [String: String] = [:]
        var start = 0
        while start < lines.count && !Task.isCancelled {
            let end = min(start + chunkSize, lines.count)
            await translateFoundationModelsRange(
                title: title,
                artist: artist,
                lines: lines,
                start: start,
                end: end,
                instructions: instructions,
                chorusGlossary: &chorusGlossary,
                finalLines: &finalLines,
                onLine: onLine
            )
            start = end
        }
    }

    @available(iOS 26.0, *)
    private func translateFoundationModelsRange(
        title: String,
        artist: String,
        lines: [String],
        start: Int,
        end: Int,
        instructions: String,
        chorusGlossary: inout [String: String],
        finalLines: inout [String],
        onLine: @escaping (Int, String) -> Void
    ) async {
        guard start < end, !Task.isCancelled else { return }
        let contextStart = max(0, start - 3)
        let contextEnd = min(lines.count, end + 2)

        var prompt = "Song: \"\(title)\" by \(artist)\n"
        if !chorusGlossary.isEmpty {
            prompt += "Consistent phrasing for repeated lines:\n"
            for (k, v) in chorusGlossary.prefix(10) {
                prompt += "- \(k) => \(v)\n"
            }
            prompt += "\n"
        }
        if contextStart < start {
            prompt += "Previous lines for sentence context (do not output):\n"
            for c in contextStart..<start {
                prompt += "- \(lines[c])\n"
            }
            prompt += "\n"
        }
        if end < contextEnd {
            prompt += "Following lines for sentence context (do not output):\n"
            for c in end..<contextEnd {
                prompt += "- \(lines[c])\n"
            }
            prompt += "\n"
        }
        prompt += "Translate these exact lines:\n"
        for i in start..<end {
            prompt += "[\(i)] \(lines[i])\n"
        }

        do {
            let session = LanguageModelSession(instructions: instructions)
            let response = try await session.respond(to: prompt)
            let parsed = parseIndexedLines(response.content, start: start, end: end)
            for (idx, text) in parsed {
                let clean = polishLyricsLine(toTraditionalChinese(text: text))
                if !clean.isEmpty && !isBlockedOrCensored(clean, original: lines[idx]) {
                    finalLines[idx] = clean
                    onLine(idx, clean)
                    let key = lines[idx].trimmingCharacters(in: .whitespacesAndNewlines)
                    if !key.isEmpty && chorusGlossary[key] == nil {
                        chorusGlossary[key] = clean
                    }
                }
            }
        } catch {
            // Isolate guardrail-flagged lines by binary splitting down to single lines,
            // so unaffected lines in the chunk still get natural FoundationModels translation.
            let count = end - start
            if count > 1 && !Task.isCancelled {
                let mid = start + count / 2
                await translateFoundationModelsRange(
                    title: title, artist: artist, lines: lines, start: start, end: mid,
                    instructions: instructions, chorusGlossary: &chorusGlossary, finalLines: &finalLines, onLine: onLine
                )
                await translateFoundationModelsRange(
                    title: title, artist: artist, lines: lines, start: mid, end: end,
                    instructions: instructions, chorusGlossary: &chorusGlossary, finalLines: &finalLines, onLine: onLine
                )
            }
        }
    }
    #endif

    private func polishLyricsLine(_ text: String) -> String {
        var s = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !s.isEmpty else { return "" }
        while s.hasSuffix("。") || s.hasSuffix("，") {
            s.removeLast()
        }
        let replacements: [(String, String)] = [
            ("我將會", "我會"),
            ("你將會", "你會"),
            ("妳將會", "妳會"),
            ("我們將會", "我們會"),
            ("他們將會", "他們會"),
            ("它將會", "它會"),
            ("我將永遠", "我會永遠"),
            ("你將永遠", "你會永遠"),
        ]
        for (bad, good) in replacements {
            if s.contains(bad) {
                s = s.replacingOccurrences(of: bad, with: good)
            }
        }
        return s.trimmingCharacters(in: .whitespacesAndNewlines)
    }

    private func parseIndexedLines(_ raw: String, start: Int, end: Int) -> [Int: String] {
        var result: [Int: String] = [:]
        let pattern = #"^\s*\[(\d+)\]\s*(.+?)\s*$"#
        guard let regex = try? NSRegularExpression(pattern: pattern) else { return result }
        for line in raw.components(separatedBy: .newlines) {
            let ns = line as NSString
            let range = NSRange(location: 0, length: ns.length)
            guard let match = regex.firstMatch(in: line, range: range), match.numberOfRanges >= 3 else { continue }
            let idxStr = ns.substring(with: match.range(at: 1))
            let val = ns.substring(with: match.range(at: 2)).trimmingCharacters(in: .whitespacesAndNewlines)
            if let idx = Int(idxStr), idx >= start, idx < end, !val.isEmpty {
                result[idx] = val
            }
        }
        return result
    }

    // MARK: - iOS 18+ On-Device Apple Translation Framework (Uncensored Direct Translation)

    #if canImport(Translation)
    @available(iOS 18.0, *)
    private func translateWithSystemTranslation(lines: [String], fullContext: [String]) -> [String]? {
        let joined = fullContext.joined(separator: "\n")
        let recognizer = NLLanguageRecognizer()
        recognizer.processString(joined)
        let detected = recognizer.dominantLanguage
        if detected == .traditionalChinese || detected == .simplifiedChinese {
            return nil
        }

        let hypotheses = recognizer.languageHypotheses(withMaximum: 2)
        let topConfidence = detected.flatMap { hypotheses[$0] } ?? 0.0
        let primaryLang: Locale.Language? = if let lang = detected, lang != .undetermined, topConfidence >= 0.65 {
            Locale.Language(identifier: lang.rawValue)
        } else {
            nil
        }

        // Try detected source first; if it fails (e.g., mixed K-Pop/J-Pop or unsupported tag), retry with auto-detect / English
        var candidates: [Locale.Language?] = [primaryLang]
        if primaryLang != nil { candidates.append(nil) }
        let latinCount = joined.unicodeScalars.filter { (65...90).contains($0.value) || (97...122).contains($0.value) }.count
        if latinCount >= 12 && primaryLang?.languageCode?.identifier != "en" {
            candidates.append(Locale.Language(identifier: "en"))
        }

        for src in candidates {
            if let result = runSystemTranslationOnce(lines: lines, sourceLang: src) {
                return result
            }
        }
        return nil
    }

    @available(iOS 18.0, *)
    private func runSystemTranslationOnce(lines: [String], sourceLang: Locale.Language?) -> [String]? {
        let targetLang = Locale.Language(identifier: "zh-Hant")
        let sem = DispatchSemaphore(value: 0)
        pendingLock.lock()
        pendingLines = lines
        pendingResult = nil
        pendingSemaphore = sem
        pendingLock.unlock()

        DispatchQueue.main.async {
            self.translationConfigBox = nil
            DispatchQueue.main.asyncAfter(deadline: .now() + 0.05) {
                self.translationConfigBox = TranslationSession.Configuration(source: sourceLang, target: targetLang)
            }
        }

        let waitResult = sem.wait(timeout: .now() + 45)

        pendingLock.lock()
        let out = pendingResult
        pendingLines = nil
        pendingResult = nil
        pendingSemaphore = nil
        pendingLock.unlock()

        DispatchQueue.main.async {
            self.translationConfigBox = nil
        }

        if waitResult == .timedOut {
            return nil
        }
        return out
    }

    @available(iOS 18.0, *)
    func handleTranslationSession(_ session: TranslationSession) async {
        pendingLock.lock()
        let lines = pendingLines
        pendingLock.unlock()
        guard let lines, !lines.isEmpty else { return }

        var translated = Array(repeating: "", count: lines.count)
        do {
            try await session.prepareTranslation()

            // Group connected enjambment lines (2..3 lines) with newlines so Apple NMT gets full sentence context
            let groups = buildStanzaGroups(lines)
            let groupRequests = groups.enumerated().map { gIdx, idxs in
                let joined = idxs.map { lines[$0] }.joined(separator: "\n")
                return TranslationSession.Request(sourceText: joined, clientIdentifier: "g\(gIdx)")
            }

            var fallbackIndices: [Int] = []
            let groupResponses = try await session.translations(from: groupRequests)
            for item in groupResponses {
                guard let cid = item.clientIdentifier, cid.hasPrefix("g"),
                      let gIdx = Int(cid.dropFirst()), gIdx >= 0, gIdx < groups.count else { continue }
                let idxs = groups[gIdx]
                let parts = item.targetText
                    .components(separatedBy: .newlines)
                    .map { polishLyricsLine(toTraditionalChinese(text: $0)) }
                    .filter { !$0.isEmpty }
                if parts.count == idxs.count {
                    for (j, origIdx) in idxs.enumerated() {
                        translated[origIdx] = parts[j]
                    }
                } else {
                    fallbackIndices.append(contentsOf: idxs)
                }
            }

            // Fallback to single-line requests only for groups where NMT altered newline count
            if !fallbackIndices.isEmpty {
                let singleRequests = fallbackIndices.map { idx in
                    TranslationSession.Request(sourceText: lines[idx], clientIdentifier: "s\(idx)")
                }
                let singleResponses = try await session.translations(from: singleRequests)
                for item in singleResponses {
                    if let cid = item.clientIdentifier, cid.hasPrefix("s"),
                       let idx = Int(cid.dropFirst()), idx >= 0, idx < lines.count {
                        translated[idx] = polishLyricsLine(toTraditionalChinese(text: item.targetText))
                    }
                }
            }
        } catch {
            pendingLock.lock()
            pendingResult = nil
            let sem = pendingSemaphore
            pendingLock.unlock()
            sem?.signal()
            return
        }

        let hasAny = translated.contains { !$0.isEmpty }
        pendingLock.lock()
        pendingResult = hasAny ? translated : nil
        let sem = pendingSemaphore
        pendingLock.unlock()
        sem?.signal()
    }

    private func buildStanzaGroups(_ lines: [String]) -> [[Int]] {
        var groups: [[Int]] = []
        var cur: [Int] = []
        for idx in lines.indices {
            let trimmed = lines[idx].trimmingCharacters(in: .whitespacesAndNewlines)
            if trimmed.isEmpty {
                if !cur.isEmpty { groups.append(cur); cur.removeAll() }
                continue
            }
            cur.append(idx)
            let endsSentence = trimmed.hasSuffix(".") || trimmed.hasSuffix("!") || trimmed.hasSuffix("?")
                || trimmed.hasSuffix("。") || trimmed.hasSuffix("！") || trimmed.hasSuffix("？")
            if cur.count >= 3 || (endsSentence && cur.count >= 2) {
                groups.append(cur)
                cur.removeAll()
            }
        }
        if !cur.isEmpty { groups.append(cur) }
        return groups
    }
    #endif
}

#if canImport(Translation)
@available(iOS 18.0, *)
struct LyricTranslationModifier: ViewModifier {
    @ObservedObject var translator: SwiftLyricTranslator

    func body(content: Content) -> some View {
        content.translationTask(translator.translationConfigBox as? TranslationSession.Configuration) { session in
            await translator.handleTranslationSession(session)
        }
    }
}
#endif
