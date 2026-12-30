package com.arflix.tv.ui.screens.player.autosync

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.net.URI
import kotlin.math.max

/**
 * Parses SRT, WebVTT, and ASS/SSA subtitle files into dialogue-only [SyncCue] intervals
 * and renders them onto a 32 ms frame grid for correlation alignment.
 */
internal object SubtitleSpeechParser {
    private const val MAX_SUBTITLE_BYTES = 4 * 1024 * 1024
    private const val MIN_CUE_DURATION_MS = 120L
    private const val MAX_CUE_DURATION_MS = 15_000L

    private val SRT_VTT_TIME = Regex(
        """(\d{1,2}):(\d{2}):(\d{2})[,.](\d{1,3})\s*-->\s*(\d{1,2}):(\d{2}):(\d{2})[,.](\d{1,3})"""
    )
    private val VTT_SHORT_TIME = Regex(
        """(\d{2}):(\d{2})[.](\d{1,3})\s*-->\s*(\d{2}):(\d{2})[.](\d{1,3})"""
    )
    private val ASS_TAGS = Regex("""\{[^}]*\}""")
    private val HTML_TAGS = Regex("""<[^>]*>""")
    private val BRACKETS = Regex("""\[[^\]]*]|\([^)]*\)""")
    private val MUSIC = Regex("""[♪♫]+""")
    private val WHITESPACE = Regex("""\s+""")
    private val NON_SPEECH_CHARS = Regex("""[\p{P}\p{S}\s]+""")

