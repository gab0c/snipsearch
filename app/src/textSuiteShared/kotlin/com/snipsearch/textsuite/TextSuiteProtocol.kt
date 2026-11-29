package com.snipsearch.textsuite

import android.os.Bundle
import java.security.MessageDigest
import java.util.Base64

internal data class ProtocolEvent(
    val proto: String = TextSuiteVersions.PROTOCOL_VERSION,
    val inv: String,
    val seq: Int,
    val type: String,
    val id: String,
    val part: Int,
    val totalParts: Int,
    val sha256: String,
    val payload: String,
) {
    /** Total UTF-8 byte size across all encoded keys and values sent over Binder. */
    fun totalEncodedBytes(): Int =
        KEY_PROTO.utf8Len() + proto.utf8Len() +
            KEY_INV.utf8Len() + inv.utf8Len() +
            KEY_SEQ.utf8Len() + seq.toString().utf8Len() +
            KEY_TYPE.utf8Len() + type.utf8Len() +
            KEY_ID.utf8Len() + id.utf8Len() +
            KEY_PART.utf8Len() + part.toString().utf8Len() +
            KEY_TOTAL_PARTS.utf8Len() + totalParts.toString().utf8Len() +
            KEY_SHA256.utf8Len() + sha256.utf8Len() +
            KEY_PAYLOAD.utf8Len() + payload.utf8Len()

    fun toBundle(): Bundle {
        val size = totalEncodedBytes()
        require(size <= TextSuiteProtocol.MAX_EVENT_BYTES) {
            "ProtocolEvent exceeds ${TextSuiteProtocol.MAX_EVENT_BYTES} bytes: $size"
        }
        require('\n' !in payload && '\r' !in payload) { "ProtocolEvent payload must be single-line" }
        return Bundle().apply {
            putString(KEY_PROTO, proto)
            putString(KEY_INV, inv)
            putInt(KEY_SEQ, seq)
            putString(KEY_TYPE, type)
            putString(KEY_ID, id)
            putInt(KEY_PART, part)
            putInt(KEY_TOTAL_PARTS, totalParts)
            putString(KEY_SHA256, sha256)
            putString(KEY_PAYLOAD, payload)
        }
    }

    companion object {
        const val KEY_PROTO = "snip_proto"
        const val KEY_INV = "snip_inv"
        const val KEY_SEQ = "snip_seq"
        const val KEY_TYPE = "snip_type"
        const val KEY_ID = "snip_id"
        const val KEY_PART = "snip_part"
        const val KEY_TOTAL_PARTS = "snip_total_parts"
        const val KEY_SHA256 = "snip_sha256"
        const val KEY_PAYLOAD = "snip_payload"
    }
}

private fun String.utf8Len(): Int = toByteArray(Charsets.UTF_8).size

internal object TextSuiteProtocol {
    const val MAX_EVENT_BYTES = 16_384

    const val TYPE_BEGIN = "BEGIN"
    const val TYPE_META = "META"
    const val TYPE_GEOMETRY_ORACLE = "GEOMETRY_ORACLE"
    const val TYPE_FIXTURE_CHUNK = "FIXTURE_CHUNK"
    const val TYPE_FIXTURE_END = "FIXTURE_END"
    const val TYPE_PREVIEW_CHUNK = "PREVIEW_CHUNK"
    const val TYPE_PREVIEW_END = "PREVIEW_END"
    const val TYPE_LIFECYCLE = "LIFECYCLE"
    const val TYPE_COMPLETE = "COMPLETE"
    const val TYPE_ERROR = "ERROR"

    fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    fun sha256Hex(text: String): String = sha256Hex(text.toByteArray(Charsets.UTF_8))

