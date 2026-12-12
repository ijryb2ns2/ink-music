package app.ink.music

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Whole-song AI Lyricist client supporting user-supplied API keys for Google Gemini (free tier supported),
 * OpenAI / OpenAI-compatible APIs (DeepSeek, Groq, OpenRouter, local Ollama, etc.), and Anthropic Claude.
 *
 * Translates an entire song in one pass so verses, choruses, pronouns, slang, and multi-line sentences
 * read like a real Taiwanese lyricist rather than line-by-line machine translation.
 */
object AiLyricist {
    const val PROVIDER_OFF = "off"
    const val PROVIDER_GEMINI = "gemini"
    const val PROVIDER_OPENAI = "openai"
    const val PROVIDER_CLAUDE = "claude"
    val PROVIDERS = listOf(PROVIDER_OFF, PROVIDER_GEMINI, PROVIDER_OPENAI, PROVIDER_CLAUDE)

    const val DEFAULT_GEMINI_MODEL = "gemini-2.5-flash"
    const val DEFAULT_OPENAI_MODEL = "gpt-4o-mini"
    const val DEFAULT_OPENAI_BASE = "https://api.openai.com/v1"
    const val DEFAULT_CLAUDE_MODEL = "claude-haiku-4-5"

    private val _provider = MutableStateFlow(
        Store.get("ai.trans.provider")?.takeIf { it in PROVIDERS } ?: PROVIDER_OFF,
    )
    val provider: StateFlow<String> = _provider

    private val _apiKey = MutableStateFlow(Store.get("ai.trans.key").orEmpty())
    val apiKey: StateFlow<String> = _apiKey

    private val _model = MutableStateFlow(Store.get("ai.trans.model").orEmpty())
    val model: StateFlow<String> = _model

    private val _baseUrl = MutableStateFlow(Store.get("ai.trans.baseUrl").orEmpty())
    val baseUrl: StateFlow<String> = _baseUrl

    private val _preferAi = MutableStateFlow(Store.get("ai.trans.prefer") == "on")
    val preferAi: StateFlow<Boolean> = _preferAi

    val isConfigured: Boolean
        get() {
            val p = _provider.value
            if (p == PROVIDER_OFF) return false
            if (p == PROVIDER_OPENAI && isLocalEndpoint(_baseUrl.value)) return true
            return _apiKey.value.isNotBlank()
        }

    fun defaultModelFor(p: String): String = when (p) {
        PROVIDER_GEMINI -> DEFAULT_GEMINI_MODEL
        PROVIDER_OPENAI -> DEFAULT_OPENAI_MODEL
        PROVIDER_CLAUDE -> DEFAULT_CLAUDE_MODEL
        else -> ""
    }

    fun effectiveModel(p: String = _provider.value, custom: String = _model.value): String =
        custom.trim().ifEmpty { defaultModelFor(p) }

    fun effectiveBaseUrl(custom: String = _baseUrl.value): String =
        custom.trim().trimEnd('/').ifEmpty { DEFAULT_OPENAI_BASE }

    fun setProvider(p: String) {
        if (p !in PROVIDERS) return
        _provider.value = p
        Store.set("ai.trans.provider", p)
    }

    fun saveConfig(provider: String, apiKey: String, model: String, baseUrl: String) {
        if (provider in PROVIDERS) {
            _provider.value = provider
            Store.set("ai.trans.provider", provider)
        }
        val cleanKey = apiKey.trim()
        val cleanModel = model.trim()
        val cleanBase = baseUrl.trim().trimEnd('/')
        _apiKey.value = cleanKey
        _model.value = cleanModel
        _baseUrl.value = cleanBase
        Store.set("ai.trans.key", cleanKey.ifEmpty { null })
        Store.set("ai.trans.model", cleanModel.ifEmpty { null })
        Store.set("ai.trans.baseUrl", cleanBase.ifEmpty { null })
        Lyrics.invalidateTranslationNegCache()
    }

    fun setPreferAi(on: Boolean) {
        _preferAi.value = on
        Store.set("ai.trans.prefer", if (on) "on" else "off")
    }

    fun disconnect() {
        saveConfig(PROVIDER_OFF, "", "", "")
    }

    private fun isLocalEndpoint(url: String): Boolean {
        val u = url.trim().lowercase()
        return u.startsWith("http://127.0.0.1") || u.startsWith("http://localhost") ||
            u.startsWith("http://192.168.") || u.startsWith("http://10.") || u.startsWith("http://172.")
    }

