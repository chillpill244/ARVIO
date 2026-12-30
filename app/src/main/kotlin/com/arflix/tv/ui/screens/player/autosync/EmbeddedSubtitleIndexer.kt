package com.arflix.tv.ui.screens.player.autosync

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.min

internal data class EmbeddedSubtitleTrack(
    val trackId: Int,
    val language: String?,
    val isForced: Boolean,
    val cues: List<SyncCue>
)

/**
 * Best-effort HTTP Range container parser that extracts embedded subtitle timing
 * timelines from seekable **MKV/WebM** (EBML Cues) and **MP4** (`moov` sample tables)
 * streams without reloading or seeking ExoPlayer.
 */
internal object EmbeddedSubtitleIndexer {
    private const val TOTAL_TIMEOUT_MS = 6_000L
    private const val INITIAL_PROBE_BYTES = 256 * 1024
    private const val MAX_RANGE_REQUESTS = 14
    private const val MAX_TOTAL_BYTES = 16L * 1024L * 1024L
    private const val MAX_CUES_BYTES = 6 * 1024 * 1024
    private const val MAX_TRACKS_BYTES = 2 * 1024 * 1024
    private const val MAX_MOOV_BYTES = 12 * 1024 * 1024
    private const val DEFAULT_CUE_DURATION_MS = 2_500L
    private const val MIN_CUES = 15

    // EBML IDs
    private const val ID_EBML = 0x1A45DFA3L
    private const val ID_SEGMENT = 0x18538067L
    private const val ID_SEEK_HEAD = 0x114D9B74L
    private const val ID_SEEK = 0x4DBBL
    private const val ID_SEEK_ID = 0x53ABL
    private const val ID_SEEK_POSITION = 0x53ACL
    private const val ID_INFO = 0x1549A966L
    private const val ID_TIMESTAMP_SCALE = 0x2AD7B1L
    private const val ID_TRACKS = 0x1654AE6BL
    private const val ID_TRACK_ENTRY = 0xAEL
    private const val ID_TRACK_NUMBER = 0xD7L
    private const val ID_TRACK_TYPE = 0x83L
    private const val ID_FLAG_FORCED = 0x55AAL
    private const val ID_LANGUAGE = 0x22B59CL
    private const val ID_CUES = 0x1C53BB6BL
    private const val ID_CUE_POINT = 0xBBL
    private const val ID_CUE_TIME = 0xB3L
    private const val ID_CUE_TRACK_POSITIONS = 0xB7L
    private const val ID_CUE_TRACK = 0xF7L
    private const val ID_CUE_DURATION = 0xB2L
    private const val TRACK_TYPE_SUBTITLE = 17L

    private class RangeBudget(
        private val url: String,
        private val headers: Map<String, String>,
        private val client: OkHttpClient
    ) {
        var requestsUsed = 0
        var bytesUsed = 0L
        var totalFileSize: Long = -1L

        fun fetch(start: Long, length: Int): ByteArray? {
            if (start < 0 || length <= 0) return null
            if (requestsUsed >= MAX_RANGE_REQUESTS || bytesUsed + length > MAX_TOTAL_BYTES) return null
            requestsUsed++
            val end = start + length - 1
            val req = Request.Builder().url(url).apply {
                headers.forEach { (k, v) -> header(k, v) }
                header("Range", "bytes=$start-$end")
            }.build()
            return runCatching {
                client.newCall(req).execute().use { resp ->
                    if (resp.code != 206 && !(resp.code == 200 && start == 0L)) return@use null
                    val cr = resp.header("Content-Range")
                    if (cr != null && cr.contains('/')) {
                        cr.substringAfter('/').toLongOrNull()?.let { totalFileSize = it }
                    } else if (resp.code == 200) {
                        resp.header("Content-Length")?.toLongOrNull()?.let { totalFileSize = it }
                    }
                    val body = resp.body ?: return@use null
                    val out = ByteArrayOutputStream(min(length, 65536))
                    val buf = ByteArray(16384)
                    var readTotal = 0
                    body.byteStream().use { stream ->
                        while (readTotal < length) {
                            val n = stream.read(buf, 0, min(buf.size, length - readTotal))
                            if (n <= 0) break
                            out.write(buf, 0, n)
                            readTotal += n
                        }
                    }
                    bytesUsed += readTotal
                    out.toByteArray()
                }
            }.getOrNull()
        }
    }

