package dev.mailflow.m3

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files

class AlertParityTest {
    private val first = "ced8c4bc-7ddd-477b-aaf2-449f310db86c"
    private val second = "ac9ad292-def9-4417-b60e-cea6eaa84537"
    private val third = "0723667c-83ce-4d90-9c67-a4ca46083d57"

    private fun mail(id: String, folder: String = "INBOX", sender: String = "홍길동", subject: String = "회의") =
        json("id" to id, "folder" to folder, "fromName" to sender, "subject" to subject)

    private fun fails(message: String, block: () -> Unit) {
        var failed = false
        try { block() } catch (_: Exception) { failed = true }
        assertTrue(message, failed)
    }

    @Test fun prioritiesNormalizeLikeWebAndRejectUnknownValues() {
        assertTrue(normalizedPushPriorities(null).values.all { it == "high" })
        assertEquals(pushPriorityCategories, normalizedPushPriorities(null).keys.toList())
        val raw = json("primary" to "normal", "newsletter" to "very-low", "social" to "urgent", "unknown" to "low")
        val normalized = normalizedPushPriorities(raw)
        assertEquals("normal", normalized["primary"])
        assertEquals("very-low", normalized["newsletter"])
        assertEquals("high", normalized["social"])
        assertEquals("high", normalized["promotion"])
        assertEquals(pushPriorityCategories, normalized.keys.toList())
        val objectValue = normalizedPushPrioritiesObject(raw)
        assertEquals("normal", notificationPriority(objectValue, "primary"))
        assertEquals("high", notificationPriority(JSONObject(), "unknown"))
    }

    @Test fun foregroundAnnouncementUsesNewestEligibleMessageAndIgnoresInvalidEvents() {
        val rows = listOf(
            IncomingMail(first, "INBOX", "가", "첫째", "primary"),
            IncomingMail(second, "INBOX", "나", "둘째", "newsletter")
        )
        val announcement = requireNotNull(foregroundAnnouncement(rows, 2))
        assertEquals(listOf(first, second), announcement.ids)
        assertEquals("나", announcement.sender)
        assertEquals("둘째", announcement.subject)
        assertEquals(2, announcement.count)
        assertTrue(announcementText(announcement).contains("2"))
        assertTrue(announcementText(announcement).contains("둘째"))
        val single = requireNotNull(foregroundAnnouncement(rows.take(1)))
        assertTrue(announcementText(single).contains("가"))
        assertFalse(announcementText(single).contains("2개"))
        assertNull(foregroundAnnouncement(emptyList()))
        val blank = foregroundAnnouncement(listOf(IncomingMail(first, "INBOX", "", "", null)))
        assertEquals(tr("새 메일"), blank?.sender)
        assertEquals(tr("제목 없음"), blank?.subject)
        // A new_messages event for a custom folder or muted account yields nothing.
        val event = json("type" to "new_messages", "folder" to "Projects", "alertCount" to 1,
            "alertMessages" to JSONArray().put(mail(first)))
        assertEquals(emptyList<IncomingMail>(), incomingMail(event))
        val inbox = json("type" to "new_messages", "folder" to "INBOX", "alertCount" to 1,
            "alertMessages" to JSONArray().put(mail(first)))
        assertEquals(1, incomingMail(inbox).size)
    }

    @Test fun reconciliationRejectsMalformedOrUnexpectedResponses() {
        val pending = setOf(first, second)
        val ok = requireNotNull(stillNewOutcome(pending, json(
            "messages" to JSONArray().put(json("id" to first)), "unreadCount" to 4
        )))
        assertEquals(setOf(first), ok.stillNew)
        assertEquals(4, ok.unreadCount)
        assertNull(stillNewOutcome(pending, JSONObject()))
        assertNull(stillNewOutcome(pending, json("messages" to "not-an-array")))
        assertNull(stillNewOutcome(pending, json("messages" to JSONArray().put(json("id" to third)))))
        assertNull(stillNewOutcome(pending, json("messages" to JSONArray().put(json("id" to "bad")))))
        assertNull(stillNewOutcome(pending, json("messages" to JSONArray().put(json("id" to first))
            .put(json("id" to first)))))
        assertNull(stillNewOutcome(pending, json("messages" to JSONArray(), "unreadCount" to -1)))
        assertNull(stillNewOutcome(pending, json("messages" to JSONArray(), "unreadCount" to "3")))
        val noneLeft = requireNotNull(stillNewOutcome(pending, json("messages" to JSONArray())))
        assertTrue(noneLeft.stillNew.isEmpty())
        assertNull(noneLeft.unreadCount)
        assertNull(stillNewOutcome(pending, json("messages" to JSONArray(), "unreadCount" to 2.5)))
        val empty = requireNotNull(stillNewOutcome(emptySet(), json("messages" to JSONArray(), "unreadCount" to 0)))
        assertTrue(empty.stillNew.isEmpty())
        assertEquals(0, empty.unreadCount)
        assertNull(stillNewOutcome(emptySet(), json("messages" to JSONArray().put(json("id" to first)))))
    }

