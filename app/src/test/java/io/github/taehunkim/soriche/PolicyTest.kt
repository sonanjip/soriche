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

    @Test fun uncertainClassificationKeepsOriginal() {
        assertNull(winner(floatArrayOf(.81f, .72f)))
        assertNull(winner(floatArrayOf(.69f, .1f)))
        assertNull(winner(floatArrayOf(.95f, Float.NaN)))
        assertEquals(0, winner(floatArrayOf(.9f, .5f)))
        assertEquals(0, winner(floatArrayOf(.9f, .75f)))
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
