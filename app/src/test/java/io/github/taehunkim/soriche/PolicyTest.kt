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

    @Test fun specificSubScopedRuleOverridesBroaderRuleInSameTier() {
        val broadKeep = Rule("broad", personal, "utility", Action.KEEP, learned = true, order = 0, model = "m@1")
        val promoRemove = Rule("promo", personal, "utility", Action.REMOVE, learned = true, order = 1,
            contains = "[특가]", model = "m@1")
        val aiRemind = Rule("ai", personal, "utility", Action.REMIND, learned = true, order = 2,
            aiCondition = "배송 출발", model = "m@1")

        assertEquals("promo", resolve(personal, "utility", Action.KEEP, listOf(broadKeep, promoRemove, aiRemind),
            emptySet(), fields = listOf("[특가] 쿠폰 도착"), model = "m@1").rule)
        assertEquals(Action.REMIND, resolve(personal, "utility", Action.KEEP, listOf(broadKeep, promoRemove, aiRemind),
            emptySet(), fields = listOf("상품이 출발했습니다"), model = "m@1",
            matchedAiConditions = setOf(normalized("배송 출발"))).action)
        assertEquals("broad", resolve(personal, "utility", Action.REMOVE, listOf(broadKeep, promoRemove, aiRemind),
            emptySet(), fields = listOf("일반 안내"), model = "m@1").rule)
    }

    @Test fun classificationRulePrioritizesManualSpecificAndActiveModel() {
        val categories = setOf("ads", "utility", "personal")
        val learnedChannel = ClassificationRule("c1", personal, "ads", learned = true, channel = "mkt")
        val learnedAiOldModel = ClassificationRule("c2", personal, "ads", learned = true, aiCondition = "특가 홍보", model = "old@1")
        val learnedAiCurrent = ClassificationRule("c3", personal, "ads", learned = true, aiCondition = "특가 홍보", model = "m@1")
        val manualPhrase = ClassificationRule("c4", personal, "utility", learned = false, channel = "mkt", contains = "영수증")

        assertEquals("c4", resolveClassificationRule(
            personal, "mkt", listOf("결제 영수증 안내"),
            listOf(learnedChannel, manualPhrase), categories, emptySet(), model = "m@1",
        )?.id)

        assertNull(resolveClassificationRule(
            personal, "general", listOf("봄맞이 할인"),
            listOf(learnedAiOldModel), categories, emptySet(), model = "m@1",
            conditionScores = mapOf(normalized("특가 홍보") to 0.90f),
        ))

        assertEquals("c3", resolveClassificationRule(
            personal, "general", listOf("봄맞이 할인"),
            listOf(learnedAiCurrent), categories, emptySet(), model = "m@1",
            conditionScores = mapOf(normalized("특가 홍보") to 0.75f),
        )?.id)

        assertNull(resolveClassificationRule(
            personal, "general", listOf("봄맞이 할인"),
            listOf(learnedAiCurrent), categories, emptySet(), model = "m@1",
            conditionScores = mapOf(normalized("특가 홍보") to 0.65f),
        ))
    }

    @Test fun deferredManualChoiceWaitsWhenAiConditionRuleCouldMatch() {
        val cats = listOf(Category("ads", "Ads", ""), Category("utility", "Utility", ""))
        val broadManual = Rule("m1", personal, null, Action.REMOVE, learned = false, order = 1)
        val aiKeep = Rule("m2", personal, null, Action.KEEP, learned = false, order = 0, aiCondition = "결제 안내")
        assertNotNull(categoryIndependentManualChoice(personal, cats, listOf(broadManual), emptySet(), listOf("일반 알림")))
        assertNull(categoryIndependentManualChoice(personal, cats, listOf(broadManual, aiKeep), emptySet(), listOf("일반 알림")))
    }
}