    @Test fun archiveActionOnlyDismissesOnConfirmedArchiveOrReportsMissingFolder() {
        assertEquals(AlertArchiveResult.ARCHIVED,
            alertArchiveOutcome(json("archived" to JSONArray().put(first)), first))
        assertEquals(AlertArchiveResult.NO_ARCHIVE_FOLDER,
            alertArchiveOutcome(json("archived" to JSONArray(), "noArchiveFolder" to JSONArray().put("acct")), first))
        assertEquals(AlertArchiveResult.OPEN,
            alertArchiveOutcome(json("archived" to JSONArray().put(second)), first))
        assertEquals(AlertArchiveResult.OPEN, alertArchiveOutcome(JSONObject(), first))
    }

    @Test fun soundCatalogKeepsWireIdsHasNeutralNamesAndShortOriginalEffects() {
        val expected = listOf("tritone", "marimba", "xylophone", "belltower", "vibraphone",
            "fanfare", "windchimes", "bamboo", "orchestra", "slack", "tweet")
        assertEquals(listOf("none") + expected + "custom", notificationSoundIds)
        assertEquals(expected, builtInSoundOptions.map { it.id })
        assertEquals(11, builtInSoundOptions.size)
        assertEquals("tritone", notificationSoundId(null))
        assertEquals("tritone", notificationSoundId(""))
        assertEquals("none", notificationSoundId("none"))
        assertEquals("custom", notificationSoundId("custom"))
        assertEquals("marimba", notificationSoundId("marimba"))
        assertEquals("tritone", notificationSoundId("../../etc/passwd"))
        assertNull(synthesizeNotificationSound("none"))
        assertNull(synthesizeNotificationSound("custom"))
        assertNull(synthesizeNotificationSound("unknown"))

        val banned = listOf("iphone", "아이폰", "apple", "slack", "슬랙", "tweet", "트윗",
            "marimba", "마림바", "xylophone", "실로폰", "bell tower", "belltower", "vibraphone",
            "비브라폰", "fanfare", "팡파르", "wind chimes", "windchimes", "윈드차임", "bamboo",
            "밤부", "orchestra", "오케스트라", "tritone")
        for (option in builtInSoundOptions) {
            assertTrue(option.id, option.label.isNotBlank())
            assertTrue(option.id, option.description.isNotBlank())
            val text = (option.label + " " + option.description).lowercase()
            for (word in banned) assertFalse("${option.id}: $word", text.contains(word))
        }

        val maxSamples = 600 * 44_100 / 1000
        val effects = expected.map { id ->
            val pcm = requireNotNull(synthesizeNotificationSound(id)) { id }
            assertTrue(id, pcm.isNotEmpty())
            assertTrue(id, pcm.size <= maxSamples)
            assertTrue(id, pcm.any { it.toInt() != 0 })
            val again = requireNotNull(synthesizeNotificationSound(id))
            assertTrue(id, pcm.contentEquals(again))
            assertTrue(id, notificationSoundMillis(id) in 50..600)
            pcm
        }
        for (i in effects.indices) {
            for (j in i + 1 until effects.size) {
                assertFalse("${expected[i]}/${expected[j]}", effects[i].contentEquals(effects[j]))
            }
        }
        assertEquals(2 * 1024 * 1024, MAX_CUSTOM_SOUND_BYTES)
    }