    private const val SYSTEM_PROMPT = """你是一位資深的台灣華語作詞人與音樂譯者。請將以下整首歌的歌詞翻譯成自然、地道、有溫度與畫面感的「台灣繁體中文」。

翻譯準則：
1. 像真人翻譯而非機器人：絕對避免生硬翻譯腔（例如不要用「我將會」「我們是」「它讓我」「那該死的」「我的心正在」等逐字直譯），用台灣日常口語或詩意歌詞語氣表達。
2. 跨行語意連貫（Enjambment）：外文歌詞常把同一句話拆成兩三行。請先讀懂整段句意與情緒，再把中文自然對應回原本每一行的位置與節奏，使每行讀起來通順且合乎當下演唱片段。
3. 整首歌語氣與副歌一致：統一主角稱謂（你/妳/我/你們）與語境情緒；重複出現的副歌（Chorus）請使用完全一致、最有記憶點的譯詞。
4. 保留原味不說教：忠實傳達原詞的雙關、俚語、幽默、憂傷或強烈情緒（包含髒話或露骨表達，切勿省略、河蟹或改寫得過於文雅）。
5. 精簡好讀：每行不加句號等贅餘標點，長度精煉以利播放器雙語同步閱讀；若原行僅為擬聲詞或純空白吟唱可簡潔音譯或意譯。
6. 嚴格輸出 JSON，不要加任何解釋文字或 Markdown 標題：
{"lines":[{"i":0,"zh":"譯文"},{"i":1,"zh":"譯文"}]}"""

    /**
     * Translates [lines] with full-song context. Returns a list of size [lines.size] (empty string for lines
     * that could not be parsed) or null if unconfigured / request failed. Blocking; call off main thread.
     */
    fun translate(
        title: String,
        artist: String,
        lines: List<String>,
        toTraditional: (String) -> String,
    ): List<String>? {
        if (!isConfigured || lines.isEmpty()) return null

        val out = MutableList(lines.size) { "" }
        // Send whole song at once unless extremely long (>110 lines)
        val chunkSize = if (lines.size <= 110) lines.size else 85
        var start = 0
        var anySuccess = false

        while (start < lines.size) {
            val end = minOf(start + chunkSize, lines.size)
            val userPrompt = buildPrompt(title, artist, lines, start, end, out)
            val raw = callProvider(userPrompt)
            if (raw != null) {
                val parsed = parseResponse(raw, start, end)
                if (parsed.isNotEmpty()) {
                    anySuccess = true
                    for ((idx, text) in parsed) {
                        val trad = toTraditional(text).trim()
                        if (trad.isNotEmpty() && !isRefusal(trad, lines[idx])) {
                            out[idx] = trad
                        }
                    }
                }
            }
            start = end
        }
        return if (anySuccess && out.any { it.isNotEmpty() }) out else null
    }

    /** Sends a tiny 2-line test translation to validate the active provider, key, and model. Blocking. */
    fun testConnection(): Pair<Boolean, String> {
        val p = _provider.value
        if (p == PROVIDER_OFF) return false to "pick a provider first"
        if (!isConfigured) return false to "api key is empty"
        val prompt = buildPrompt(
            title = "Test",
            artist = "Ink Music",
            lines = listOf("I've been driving through the rain all night", "Just to hear you say my name"),
            start = 0,
            end = 2,
            previousOut = emptyList(),
        )
        return try {
            val raw = callProviderStrict(prompt)
            val parsed = parseResponse(raw, 0, 2)
            if (parsed.isEmpty()) {
                false to "connected, but unexpected reply format"
            } else {
                true to "connected (${effectiveModel()}) · ${parsed[0].orEmpty()}"
            }
        } catch (e: Exception) {
            false to (e.message?.take(120) ?: "connection failed")
        }
    }

    private fun buildPrompt(
        title: String,
        artist: String,
        lines: List<String>,
        start: Int,
        end: Int,
        previousOut: List<String>,
    ): String = buildString {
        append("Song: \"$title\" by $artist\n")
        if (start > 0) {
            val glossary = HashMap<String, String>()
            for (k in 0 until start) {
                val src = lines[k].trim()
                val zh = previousOut.getOrNull(k).orEmpty().trim()
                if (src.isNotEmpty() && zh.isNotEmpty() && src !in glossary) {
                    glossary[src] = zh
                }
            }
            if (glossary.isNotEmpty()) {
                append("已譯重複段落對照（請保持副歌與重複句譯詞一致）：\n")
                glossary.entries.take(12).forEach { (s, z) ->
                    append("- $s => $z\n")
                }
                append("\n")
            }
        }
        append("請翻譯以下編號歌詞並輸出對應 JSON（每個 i 都必須保留）：\n")
        for (i in start until end) {
            val w = lines[i].trim()
            if (w.isNotEmpty()) append("[$i] $w\n")
        }
    }