    suspend fun loadTracks(
        url: String,
        headers: Map<String, String>,
        client: OkHttpClient
    ): List<EmbeddedSubtitleTrack> = withContext(Dispatchers.IO) {
        if (!url.startsWith("http://", ignoreCase = true) && !url.startsWith("https://", ignoreCase = true)) {
            return@withContext emptyList()
        }
        withTimeoutOrNull(TOTAL_TIMEOUT_MS) {
            runCatching {
                val budget = RangeBudget(url, headers, client)
                val head = budget.fetch(0, INITIAL_PROBE_BYTES) ?: return@runCatching emptyList()
                when {
                    isEbml(head) -> parseMkv(head, budget)
                    isMp4(head) -> parseMp4(head, budget)
                    else -> emptyList()
                }
            }.getOrDefault(emptyList())
        } ?: emptyList()
    }

    private fun isEbml(bytes: ByteArray): Boolean =
        bytes.size >= 4 &&
            bytes[0] == 0x1A.toByte() && bytes[1] == 0x45.toByte() &&
            bytes[2] == 0xDF.toByte() && bytes[3] == 0xA3.toByte()

    private fun isMp4(bytes: ByteArray): Boolean =
        bytes.size >= 8 &&
            bytes[4] == 'f'.code.toByte() && bytes[5] == 't'.code.toByte() &&
            bytes[6] == 'y'.code.toByte() && bytes[7] == 'p'.code.toByte()

    // ========== Matroska / WebM ==========

    private fun parseMkv(head: ByteArray, budget: RangeBudget): List<EmbeddedSubtitleTrack> {
        val ebml = readEbmlElement(head, 0) ?: return emptyList()
        if (ebml.id != ID_EBML) return emptyList()
        val segOffset = ebml.endOffset
        val seg = readEbmlElement(head, segOffset) ?: return emptyList()
        if (seg.id != ID_SEGMENT) return emptyList()
        val segDataOffset = seg.dataOffset

        var timestampScaleNs = 1_000_000L
        var tracksOffset: Long? = null
        var cuesOffset: Long? = null
        var infoOffset: Long? = null

        // Walk top-level elements inside initial probe
        var pos = segDataOffset
        while (pos < head.size - 8) {
            val el = readEbmlElement(head, pos) ?: break
            when (el.id) {
                ID_SEEK_HEAD -> {
                    val seekEnd = min(el.endOffset, head.size)
                    val found = parseSeekHead(head, el.dataOffset, seekEnd)
                    if (tracksOffset == null) tracksOffset = found[ID_TRACKS]?.let { segDataOffset + it }
                    if (cuesOffset == null) cuesOffset = found[ID_CUES]?.let { segDataOffset + it }
                    if (infoOffset == null) infoOffset = found[ID_INFO]?.let { segDataOffset + it }
                }
                ID_INFO -> infoOffset = pos.toLong()
                ID_TRACKS -> tracksOffset = pos.toLong()
                ID_CUES -> cuesOffset = pos.toLong()
            }
            if (el.size < 0 || el.endOffset <= pos) break
            pos = el.endOffset
        }

        // Read Info timestampScale if available
        if (infoOffset != null) {
            val infoData = sliceOrFetch(head, infoOffset, 64 * 1024, budget)
            if (infoData != null) {
                val infoEl = readEbmlElement(infoData, 0)
                if (infoEl != null && infoEl.id == ID_INFO) {
                    var p = infoEl.dataOffset
                    val end = min(infoEl.endOffset, infoData.size)
                    while (p < end) {
                        val sub = readEbmlElement(infoData, p) ?: break
                        if (sub.id == ID_TIMESTAMP_SCALE && sub.size in 1..8) {
                            timestampScaleNs = readUnsignedInt(infoData, sub.dataOffset, sub.size.toInt())
                        }
                        if (sub.size < 0 || sub.endOffset <= p) break
                        p = sub.endOffset
                    }
                }
            }
        }

        val tOff = tracksOffset ?: return emptyList()
        val cOff = cuesOffset ?: return emptyList()

        // Fetch Tracks
        val tracksBytes = fetchElementBytes(head, tOff, ID_TRACKS, MAX_TRACKS_BYTES, budget) ?: return emptyList()
        val metaTracks = parseMkvTracks(tracksBytes)
        if (metaTracks.isEmpty()) return emptyList()

        // Fetch Cues
        val cuesBytes = fetchElementBytes(head, cOff, ID_CUES, MAX_CUES_BYTES, budget) ?: return emptyList()
        val cueTimesByTrack = parseMkvCues(cuesBytes, metaTracks.keys, timestampScaleNs)

        return metaTracks.mapNotNull { (trackId, meta) ->
            val rawTimes = cueTimesByTrack[trackId] ?: return@mapNotNull null
            if (rawTimes.size < MIN_CUES) return@mapNotNull null
            val sorted = rawTimes.sortedBy { it.first }
            val cues = ArrayList<SyncCue>(sorted.size)
            for (i in sorted.indices) {
                val (startMs, explicitDurMs) = sorted[i]
                val nextStart = sorted.getOrNull(i + 1)?.first
                val dur = when {
                    explicitDurMs > 0L -> explicitDurMs.coerceAtMost(10_000L)
                    nextStart != null -> (nextStart - startMs).coerceIn(200L, DEFAULT_CUE_DURATION_MS)
                    else -> DEFAULT_CUE_DURATION_MS
                }
                cues.add(SyncCue(startMs, startMs + dur))
            }
            EmbeddedSubtitleTrack(
                trackId = trackId,
                language = meta.language,
                isForced = meta.isForced,
                cues = SubtitleSpeechParser.mergeOverlapping(cues)
            )
        }.sortedWith(compareBy<EmbeddedSubtitleTrack> { it.isForced }.thenByDescending { it.cues.size })
    }