    @Test fun customSoundImportSanitizesNamesLimitsSizeAndNeverCollides() {
        assertFalse(withinCustomSoundLimit(0))
        assertTrue(withinCustomSoundLimit(1))
        assertTrue(withinCustomSoundLimit(MAX_CUSTOM_SOUND_BYTES.toLong()))
        assertFalse(withinCustomSoundLimit(MAX_CUSTOM_SOUND_BYTES.toLong() + 1))
        assertEquals("a b", customSoundDisplayName(" a\u0000b "))
        assertEquals("audio", customSoundDisplayName("   "))
        assertTrue(customSoundDisplayName("x".repeat(500)).length <= 120)

        assertEquals("", customSoundExtension("noext"))
        assertEquals("", customSoundExtension("bad.ext!"))
        assertEquals(".mp3", customSoundExtension("../../evil.MP3"))
        assertEquals("custom_tok.mp3", customSoundFileName("../../evil.MP3", "tok"))
        assertEquals("custom_tok", customSoundFileName("...", "tok"))
        assertEquals("custom_badtok.gz", customSoundFileName("a.tar.gz", "../bad:tok"))
        val generated = customSoundFileName("a.ogg", "../..")
        assertTrue(generated.startsWith("custom_"))
        assertFalse('/' in generated || '\\' in generated || generated.startsWith("."))
        assertTrue(generated.endsWith(".ogg"))
    }

    @Test fun failedCustomSoundInstallLeavesPreviousFileIntact() {
        val dir = Files.createTempDirectory("mailflow-sound-test-").toFile()
        try {
            val previous = File(dir, "custom_previous.ogg")
            previous.writeBytes("previous-sound".toByteArray())
            val newName = "custom_new.ogg"

            fails("validation failure") {
                installCustomSound(dir, newName, byteArrayOf(1, 2, 3),
                    validate = { error("invalid audio") }, commit = { true })
            }
            assertEquals("previous-sound", previous.readText())
            assertFalse(File(dir, newName).exists())
            assertFalse(dir.listFiles()!!.any { it.name.endsWith(".tmp") })

            fails("commit refusal") {
                installCustomSound(dir, newName, byteArrayOf(1, 2, 3),
                    validate = { assertTrue(it.isFile) }, commit = { false })
            }
            assertEquals("previous-sound", previous.readText())
            assertFalse(File(dir, newName).exists())
            assertFalse(dir.listFiles()!!.any { it.name.endsWith(".tmp") })

            fails("commit exception") {
                installCustomSound(dir, newName, byteArrayOf(1, 2, 3),
                    validate = { assertTrue(it.isFile) }, commit = { error("disk failure") })
            }
            assertEquals("previous-sound", previous.readText())
            assertFalse(File(dir, newName).exists())

            val existing = File(dir, "custom_taken.ogg")
            existing.writeBytes("existing".toByteArray())
            fails("collision") {
                installCustomSound(dir, "custom_taken.ogg", byteArrayOf(9, 9),
                    validate = { assertTrue(it.isFile) }, commit = { true })
            }
            assertEquals("existing", existing.readText())

            var validated: File? = null
            val installed = installCustomSound(dir, newName, byteArrayOf(4, 5, 6),
                validate = { candidate -> validated = candidate; assertTrue(candidate.isFile) },
                commit = { candidate -> assertEquals(newName, candidate.name); true })
            assertNotNull(validated)
            assertEquals(newName, installed.name)
            assertTrue(installed.readBytes().contentEquals(byteArrayOf(4, 5, 6)))
            assertEquals("previous-sound", previous.readText())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun badgePreferencesAndNumbersStayOffWhenDisabledOrEmpty() {
        assertEquals(7, appBadgeNumber(true, 7))
        assertNull(appBadgeNumber(true, 0))
        assertNull(appBadgeNumber(true, -1))
        assertNull(appBadgeNumber(true, null))
        assertNull(appBadgeNumber(false, 7))
        assertTrue(showAppBadge(JSONObject()))
        assertTrue(showAppBadge(json("showAppBadge" to true)))
        assertFalse(showAppBadge(json("showAppBadge" to false)))
    }
}