    suspend fun downloadText(
        url: String,
        headers: Map<String, String> = emptyMap(),
        client: OkHttpClient
    ): String? = withContext(Dispatchers.IO) {
        if (url.startsWith("file://", ignoreCase = true)) {
            return@withContext runCatching {
                val file = File(URI(url))
                if (!file.exists() || file.length() > MAX_SUBTITLE_BYTES) return@runCatching null
                file.readText(Charsets.UTF_8)
            }.getOrNull()
        }
        if (!url.startsWith("http://", ignoreCase = true) && !url.startsWith("https://", ignoreCase = true)) {
            return@withContext null
        }
        val reqBuilder = Request.Builder().url(url)
        headers.forEach { (k, v) -> reqBuilder.header(k, v) }
        runCatching {
            client.newCall(reqBuilder.build()).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                val body = resp.body ?: return@use null
                val bytes = body.byteStream().use { stream ->
                    val out = java.io.ByteArrayOutputStream()
                    val buf = ByteArray(8192)
                    var total = 0
                    while (true) {
                        val n = stream.read(buf)
                        if (n <= 0) break
                        total += n
                        if (total > MAX_SUBTITLE_BYTES) return@use null
                        out.write(buf, 0, n)
                    }
                    out.toByteArray()
                } ?: return@use null
                decodeText(bytes)
            }
        }.getOrNull()
    }

    private fun decodeText(bytes: ByteArray): String {
        if (bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()) {
            return String(bytes, 3, bytes.size - 3, Charsets.UTF_8)
        }
        if (bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()) {
            return String(bytes, 2, bytes.size - 2, Charsets.UTF_16LE)
        }
        if (bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()) {
            return String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE)
        }
        val utf8 = String(bytes, Charsets.UTF_8)
        return if (utf8.contains('\uFFFD')) String(bytes, Charsets.ISO_8859_1) else utf8
    }

    fun parseCues(rawText: String, isAssHint: Boolean = false): List<SyncCue> {
        val text = rawText.removePrefix("\uFEFF")
        val cues = if (isAssHint || text.contains("[Events]", ignoreCase = true)) {
            parseAss(text)
        } else {
            parseSrtOrVtt(text)
        }
        return mergeOverlapping(cues)
    }

    private fun parseSrtOrVtt(text: String): List<SyncCue> {
        val lines = text.lineSequence().iterator()
        val out = ArrayList<SyncCue>(256)
        while (lines.hasNext()) {
            val line = lines.next().trim()
            val fullMatch = SRT_VTT_TIME.find(line)
            val shortMatch = if (fullMatch == null) VTT_SHORT_TIME.find(line) else null
            val (startMs, endMs) = when {
                fullMatch != null -> {
                    val g = fullMatch.groupValues
                    hmsToMs(g[1], g[2], g[3], g[4]) to hmsToMs(g[5], g[6], g[7], g[8])
                }
                shortMatch != null -> {
                    val g = shortMatch.groupValues
                    hmsToMs("0", g[1], g[2], g[3]) to hmsToMs("0", g[4], g[5], g[6])
                }
                else -> continue
            }
            val body = StringBuilder()
            while (lines.hasNext()) {
                val cueLine = lines.next()
                if (cueLine.isBlank()) break
                if (body.isNotEmpty()) body.append(' ')
                body.append(cueLine)
            }
            if (isSpokenDialogue(body.toString()) && endMs - startMs >= MIN_CUE_DURATION_MS) {
                out.add(SyncCue(startMs, (endMs).coerceAtMost(startMs + MAX_CUE_DURATION_MS)))
            }
        }
        return out
    }

    private fun parseAss(text: String): List<SyncCue> {
        val out = ArrayList<SyncCue>(256)
        var startIdx = 1
        var endIdx = 2
        var textIdx = 9
        var inEvents = false
        for (rawLine in text.lineSequence()) {
            val line = rawLine.trim()
            if (line.equals("[Events]", ignoreCase = true)) {
                inEvents = true
                continue
            }
            if (inEvents && line.startsWith("[")) break
            if (!inEvents) continue
            if (line.startsWith("Format:", ignoreCase = true)) {
                val fields = line.substringAfter(':').split(',').map { it.trim().lowercase() }
                fields.indexOf("start").takeIf { it >= 0 }?.let { startIdx = it }
                fields.indexOf("end").takeIf { it >= 0 }?.let { endIdx = it }
                fields.indexOf("text").takeIf { it >= 0 }?.let { textIdx = it }
                continue
            }
            if (!line.startsWith("Dialogue:", ignoreCase = true)) continue
            val payload = line.substringAfter(':').trimStart()
            val parts = payload.split(',', limit = textIdx + 1)
            if (parts.size <= textIdx) continue
            val startMs = parseAssTimeMs(parts[startIdx].trim()) ?: continue
            val endMs = parseAssTimeMs(parts[endIdx].trim()) ?: continue
            val content = parts[textIdx]
                .replace("\\N", " ")
                .replace("\\n", " ")
                .replace("\\h", " ")
            // Skip pure positioning/drawing cues with ASS override vector commands
            if (content.contains("\\p1") || content.contains("\\pos(")) {
                val stripped = content.replace(ASS_TAGS, "").trim()
                if (stripped.length <= 2) continue
            }
            if (isSpokenDialogue(content) && endMs - startMs >= MIN_CUE_DURATION_MS) {
                out.add(SyncCue(startMs, endMs.coerceAtMost(startMs + MAX_CUE_DURATION_MS)))
            }
        }
        return out
    }

    private fun isSpokenDialogue(raw: String): Boolean {
        if (raw.contains('♪') || raw.contains('♫')) {
            val stripped = raw.replace(MUSIC, "")
                .replace(ASS_TAGS, "")
                .replace(HTML_TAGS, "")
                .replace(NON_SPEECH_CHARS, "")
            if (stripped.isEmpty()) return false
        }
        val cleaned = raw
            .replace(ASS_TAGS, "")
            .replace(HTML_TAGS, "")
            .replace(BRACKETS, "")
            .replace(MUSIC, "")
            .replace(WHITESPACE, " ")
            .trim()
        return cleaned.any { it.isLetterOrDigit() }
    }

    private fun hmsToMs(h: String, m: String, s: String, ms: String): Long {
        val frac = ms.padEnd(3, '0').take(3).toLongOrNull() ?: 0L
        return (h.toLongOrNull() ?: 0L) * 3_600_000L +
            (m.toLongOrNull() ?: 0L) * 60_000L +
            (s.toLongOrNull() ?: 0L) * 1_000L +
            frac
    }

    private fun parseAssTimeMs(value: String): Long? {
        val parts = value.split(':')
        if (parts.size != 3) return null
        val h = parts[0].toLongOrNull() ?: return null
        val m = parts[1].toLongOrNull() ?: return null
        val secParts = parts[2].split('.')
        val s = secParts[0].toLongOrNull() ?: return null
        val cs = secParts.getOrNull(1)?.padEnd(2, '0')?.take(2)?.toLongOrNull() ?: 0L
        return h * 3_600_000L + m * 60_000L + s * 1_000L + cs * 10L
    }

    fun mergeOverlapping(cues: List<SyncCue>): List<SyncCue> {
        if (cues.isEmpty()) return emptyList()
        val sorted = cues.sortedBy { it.startMs }
        val merged = ArrayList<SyncCue>(sorted.size)
        var current = sorted[0]
        for (i in 1 until sorted.size) {
            val next = sorted[i]
            if (next.startMs <= current.endMs + 40L) {
                current = SyncCue(current.startMs, max(current.endMs, next.endMs))
            } else {
                merged.add(current)
                current = next
            }
        }
        merged.add(current)
        return merged
    }

    /** Rasterizes [cues] into binary [0f, 1f] activity on a 32 ms frame grid with [scale] applied. */
    fun rasterize(
        cues: List<SyncCue>,
        fromFrame: Int,
        frameCount: Int,
        scale: Double = 1.0,
        frameMs: Int = SileroVadEngine.FRAME_MS
    ): FloatArray {
        val out = FloatArray(frameCount)
        if (cues.isEmpty() || frameCount <= 0) return out
        val endFrame = fromFrame + frameCount
        for (cue in cues) {
            val sFrame = ((cue.startMs * scale) / frameMs).toInt()
            val eFrame = ((cue.endMs * scale) / frameMs).toInt().coerceAtLeast(sFrame + 1)
            if (eFrame <= fromFrame) continue
            if (sFrame >= endFrame) break
            val lo = sFrame.coerceAtLeast(fromFrame) - fromFrame
            val hi = eFrame.coerceAtMost(endFrame) - fromFrame
            for (i in lo until hi) out[i] = 1f
        }
        return out
    }
}
