package dev.mailflow.m3

import androidx.compose.ui.text.TextRange
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.OutputStream
import java.time.LocalDateTime

class RichParityTemplateTest {
    @Test fun variablesFillTextNodesOnlyAndKeepCustomPlaceholders() {
        val item = json("name" to "sample", "subject" to "{{ contact.givenName }} / {{ date.month }}",
            "body" to "<p><b>{{ contact.fullName }}</b> {{ add placeholder }} {{ date.longDate }}</p>")
        val contact = json("first_name" to "Jin", "last_name" to "Lee", "display_name" to "민 <img src=x> & 진")
        val snippet = fillSnippet(item, contact, LocalDateTime.of(2026, 2, 3, 4, 5))
        assertEquals("Jin / 2월", snippet.subject)
        assertTrue(snippet.content.text.contains("민 <img src=x> & 진"))
        assertTrue(snippet.content.toHtml().contains("&lt;img"))
        assertTrue(snippet.content.text.contains("{{ add placeholder }}"))
        assertFalse(snippet.content.text.contains("{{ date.longDate }}"))

        val html = """<p><b>{{ contact.givenName }}</b> {{ date.month }} <img src="data:image/png;base64,YWJj" alt="{{ contact.givenName }}"></p>"""
        val filled = fillContactNamesHtml(html, contact)
        assertTrue(filled.contains("""alt="{{ contact.givenName }}""""))
        assertTrue(filled.contains("<b>Jin</b>"))
        assertTrue(filled.contains("{{ date.month }}"))
        assertEquals("{{ contact.givenName }}", templateVariableToken("contact.givenName"))
        assertEquals("{{ add placeholder }}", "{{ add placeholder }}")
    }

    @Test fun deferredNamesFillOnlyContactTokensAndKeepDatesAndEdits() = runBlocking {
        val api = object : MailApi {
            override val demo = false
            override suspend fun request(method: String, path: String, body: JSONObject?, idempotencyKey: String?): Any {
                assertEquals("GET", method)
                assertEquals("/contacts?q=bob%40example.com&limit=500", path)
                return json("contacts" to JSONArray().put(json(
                    "primary_email" to "bob@example.com", "first_name" to "Bob\r\nCc: x",
                    "last_name" to "Jones", "is_auto" to false
                )))
            }
            override suspend fun download(path: String, output: OutputStream) = error("unused")
        }
        val form = MailForm(
            sender = null, to = "Bob <bob@example.com>", cc = "", bcc = "",
            subject = "{{ contact.givenName }} · {{ date.month }}",
            document = MailDocument.fromHtml("<p><strong>My greeting</strong> {{ contact.givenName }} {{ contact.surname }} {{ date.month }} {{ add placeholder }}</p>"),
            files = emptyList(), signature = false
        )
        assertTrue(needsDeferredNames(form))
        assertFalse(needsDeferredNames(form.copy(subject = "Hi", document = MailDocument("contact.givenName"))))
        val filled = fillDeferredNames(api, form)
        assertEquals("Bob Cc: x · {{ date.month }}", filled.subject)
        assertTrue(filled.document.toHtml().contains("<strong>My greeting</strong>"))
        assertTrue(filled.document.text.contains("Jones"))
        assertTrue(filled.document.text.contains("Cc: x Jones"))
        assertTrue(filled.document.text.contains("{{ date.month }}"))
        assertTrue(filled.document.text.contains("{{ add placeholder }}"))
        assertFalse(filled.document.text.contains("{{ contact.surname }}"))
        // A second lookup only runs while tokens remain; on the filled form there is nothing to do.
        assertSame(filled, fillDeferredNames(api, filled))
    }

    @Test fun templateFromFormKeepsSelectedPortionOrTheWholeDraft() {
        val form = MailForm(
            sender = null, to = "bob@example.com", cc = "", bcc = "", subject = "Keep subject",
            document = MailDocument.fromHtml("<p>Hello Bob</p><p>Message body</p>"),
            files = emptyList(), signature = false
        )
        val selected = templateFromForm(form, TextRange(0, 9))
        assertEquals("Hello Bob", selected.content.text)
        assertEquals("Keep subject", selected.subject)
        val collapsed = templateFromForm(form, TextRange(2, 2))
        assertTrue(collapsed.content.text.contains("Message body"))
        val whole = templateFromForm(form, null)
        assertTrue(whole.content.text.contains("Hello Bob") && whole.content.text.contains("Message body"))

        val plain = snippetForInsertion(Snippet(subject = "Hi", content = MailDocument.fromHtml("<p><b>One</b></p><p>Two</p>")), plainText = true)
        assertEquals("One\nTwo", plain.content.text)
        assertTrue(plain.content.marks.isEmpty())
    }
}