    /**
     * Splits arbitrary [rawBytes] into base64-encoded chunk events followed by a terminal `*_END`
     * verification event, guaranteeing every emitted [ProtocolEvent.totalEncodedBytes] <= [MAX_EVENT_BYTES].
     */
    fun chunkBinaryPayload(
        inv: String,
        chunkType: String,
        endType: String,
        id: String,
        rawBytes: ByteArray,
        nextSeq: () -> Int,
        maxEventBytes: Int = MAX_EVENT_BYTES,
    ): List<ProtocolEvent> {
        require(maxEventBytes <= MAX_EVENT_BYTES)
        val encoded = Base64.getEncoder().encodeToString(rawBytes)
        val wholeHash = sha256Hex(rawBytes)
        val probe = ProtocolEvent(
            inv = inv,
            seq = 999_999,
            type = chunkType,
            id = id,
            part = 9_999,
            totalParts = 9_999,
            sha256 = "0".repeat(64),
            payload = "",
        )
        val overhead = probe.totalEncodedBytes()
        val maxPayloadLen = (maxEventBytes - overhead).coerceAtLeast(64)
        val slices = if (encoded.isEmpty()) {
            listOf("")
        } else {
            encoded.chunked(maxPayloadLen)
        }
        val totalParts = slices.size
        val events = ArrayList<ProtocolEvent>(totalParts + 1)
        slices.forEachIndexed { idx, chunk ->
            val evt = ProtocolEvent(
                inv = inv,
                seq = nextSeq(),
                type = chunkType,
                id = id,
                part = idx,
                totalParts = totalParts,
                sha256 = sha256Hex(chunk),
                payload = chunk,
            )
            require(evt.totalEncodedBytes() <= maxEventBytes)
            events += evt
        }
        val endPayload = TextSuiteJson.obj {
            put("totalBytes", rawBytes.size)
            put("totalParts", totalParts)
            put("sha256", wholeHash)
        }
        events += ProtocolEvent(
            inv = inv,
            seq = nextSeq(),
            type = endType,
            id = id,
            part = 0,
            totalParts = 1,
            sha256 = sha256Hex(endPayload),
            payload = endPayload,
        )
        return events
    }

    class StreamRecorder(private val inv: String) {
        private var seqCounter = 0
        private val manifestLines = mutableListOf<String>()
        private val completedFixtures = mutableListOf<String>()

        fun nextSeq(): Int = seqCounter++

        fun singleEvent(type: String, id: String, payload: String): ProtocolEvent {
            val evt = ProtocolEvent(
                inv = inv,
                seq = nextSeq(),
                type = type,
                id = id,
                part = 0,
                totalParts = 1,
                sha256 = sha256Hex(payload),
                payload = payload,
            )
            record(evt)
            return evt
        }

        fun chunkedJsonEvents(typeChunk: String, typeEnd: String, id: String, jsonPayload: String, fixtureCompletedId: String? = null): List<ProtocolEvent> {
            val events = chunkBinaryPayload(
                inv = inv,
                chunkType = typeChunk,
                endType = typeEnd,
                id = id,
                rawBytes = jsonPayload.toByteArray(Charsets.UTF_8),
                nextSeq = ::nextSeq,
            )
            events.forEach(::record)
            if (fixtureCompletedId != null && fixtureCompletedId !in completedFixtures) {
                completedFixtures += fixtureCompletedId
            }
            return events
        }

        fun chunkedBytesEvents(typeChunk: String, typeEnd: String, id: String, bytes: ByteArray): List<ProtocolEvent> {
            val events = chunkBinaryPayload(
                inv = inv,
                chunkType = typeChunk,
                endType = typeEnd,
                id = id,
                rawBytes = bytes,
                nextSeq = ::nextSeq,
            )
            events.forEach(::record)
            return events
        }

        fun completeEvent(passed: Boolean): ProtocolEvent {
            val expectedEvents = manifestLines.size
            val manifestSha256 = sha256Hex(manifestLines.joinToString("\n"))
            val payload = TextSuiteJson.obj {
                put("passed", passed)
                put("expectedEvents", expectedEvents)
                putRaw("completedFixtures", TextSuiteJson.stringArr(completedFixtures))
                put("manifestSha256", manifestSha256)
            }
            val evt = ProtocolEvent(
                inv = inv,
                seq = nextSeq(),
                type = TYPE_COMPLETE,
                id = "complete",
                part = 0,
                totalParts = 1,
                sha256 = sha256Hex(payload),
                payload = payload,
            )
            return evt
        }

        private fun record(evt: ProtocolEvent) {
            manifestLines += "${evt.seq}:${evt.type}:${evt.id}:${evt.part}:${evt.totalParts}:${evt.sha256}"
        }
    }
}
