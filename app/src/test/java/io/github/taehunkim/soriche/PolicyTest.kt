package io.github.taehunkim.soriche

import io.github.taehunkim.soriche.rules.*
import org.junit.Assert.*
import org.junit.Test

class PolicyTest {
    private val personal = AppIdentity(0, "example.mail")
    private val work = AppIdentity(10, "example.mail")

    @Test fun scopedKeywordMatchesNormalizedConversation() {
        val key = Keyword("1", "  ＡlErT ", setOf(work))
        assertTrue(key.matches(work, listOf("An alert arrived")))
        assertFalse(key.matches(personal, listOf("An alert arrived")))
        assertFalse(key.copy(enabled = false).matches(work, listOf("alert")))
        assertFalse(key.copy(text = " ").matches(work, listOf("alert")))
    }

    @Test fun highestScorePicksCategory() {
        assertEquals(0, winner(floatArrayOf(.81f, .72f)))
        assertEquals(1, winner(floatArrayOf(.55f, .62f, .1f)))
        assertEquals(0, winner(floatArrayOf(.5f, .1f)))
        assertNull(winner(floatArrayOf(.49f, .1f)))
        assertNull(winner(floatArrayOf(.95f, Float.NaN)))
        assertNull(winner(floatArrayOf()))
    }

    @Test fun chatGroupFlagSettlesPersonalVersusGroup() {
        val all = setOf("ads", "groups", "personal", "utility")
        assertEquals("personal", conversationCategory("groups", false, all))
        assertEquals("groups", conversationCategory("personal", true, all))
        assertNull(conversationCategory(null, false, all))
        assertEquals("ads", conversationCategory("ads", false, all))
        assertEquals("groups", conversationCategory("groups", null, all))
        assertNull(conversationCategory(null, null, all))
        assertEquals("groups", conversationCategory("groups", false, all - "personal"))
    }

    @Test fun removalSummaryIsDueByCountOrTime() {
        val hour = 3_600_000L
        assertFalse(digestDue(9, 0, hour, 10, 6))
        assertTrue(digestDue(10, 0, hour, 10, 6))
        assertFalse(digestDue(0, 0, 7 * hour, 10, 6))
        assertTrue(digestDue(1, 0, 6 * hour, 10, 6))
        assertFalse(digestDue(1, 0, 6 * hour - 1, 10, 6))
    }

    @Test fun pausedCategoryBeatsManualRemoval() {
        val remove = Rule("r", personal, "ads", Action.REMOVE, false, 0)
        assertEquals(Action.KEEP, resolve(personal, "ads", Action.REMOVE, listOf(remove), setOf("category:ads")).action)
    }

    @Test fun learnedRemovalNeedsEvidenceForCurrentDecisionModel() {
        val remove = Rule("r", personal, "ads", Action.REMOVE, true, 0, model = "old@1")
        assertEquals(Action.KEEP, resolve(personal, "ads", Action.KEEP, listOf(remove), emptySet(), model = "new@1").action)
        assertEquals(Action.REMOVE, resolve(personal, "ads", Action.KEEP, listOf(remove), emptySet(), model = "old@1").action)
    }

    @Test fun manualKeepWinsAndPausedRuleStillProtects() {
        val remove = Rule("r", personal, "ads", Action.REMOVE, false, 0)
        val keep = Rule("k", personal, null, Action.KEEP, false, 1)
        assertEquals(Action.KEEP, resolve(personal, "ads", Action.REMOVE, listOf(remove, keep), emptySet()).action)
        assertEquals(Action.KEEP, resolve(personal, "ads", Action.REMOVE, listOf(remove), setOf("r")).action)
    }
}
