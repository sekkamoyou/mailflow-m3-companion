package dev.mailflow.m3

import org.junit.Assert.*
import org.junit.Test

class MailResourceTest {
    @Test fun onlyTheCurrentMessagesExactProxyRouteIsReachable() {
        val id = "381c9ffd-e37b-4ceb-91a0-8451e04b6eee"
        val path = "/mail/messages/$id/image?u=https%3A%2F%2Fexample.invalid%2Fphoto.png&w=600"
        val url = MAIL_DOCUMENT_ORIGIN + "api" + path
        assertEquals(path, mailResourcePath(url, id, true))
        assertNull(mailResourcePath(url, id, false))
        assertNull(mailResourcePath(url, id.reversed(), true))
        for (other in listOf("https://external.invalid/api$path","https://mail.invalid.evil/api$path",
            "file:///api$path","content://mail.invalid/api$path",url + "#fragment",url + "&other=1",
            MAIL_DOCUMENT_ORIGIN + "api/auth/me",MAIL_DOCUMENT_ORIGIN + "api/mail/messages/$id/body")) {
            assertNull(mailResourcePath(other, id, true))
        }
    }
}
