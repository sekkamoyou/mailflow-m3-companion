package dev.mailflow.m3

import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class M3AssistantParityTest {
    @Test fun readerChecksCategoryScopeAndReplyPermissionsIndependently() {
        val row = json("id" to "m", "account_id" to "one")
        val account = json("id" to "one", "categorization_enabled" to true)
        val enabled = json("enabled" to true, "features" to json("summarize" to true, "compose" to true))
        val noCompose = enabled.with("features", json("summarize" to true, "compose" to false))
        val noSummary = enabled.with("features", json("summarize" to false, "compose" to true))
        assertTrue(canClassifyMessage(noCompose, row, json(), account))
        assertFalse(canClassifyMessage(noSummary, row, json(), account))
        assertFalse(canClassifyMessage(null, row, json(), account))
        assertFalse(canClassifyMessage(enabled, row.with("category", "social"), json(), account))
        assertFalse(canClassifyMessage(enabled, row, json(), account.with("id", "other")))
        assertTrue(canClassifyMessage(enabled, row, json("categorizationEnabled" to true), null))
        assertTrue(aiReplyAvailable(enabled, false))
        assertFalse(aiReplyAvailable(enabled, true))
        assertFalse(aiReplyAvailable(noCompose, false))
        assertFalse(aiReplyAvailable(noSummary, false))
    }

    @Test fun actionEditorNormalizesLikeWebAndKeepsEmptyListEmpty() {
        val longLabel = "L".repeat(80)
        val longPrompt = "P".repeat(2100)
        val items = listOf(
            AssistantAction("a1", "  Name  ", "  Prompt  "),
            AssistantAction("blank", "   ", "prompt"),
            AssistantAction("noprompt", "Name", " "),
            AssistantAction("long", longLabel, longPrompt)
        ) + (1..40).map { AssistantAction("extra-$it", "L$it", "P$it") }

        val clean = normalizeAssistantActionDrafts(items)
        assertEquals(AI_ACTIONS_MAX, clean.size)
        assertEquals(AssistantAction("a1", "Name", "Prompt"), clean.first())
        assertEquals(60, clean[1].label.length)
        assertEquals(2000, clean[1].prompt.length)
        assertEquals("long", clean[1].id)
        assertTrue(clean.none { it.id == "blank" || it.id == "noprompt" })
        assertTrue(normalizeAssistantActionDrafts(emptyList()).isEmpty())

        val draft = newAssistantActionDraft()
        assertEquals("", draft.label)
        assertEquals("", draft.prompt)
        assertTrue(draft.id.isNotBlank())
        assertTrue(clean.none { it.id == draft.id })
    }

    @Test fun savedActionJsonKeepsStableIdsAndBoundedFields() {
        val clean = normalizeAssistantActionDrafts(
            listOf(AssistantAction("seed-translate-en", "  영어  ", " 지시 "))
        )
        val parsed = assistantActions(json("aiActions" to JSONArray(clean.map { it.jsonValue() })))
        assertEquals(listOf(AssistantAction("seed-translate-en", "영어", "지시")), parsed)
        assertTrue(assistantActions(json("aiActions" to JSONArray())).isEmpty())
    }

    @Test fun extraComposeInstructionIsHonoredWithoutMutatingBasePrompt() {
        val built = composePayload("improve", "Hello team", senderName = "Jordan", signature = "Jordan")
        val unchanged = built.payload.withComposeInstruction("   ")
        assertEquals(built.payload.toString(), unchanged.toString())

        val withExtra = built.payload.withComposeInstruction("Use a friendly tone")
        val baseSystem = built.payload.getJSONArray("messages").getJSONObject(0).str("content")
        val system = withExtra.getJSONArray("messages").getJSONObject(0).str("content")
        assertTrue(system.startsWith(baseSystem))
        assertTrue(system.contains("Additional instruction from the user: Use a friendly tone"))
        assertEquals(
            built.payload.getJSONArray("messages").getJSONObject(1).str("content"),
            withExtra.getJSONArray("messages").getJSONObject(1).str("content")
        )
        // The original payload stays untouched for a later request.
        assertEquals(baseSystem, built.payload.getJSONArray("messages").getJSONObject(0).str("content"))
    }

    @Test fun fixedActionsReusePinnedResultWhileInstructionActionsKeepRunButton() {
        assertFalse(m3AssistantKeepsRunButton("summarize", true))
        assertFalse(m3AssistantKeepsRunButton("translate-ko", true))
        assertFalse(m3AssistantKeepsRunButton("custom-abc", true))
        assertTrue(m3AssistantKeepsRunButton("summarize", false))
        assertTrue(m3AssistantKeepsRunButton("translate-ja", false))
        assertTrue(m3AssistantKeepsRunButton("action", true))
        assertTrue(m3AssistantKeepsRunButton("reply", true))
    }

    @Test fun replyPromptClipsInstructionAndAddsSenderClosing() {
        val long = "x".repeat(MAX_INSTRUCTION_CHARS + 25)
        val result = buildReplyPrompt(
            listOf(ReplyContextMessage("Ana <ana@example.test>", false, null, "Hi")),
            instruction = long, subject = "Re: Hi", senderName = "Jordan", hasSignature = false
        )
        val instruction = result.payload.getJSONArray("messages").getJSONObject(2).str("content")
        assertEquals(
            "Instruction for the reply: " + "x".repeat(MAX_INSTRUCTION_CHARS - 1) + "…",
            instruction
        )
        assertTrue(result.payload.getJSONArray("messages").getJSONObject(0).str("content")
            .contains("Sign off with the name Jordan."))
    }
}