    private fun callProvider(userPrompt: String): String? =
        runCatching { callProviderStrict(userPrompt) }.getOrNull()

    private fun callProviderStrict(userPrompt: String): String {
        return when (_provider.value) {
            PROVIDER_GEMINI -> callGemini(userPrompt)
            PROVIDER_OPENAI -> callOpenAi(userPrompt)
            PROVIDER_CLAUDE -> callClaude(userPrompt)
            else -> throw IllegalStateException("provider off")
        }
    }

    private fun callGemini(userPrompt: String): String {
        val model = effectiveModel(PROVIDER_GEMINI)
        val key = _apiKey.value.trim()
        val url = "https://generativelanguage.googleapis.com/v1beta/models/${urlEncode(model)}:generateContent?key=${urlEncode(key)}"
        val payload = JSONObject()
            .put(
                "systemInstruction",
                JSONObject().put("parts", JSONArray().put(JSONObject().put("text", SYSTEM_PROMPT))),
            )
            .put(
                "contents",
                JSONArray().put(
                    JSONObject()
                        .put("role", "user")
                        .put("parts", JSONArray().put(JSONObject().put("text", userPrompt))),
                ),
            )
            .put(
                "generationConfig",
                JSONObject()
                    .put("temperature", 0.35)
                    .put("responseMimeType", "application/json"),
            )
            // Disable over-aggressive safety blocks for explicit/edgy lyrics so songs translate faithfully
            .put(
                "safetySettings",
                JSONArray()
                    .put(JSONObject().put("category", "HARM_CATEGORY_HARASSMENT").put("threshold", "BLOCK_NONE"))
                    .put(JSONObject().put("category", "HARM_CATEGORY_HATE_SPEECH").put("threshold", "BLOCK_NONE"))
                    .put(JSONObject().put("category", "HARM_CATEGORY_SEXUALLY_EXPLICIT").put("threshold", "BLOCK_NONE"))
                    .put(JSONObject().put("category", "HARM_CATEGORY_DANGEROUS_CONTENT").put("threshold", "BLOCK_NONE")),
            )

        val r = http(
            url,
            method = "POST",
            headers = mapOf("Content-Type" to "application/json"),
            body = payload.toString().encodeToByteArray(),
            connectMs = 10_000,
            readMs = 45_000,
        )
        if (r.code !in 200..299) {
            val msg = runCatching { JSONObject(r.text).optJSONObject("error")?.optString("message") }.getOrNull()
            throw IllegalStateException(msg?.ifBlank { null } ?: "gemini http ${r.code}")
        }
        val root = JSONObject(r.text)
        val text = root.optJSONArray("candidates")
            ?.optJSONObject(0)
            ?.optJSONObject("content")
            ?.optJSONArray("parts")
            ?.optJSONObject(0)
            ?.optString("text")
            .orEmpty()
        if (text.isBlank()) throw IllegalStateException("gemini empty response")
        return text
    }

    private fun callOpenAi(userPrompt: String): String {
        val model = effectiveModel(PROVIDER_OPENAI)
        val base = effectiveBaseUrl()
        val endpoint = if (base.endsWith("/chat/completions")) base else "$base/chat/completions"
        val headers = buildMap {
            put("Content-Type", "application/json")
            if (_apiKey.value.isNotBlank()) put("Authorization", "Bearer ${_apiKey.value.trim()}")
        }
        val messages = JSONArray()
            .put(JSONObject().put("role", "system").put("content", SYSTEM_PROMPT))
            .put(JSONObject().put("role", "user").put("content", userPrompt))
        val payload = JSONObject()
            .put("model", model)
            .put("temperature", 0.35)
            .put("messages", messages)
        if ("openai.com" in endpoint || "deepseek.com" in endpoint || "groq.com" in endpoint) {
            payload.put("response_format", JSONObject().put("type", "json_object"))
        }

        val r = http(
            endpoint,
            method = "POST",
            headers = headers,
            body = payload.toString().encodeToByteArray(),
            connectMs = 10_000,
            readMs = 45_000,
        )
        if (r.code !in 200..299) {
            val msg = runCatching { JSONObject(r.text).optJSONObject("error")?.optString("message") }.getOrNull()
            throw IllegalStateException(msg?.ifBlank { null } ?: "http ${r.code}")
        }
        val text = JSONObject(r.text)
            .optJSONArray("choices")
            ?.optJSONObject(0)
            ?.optJSONObject("message")
            ?.optString("content")
            .orEmpty()
        if (text.isBlank()) throw IllegalStateException("empty response")
        return text
    }

