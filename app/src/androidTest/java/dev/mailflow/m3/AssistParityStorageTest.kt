package dev.mailflow.m3

import android.content.Context
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

class AssistParityStorageTest {
    @Test fun encryptedHistoryIsolatesOwnersAndDeleteAllRemovesBlob() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext
        val owner = "https://parity.example\n" + UUID.randomUUID()
        val history = AiHistory()
        history.attach(EncryptedAiHistoryStore(context, owner), owner)
        history.rememberResult(AiRecord("m1", "summarize", "요약", "private summary"))
        val prefs = context.getSharedPreferences("mailflow_ai", Context.MODE_PRIVATE)
        assertFalse(prefs.all.values.any { it.toString().contains("private summary") })

        val recreated = AiHistory()
        recreated.attach(EncryptedAiHistoryStore(context, owner), owner)
        assertEquals("private summary", recreated.records.single().result)

        val other = AiHistory()
        val otherOwner = owner + "-other"
        other.attach(EncryptedAiHistoryStore(context, otherOwner), otherOwner)
        assertTrue(other.records.isEmpty())

        recreated.deleteAll()
        assertTrue(EncryptedAiHistoryStore(context, owner).load().isEmpty())
        val after = AiHistory()
        after.attach(EncryptedAiHistoryStore(context, owner), owner)
        assertTrue(after.records.isEmpty())
    }
}
