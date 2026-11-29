package com.snipsearch.textsuite

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TextSuiteProtocolTest {
    @Test
    fun chunkedPayloadEnforcesStrict16KiBTotalEventCapIncludingMetadata() {
        val payload = ByteArray(48_000) { (it % 251).toByte() }
        var seq = 0
        val events = TextSuiteProtocol.chunkBinaryPayload(
            inv = "warm-main",
            chunkType = TextSuiteProtocol.TYPE_PREVIEW_CHUNK,
            endType = TextSuiteProtocol.TYPE_PREVIEW_END,
            id = "commerce_receipt_entities",
            rawBytes = payload,
            nextSeq = { seq++ },
        )
        assertTrue(events.size >= 4)
        for (evt in events) {
            assertTrue(
                "Event seq=${evt.seq} exceeded 16KiB: ${evt.totalEncodedBytes()}",
                evt.totalEncodedBytes() <= TextSuiteProtocol.MAX_EVENT_BYTES,
            )
            assertTrue('\n' !in evt.payload && '\r' !in evt.payload)
        }
        val chunks = events.dropLast(1)
        val reassembled = java.util.Base64.getDecoder().decode(chunks.joinToString("") { it.payload })
        assertTrue(payload.contentEquals(reassembled))
    }

    @Test
    fun jsonEscapesControlCharsAndFormatsFiniteDoublesOnly() {
        val json = TextSuiteJson.obj {
            put("line", "hello\n\"world\"\\ok\u0007")
            put("nan", Double.NaN)
            put("inf", Double.POSITIVE_INFINITY)
            put("val", 0.5)
        }
        assertTrue('\n' !in json && '\r' !in json)
        assertEquals(
            """{"line":"hello\n\"world\"\\ok\u0007","nan":null,"inf":null,"val":0.500000}""",
            json,
        )
    }
}