    private data class MkvTrackMeta(val language: String?, val isForced: Boolean)

    private fun parseSeekHead(bytes: ByteArray, start: Int, end: Int): Map<Long, Long> {
        val result = HashMap<Long, Long>()
        var p = start
        while (p < end) {
            val el = readEbmlElement(bytes, p) ?: break
            if (el.id == ID_SEEK) {
                var seekId: Long? = null
                var seekPos: Long? = null
                var sp = el.dataOffset
                val sEnd = min(el.endOffset, end)
                while (sp < sEnd) {
                    val sub = readEbmlElement(bytes, sp) ?: break
                    when (sub.id) {
                        ID_SEEK_ID -> if (sub.size in 1..4) seekId = readUnsignedInt(bytes, sub.dataOffset, sub.size.toInt())
                        ID_SEEK_POSITION -> if (sub.size in 1..8) seekPos = readUnsignedInt(bytes, sub.dataOffset, sub.size.toInt())
                    }
                    if (sub.size < 0 || sub.endOffset <= sp) break
                    sp = sub.endOffset
                }
                if (seekId != null && seekPos != null) result[seekId] = seekPos
            }
            if (el.size < 0 || el.endOffset <= p) break
            p = el.endOffset
        }
        return result
    }

    private fun parseMkvTracks(bytes: ByteArray): Map<Int, MkvTrackMeta> {
        val root = readEbmlElement(bytes, 0) ?: return emptyMap()
        if (root.id != ID_TRACKS) return emptyMap()
        val out = LinkedHashMap<Int, MkvTrackMeta>()
        var p = root.dataOffset
        val end = min(root.endOffset, bytes.size)
        while (p < end) {
            val entry = readEbmlElement(bytes, p) ?: break
            if (entry.id == ID_TRACK_ENTRY) {
                var number = -1
                var type = -1L
                var forced = false
                var lang: String? = null
                var sp = entry.dataOffset
                val sEnd = min(entry.endOffset, end)
                while (sp < sEnd) {
                    val sub = readEbmlElement(bytes, sp) ?: break
                    when (sub.id) {
                        ID_TRACK_NUMBER -> if (sub.size in 1..4) number = readUnsignedInt(bytes, sub.dataOffset, sub.size.toInt()).toInt()
                        ID_TRACK_TYPE -> if (sub.size in 1..2) type = readUnsignedInt(bytes, sub.dataOffset, sub.size.toInt())
                        ID_FLAG_FORCED -> if (sub.size in 1..2) forced = readUnsignedInt(bytes, sub.dataOffset, sub.size.toInt()) != 0L
                        ID_LANGUAGE -> if (sub.size in 1..16 && sub.endOffset <= bytes.size) {
                            lang = String(bytes, sub.dataOffset, sub.size.toInt(), Charsets.UTF_8).trim('\u0000')
                        }
                    }
                    if (sub.size < 0 || sub.endOffset <= sp) break
                    sp = sub.endOffset
                }
                if (type == TRACK_TYPE_SUBTITLE && number >= 0) {
                    out[number] = MkvTrackMeta(lang, forced)
                }
            }
            if (entry.size < 0 || entry.endOffset <= p) break
            p = entry.endOffset
        }
        return out
    }