    private fun callClaude(userPrompt: String): String {
        val model = effectiveModel(PROVIDER_CLAUDE)
        val payload = JSONObject()
            .put("model", model)
            .put("max_tokens", 4096)
            .put("temperature", 0.35)
            .put("system", SYSTEM_PROMPT)
            .put(
                "messages",
                JSONArray().put(JSONObject().put("role", "user").put("content", userPrompt)),
            )

        val r = http(
            "https://api.anthropic.com/v1/messages",
            method = "POST",
            headers = mapOf(
                "Content-Type" to "application/json",
                "x-api-key" to _apiKey.value.trim(),
                "anthropic-version" to "2023-06-01",
            ),
            body = payload.toString().encodeToByteArray(),
            connectMs = 10_000,
            readMs = 45_000,
        )
        if (r.code !in 200..299) {
            val msg = runCatching { JSONObject(r.text).optJSONObject("error")?.optString("message") }.getOrNull()
            throw IllegalStateException(msg?.ifBlank { null } ?: "claude http ${r.code}")
        }
        val arr = JSONObject(r.text).optJSONArray("content")
        val text = buildString {
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val part = arr.optJSONObject(i) ?: continue
                    if (part.optString("type") == "text") append(part.optString("text"))
                }
            }
        }
        if (text.isBlank()) throw IllegalStateException("claude empty response")
        return text
    }

    private fun parseResponse(raw: String, start: Int, end: Int): Map<Int, String> {
        val result = HashMap<Int, String>()
        val cleaned = raw.trim()
            .removePrefix("```json")
            .removePrefix("```JSON")
            .removePrefix("```")
            .removeSuffix("```")
            .trim()

        // 1. JSON object {"lines": [{"i": 0, "zh": "..."}]} or JSON array [{"i": 0, "zh": "..."}]
        val jsonSlice = when {
            cleaned.startsWith("{") -> cleaned
            cleaned.startsWith("[") -> cleaned
            '{' in cleaned && '}' in cleaned -> cleaned.substring(cleaned.indexOf('{'), cleaned.lastIndexOf('}') + 1)
            '[' in cleaned && ']' in cleaned -> cleaned.substring(cleaned.indexOf('['), cleaned.lastIndexOf(']') + 1)
            else -> ""
        }

        if (jsonSlice.isNotEmpty()) {
            val arr = runCatching {
                if (jsonSlice.startsWith("[")) JSONArray(jsonSlice)
                else JSONObject(jsonSlice).optJSONArray("lines") ?: JSONObject(jsonSlice).optJSONArray("items")
            }.getOrNull()
            if (arr != null) {
                for (k in 0 until arr.length()) {
                    val o = arr.optJSONObject(k) ?: continue
                    val idx = o.optInt("i", -1)
                    val zh = o.optString("zh").ifBlank { o.optString("text") }.trim()
                    if (idx in start until end && zh.isNotEmpty()) {
                        result[idx] = zh
                    }
                }
                if (result.isNotEmpty()) return result
            }
        }

        // 2. Fallback parser for "[0] 譯文" line format
        val lineRe = Regex("""^\s*\[(\d+)]\s*(.+?)\s*$""")
        for (line in cleaned.lineSequence()) {
            val m = lineRe.matchEntire(line) ?: continue
            val idx = m.groupValues[1].toIntOrNull() ?: continue
            val zh = m.groupValues[2].trim()
            if (idx in start until end && zh.isNotEmpty()) {
                result[idx] = zh
            }
        }
        return result
    }

    private fun isRefusal(zh: String, orig: String): Boolean {
        val lower = zh.lowercase()
        val refusals = listOf(
            "cannot translate", "can't translate", "unable to translate",
            "無法翻譯", "不能翻譯", "無法協助", "拒絕翻譯", "不適合翻譯",
        )
        if (refusals.any { it in lower }) return true
        if (!orig.contains('*') && ("**" in zh || "＊＊" in zh || "██" in zh)) return true
        return false
    }
}
