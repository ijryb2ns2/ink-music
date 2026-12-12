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
        var output: [String]?

        Task.detached(priority: .utility) {
            output = await self.runFoundationModelsChunks(title: title, artist: artist, lines: lines)
            sem.signal()
        }

        let waitResult = sem.wait(timeout: .now() + 45)
        if waitResult == .timedOut {
            return nil
        }
        return output
    }

    @available(iOS 26.0, *)
    private func runFoundationModelsChunks(title: String, artist: String, lines: [String]) async -> [String]? {
        let chunkSize = 14
        var finalLines = Array(repeating: "", count: lines.count)
        let instructions = """
        You are an acclaimed Taiwan lyricist translating song lyrics into natural, expressive, poetic Traditional Chinese (繁體中文).
        Faithfully preserve every line's meaning, slang, intensity, and emotion without omitting, softening, or censoring any line.
        Keep each translated line concise, natural, and idiomatic in Taiwanese Mandarin.
        Preserve the exact [index] prefix for every line and output ONLY the [index] translated lines with no commentary or markdown.
        """

        var start = 0
        while start < lines.count {
            let end = min(start + chunkSize, lines.count)
            let contextStart = max(0, start - 2)

            var prompt = "Song: \"\(title)\" by \(artist)\n"
            if contextStart < start {
                prompt += "Previous lines for context only (do not output):\n"
                for c in contextStart..<start {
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
                    let clean = toTraditionalChinese(text: text)
                    if !isBlockedOrCensored(clean, original: lines[idx]) {
                        finalLines[idx] = clean
                    }
                }
            } catch {
                // Guardrail or transient failure on this chunk -> continue so remaining chunks still benefit,
                // and missing lines from this chunk will be filled cleanly by Apple Translation framework.
            }
            start = end
        }

        return finalLines.contains(where: { !$0.isEmpty }) ? finalLines : nil
    }
    #endif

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
        let recognizer = NLLanguageRecognizer()
        recognizer.processString(fullContext.joined(separator: "\n"))
        let detected = recognizer.dominantLanguage
        if detected == .traditionalChinese || detected == .simplifiedChinese {
            return nil
        }

        let sourceLang: Locale.Language? = detected.flatMap { lang in
            lang == .undetermined ? nil : Locale.Language(identifier: lang.rawValue)
        }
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

        let waitResult = sem.wait(timeout: .now() + 60)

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

        let requests = lines.enumerated().map { idx, text in
            TranslationSession.Request(sourceText: text, clientIdentifier: "\(idx)")
        }

        var translated = Array(repeating: "", count: lines.count)
        do {
            try await session.prepareTranslation()
            let responses = try await session.translations(from: requests)
            for item in responses {
                if let cid = item.clientIdentifier, let idx = Int(cid), idx >= 0, idx < lines.count {
                    translated[idx] = toTraditionalChinese(text: item.targetText)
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