    private fun parseMkvCues(
        bytes: ByteArray,
        wantedTracks: Set<Int>,
        timestampScaleNs: Long
    ): Map<Int, MutableList<Pair<Long, Long>>> {
        val root = readEbmlElement(bytes, 0) ?: return emptyMap()
        if (root.id != ID_CUES) return emptyMap()
        val out = HashMap<Int, MutableList<Pair<Long, Long>>>()
        var p = root.dataOffset
        val end = min(root.endOffset, bytes.size)
        while (p < end) {
            val cp = readEbmlElement(bytes, p) ?: break
            if (cp.id == ID_CUE_POINT) {
                var cueTime = -1L
                val positions = ArrayList<Pair<Int, Long>>(2)
                var sp = cp.dataOffset
                val sEnd = min(cp.endOffset, end)
                while (sp < sEnd) {
                    val sub = readEbmlElement(bytes, sp) ?: break
                    when (sub.id) {
                        ID_CUE_TIME -> if (sub.size in 1..8) cueTime = readUnsignedInt(bytes, sub.dataOffset, sub.size.toInt())
                        ID_CUE_TRACK_POSITIONS -> {
                            var trk = -1
                            var dur = 0L
                            var tp = sub.dataOffset
                            val tEnd = min(sub.endOffset, sEnd)
                            while (tp < tEnd) {
                                val tSub = readEbmlElement(bytes, tp) ?: break
                                when (tSub.id) {
                                    ID_CUE_TRACK -> if (tSub.size in 1..4) trk = readUnsignedInt(bytes, tSub.dataOffset, tSub.size.toInt()).toInt()
                                    ID_CUE_DURATION -> if (tSub.size in 1..8) dur = readUnsignedInt(bytes, tSub.dataOffset, tSub.size.toInt())
                                }
                                if (tSub.size < 0 || tSub.endOffset <= tp) break
                                tp = tSub.endOffset
                            }
                            if (trk in wantedTracks) positions.add(trk to dur)
                        }
                    }
                    if (sub.size < 0 || sub.endOffset <= sp) break
                    sp = sub.endOffset
                }
                if (cueTime >= 0L && positions.isNotEmpty()) {
                    val startMs = (cueTime * timestampScaleNs) / 1_000_000L
                    for ((trk, rawDur) in positions) {
                        val durMs = (rawDur * timestampScaleNs) / 1_000_000L
                        out.getOrPut(trk) { ArrayList(256) }.add(startMs to durMs)
                    }
                }
            }
            if (cp.size < 0 || cp.endOffset <= p) break
            p = cp.endOffset
        }
        return out
    }

    private fun sliceOrFetch(head: ByteArray, offset: Long, len: Int, budget: RangeBudget): ByteArray? {
        return if (offset >= 0 && offset + 16 <= head.size) {
            head.copyOfRange(offset.toInt(), min(head.size, (offset + len).toInt()))
        } else {
            budget.fetch(offset, len)
        }
    }

