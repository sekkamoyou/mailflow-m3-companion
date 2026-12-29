package dev.mailflow.m3

import org.json.JSONArray
import org.jsoup.Jsoup
import org.junit.Assert.*
import org.junit.Test

class AiTranslationTest {
    @Test fun browserFingerprintsAndLegacyBodyOnlyRenderMatch() {
        val model = PreparedTranslation("안녕 / Hello 😺",
            json("text" to " English / 한글\r\nhttps://example.org/a   Test  "))
        assertEquals(listOf("안녕 / Hello 😺", "English / 한글", "Test"), model.segments)
        // crypto.subtle.digest('SHA-256', new TextEncoder().encode(JSON.stringify(parts)))
        assertEquals("c31b8465895ef723861cb87849415e8b764628fb5f694c4f1827d7beb888439d", model.fullKey)
        assertEquals("814d9bc5ec828eff96c072dc267d3f9e470b8063aed86a0fdac33bb5a11e1b0e", model.legacyKey)
        val rendered = model.render(model.legacyKey!!, listOf("영어 / 한글", "시험"))
        assertNull(rendered.subject)
        assertEquals(" 영어 / 한글\r\nhttps://example.org/a   시험  ", rendered.body.str("text"))
        val title = model.render(model.fullKey, listOf("안녕 😺", "영어", "테스트")).subject
        assertEquals("안녕 😺", title)
    }

    @Test fun htmlIgnoresHiddenTextAndCannotAddLinks() {
        val input = """<p>Hello <b>again</b> <a href="https://example.org">later</a></p>
            <div hidden><b>secret</b></div><span translate="no">leave</span>
            <script>alert("a")</script><style>p {color:red}</style><svg><text>Skip</text></svg>"""
        val model = PreparedTranslation("Title", json("html" to input))
        assertEquals(listOf("Title", "Hello", "again", "later"), model.segments)
        assertEquals("603fb2ae9ab63ee02f7db65b2f74adc6e1f0952396425baf09bc6d141688ae9e", model.fullKey)
        val output = model.render(model.fullKey, listOf("제목", "안녕", "<img src='x'>", "다음"))
        val body = Jsoup.parse(output.body.str("html"))
        assertEquals(1, body.select("a").size)
        assertEquals("https://example.org", body.select("a").attr("href"))
        assertEquals("<img src='x'>", body.select("p b").text())
        assertTrue(body.select("img").isEmpty())
        assertEquals("secret", body.select("[hidden]").text())
    }

    @Test fun hugeMessagesAreSplitAtSafeBoundariesWithNoLoss() {
        val source = "a".repeat(1999) + "😺" + "b".repeat(20000)
        val model = PreparedTranslation("(no subject)", json("text" to source))
        assertNull(model.legacyKey)
        assertTrue(model.segments.all { it.length <= 2000 && !it.last().isHighSurrogate() })
        val batches = translationBatches(model.segments)
        assertTrue(batches.size > 1)
        assertEquals(model.segments, batches.flatten())
        assertEquals(source, model.render(model.fullKey, batches.flatten()).body.str("text"))
        for (batch in batches) {
            val payload = translationRequest(batch)
            assertEquals("translate", payload.str("purpose"))
            assertEquals(batch.size, payload.getInt("bodyTranslationSegmentCount"))
        }
    }

    @Test fun removesEchoAndRejectsMalformedOrUnsafeOutput() {
        val sources = listOf("Hello", "Station → Home")
        assertEquals(listOf("안녕", "Station → Home"),
            readTranslationReply("""```json ["Hello → 안녕", "Station → Home"] ```""", sources))
        for (bad in listOf("", "hello\nworld", "go https://example.org", "a\u0000b", "bad\uD855")) {
            assertThrows(IllegalArgumentException::class.java) { checkedTranslation(JSONArray().put(bad)) }
        }
        assertThrows(IllegalArgumentException::class.java) { readTranslationReply("""["안녕"]""", sources) }
        assertThrows(IllegalArgumentException::class.java) { checkedTranslation(JSONArray().put(42)) }
    }
}