    private fun fetchElementBytes(
        head: ByteArray,
        offset: Long,
        expectedId: Long,
        maxBytes: Int,
        budget: RangeBudget
    ): ByteArray? {
        val header = if (offset >= 0 && offset + 16 <= head.size) {
            head.copyOfRange(offset.toInt(), min(head.size, (offset + 16).toInt()))
        } else {
            budget.fetch(offset, 16) ?: return null
        }
        val el = readEbmlElement(header, 0) ?: return null
        if (el.id != expectedId || el.size <= 0) return null
        val totalLen = (el.dataOffset + el.size).toInt().coerceAtMost(maxBytes)
        if (offset >= 0 && offset + totalLen <= head.size) {
            return head.copyOfRange(offset.toInt(), (offset + totalLen).toInt())
        }
        return budget.fetch(offset, totalLen)
    }

    private data class EbmlElement(val id: Long, val size: Long, val dataOffset: Int) {
        val endOffset: Int
            get() = if (size < 0) Int.MAX_VALUE else (dataOffset + size).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    }

    private fun readEbmlElement(bytes: ByteArray, offset: Int): EbmlElement? {
        if (offset >= bytes.size) return null
        val id = readVint(bytes, offset, keepMarker = true) ?: return null
        val size = readVint(bytes, offset + id.length, keepMarker = false) ?: return null
        return EbmlElement(id = id.value, size = size.value, dataOffset = offset + id.length + size.length)
    }

    private data class Vint(val value: Long, val length: Int)

    private fun readVint(bytes: ByteArray, offset: Int, keepMarker: Boolean): Vint? {
        if (offset >= bytes.size) return null
        val first = bytes[offset].toInt() and 0xFF
        if (first == 0) return null
        var mask = 0x80
        var length = 1
        while (length <= 8 && (first and mask) == 0) {
            mask = mask ushr 1
            length++
        }
        if (length > 8 || offset + length > bytes.size) return null
        var value = (if (keepMarker) first else (first and (mask - 1))).toLong()
        for (i in 1 until length) {
            value = (value shl 8) or (bytes[offset + i].toLong() and 0xFFL)
        }
        // Unknown-size EBML sentinel (all value bits = 1)
        if (!keepMarker && length == 8 && value == 0x00FFFFFFFFFFFFFFL) value = -1L
        return Vint(value, length)
    }

    private fun readUnsignedInt(bytes: ByteArray, offset: Int, len: Int): Long {
        if (offset + len > bytes.size) return 0L
        var v = 0L
        for (i in 0 until len) v = (v shl 8) or (bytes[offset + i].toLong() and 0xFFL)
        return v
    }

    // ========== MP4 (`moov` sample tables) ==========

    private fun parseMp4(head: ByteArray, budget: RangeBudget): List<EmbeddedSubtitleTrack> {
        var filePos = 0L
        var moovOffset = -1L
        var moovSize = -1L
        var boxes = 0
        while (boxes++ < 64) {
            val boxHdr = if (filePos >= 0 && filePos + 16 <= head.size) {
                head.copyOfRange(filePos.toInt(), min(head.size, (filePos + 16).toInt()))
            } else {
                budget.fetch(filePos, 16) ?: break
            }
            if (boxHdr.size < 8) break
            val bb = ByteBuffer.wrap(boxHdr).order(ByteOrder.BIG_ENDIAN)
            var size = bb.int.toLong() and 0xFFFFFFFFL
            val type = bb.int
            var hdrLen = 8L
            if (size == 1L && boxHdr.size >= 16) {
                size = bb.long
                hdrLen = 16L
            } else if (size == 0L) {
                break
            }
            if (type == 0x6D6F6F76 /* moov */) {
                moovOffset = filePos
                moovSize = size
                break
            }
            if (size < hdrLen) break
            filePos += size
        }
        if (moovOffset < 0 || moovSize <= 8 || moovSize > MAX_MOOV_BYTES) return emptyList()
        val moov = if (moovOffset + moovSize <= head.size) {
            head.copyOfRange(moovOffset.toInt(), (moovOffset + moovSize).toInt())
        } else {
            budget.fetch(moovOffset, moovSize.toInt()) ?: return emptyList()
        }
        return parseMp4Moov(moov)
    }

    private fun parseMp4Moov(moov: ByteArray): List<EmbeddedSubtitleTrack> {
        val out = ArrayList<EmbeddedSubtitleTrack>()
        var trackIdx = 0
        forEachChildBox(moov, 8, moov.size) { type, dataStart, dataEnd ->
            if (type != 0x7472616B /* trak */) return@forEachChildBox
            val id = trackIdx++
            var handler = ""
            var timescale = 1000L
            var lang: String? = null
            var stts: List<Pair<Int, Long>> = emptyList()
            forEachChildBox(moov, dataStart, dataEnd) { mType, mStart, mEnd ->
                if (mType != 0x6D646961 /* mdia */) return@forEachChildBox
                forEachChildBox(moov, mStart, mEnd) { cType, cStart, cEnd ->
                    when (cType) {
                        0x68646C72 /* hdlr */ -> if (cEnd - cStart >= 12) {
                            handler = String(moov, cStart + 8, 4, Charsets.US_ASCII)
                        }
                        0x6D646864 /* mdhd */ -> if (cEnd - cStart >= 24) {
                            val version = moov[cStart].toInt() and 0xFF
                            val bb = ByteBuffer.wrap(moov, cStart, cEnd - cStart).order(ByteOrder.BIG_ENDIAN)
                            timescale = if (version == 1 && cEnd - cStart >= 32) {
                                bb.position(20); bb.int.toLong() and 0xFFFFFFFFL
                            } else {
                                bb.position(12); bb.int.toLong() and 0xFFFFFFFFL
                            }
                        }
                        0x6D696E66 /* minf */ -> {
                            forEachChildBox(moov, cStart, cEnd) { sType, sStart, sEnd ->
                                if (sType != 0x7374626C /* stbl */) return@forEachChildBox
                                forEachChildBox(moov, sStart, sEnd) { tType, tStart, tEnd ->
                                    if (tType == 0x73747473 /* stts */ && tEnd - tStart >= 8) {
                                        val bb = ByteBuffer.wrap(moov, tStart + 4, tEnd - tStart - 4).order(ByteOrder.BIG_ENDIAN)
                                        val count = bb.int.coerceIn(0, (tEnd - tStart - 8) / 8)
                                        val list = ArrayList<Pair<Int, Long>>(count)
                                        repeat(count) {
                                            list.add(bb.int to (bb.int.toLong() and 0xFFFFFFFFL))
                                        }
                                        stts = list
                                    }
                                }
                            }
                        }
                    }
                }
            }
            if (handler in setOf("sbtl", "subt", "text") && stts.isNotEmpty() && timescale > 0L) {
                val cues = ArrayList<SyncCue>()
                var ticks = 0L
                for ((cnt, delta) in stts) {
                    repeat(cnt.coerceAtMost(20_000)) {
                        val sMs = (ticks * 1_000L) / timescale
                        val durMs = ((delta * 1_000L) / timescale).coerceAtLeast(0L)
                        if (durMs in 150L..10_000L) cues.add(SyncCue(sMs, sMs + durMs))
                        ticks += delta
                        if (cues.size >= 20_000) return@repeat
                    }
                }
                if (cues.size >= MIN_CUES) {
                    out.add(EmbeddedSubtitleTrack(id, lang, isForced = false, cues = SubtitleSpeechParser.mergeOverlapping(cues)))
                }
            }
        }
        return out.sortedByDescending { it.cues.size }
    }

    private inline fun forEachChildBox(
        bytes: ByteArray,
        start: Int,
        end: Int,
        action: (type: Int, dataStart: Int, dataEnd: Int) -> Unit
    ) {
        var pos = start
        while (pos + 8 <= end) {
            val bb = ByteBuffer.wrap(bytes, pos, end - pos).order(ByteOrder.BIG_ENDIAN)
            val size = bb.int.toLong() and 0xFFFFFFFFL
            val type = bb.int
            if (size < 8 || pos + size > end) break
            action(type, pos + 8, (pos + size).toInt())
            pos += size.toInt()
        }
    }
}
