package io.github.taehunkim.soriche

import io.github.taehunkim.soriche.rules.*
import io.github.taehunkim.soriche.settings.Configuration
import io.github.taehunkim.soriche.settings.DefaultChange
import org.junit.Assert.*
import org.junit.Test

class RuleDiffTest {
    private val appA = AppIdentity(0, "example.shop")
    private val appB = AppIdentity(0, "example.mail")
    private val ads = Category("ads", "Ads", "Promotions", Action.KEEP)
    private val base = Configuration(categories = listOf(ads))

    @Test fun learnedRuleAddedIsClassifiedAsRuleAdded() {
        val added = Rule("r1", appA, "ads", Action.REMOVE, learned = true, order = 0, model = "m@1",
            evidenceCount = 20, dismissedCount = 20, openedCount = 0)
        val changes = diffConfiguration(base, base.copy(rules = listOf(added)))
        assertEquals(listOf(ConfigChange.RuleAdded(added)), changes)
    }

    @Test fun learnedRuleActionUpdateReportsOnlyActionChange() {
        val before = Rule("r1", appA, "ads", Action.REMOVE, learned = true, order = 0, model = "m@1",
            evidenceCount = 20, dismissedCount = 20, openedCount = 0)
        val after = before.copy(action = Action.REMIND, evidenceCount = 40, dismissedCount = 20, openedCount = 20)
        val changes = diffConfiguration(base.copy(rules = listOf(before)), base.copy(rules = listOf(after)))
        val updated = changes.single() as ConfigChange.RuleUpdated
        assertEquals(listOf(RuleFieldChange.ActionChanged(Action.REMOVE, Action.REMIND)), updated.changes)
    }

    @Test fun learnedRuleModelOnlyUpdateReportsOnlyModelChange() {
        val before = Rule("r1", appA, "ads", Action.REMOVE, learned = true, order = 0, model = "m@1")
        val after = before.copy(model = "m@2")
        val changes = diffConfiguration(base.copy(rules = listOf(before)), base.copy(rules = listOf(after)))
        val updated = changes.single() as ConfigChange.RuleUpdated
        assertEquals(listOf(RuleFieldChange.ModelChanged("m@1", "m@2")), updated.changes)
    }

    @Test fun editingLearnedRuleIntoManualRuleReportsSourceChange() {
        val before = Rule("r1", appA, "ads", Action.REMOVE, learned = true, order = 0, model = "m@1")
        val after = before.copy(learned = false)
        val changes = diffConfiguration(base.copy(rules = listOf(before)), base.copy(rules = listOf(after)))
        val updated = changes.single() as ConfigChange.RuleUpdated
        assertEquals(listOf(RuleFieldChange.SourceChanged(true, false)), updated.changes)
    }

    @Test fun learnedRuleRemovedMatchingDefaultReportsDefaultAction() {
        val before = Rule("r1", appA, "ads", Action.REMOVE, learned = true, order = 0, model = "m@1")
        val learnedRemoval = diffConfiguration(base.copy(rules = listOf(before)), base, learnedRemoval = true)
        assertEquals(listOf(ConfigChange.RuleRemoved(before, Action.KEEP)), learnedRemoval)

        val manualDeletion = diffConfiguration(base.copy(rules = listOf(before)), base, learnedRemoval = false)
        assertEquals(listOf(ConfigChange.RuleRemoved(before, null)), manualDeletion)
    }

    @Test fun defaultChangeAddedInvalidatedAndRevertedAreDistinct() {
        val def = DefaultChange("ads", Action.REMOVE, Action.KEEP, "m@1", setOf(appA, appB), setOf(appA, appB), 40, 40, 0)
        val added = diffConfiguration(base, base.copy(defaultChanges = listOf(def)))
        assertEquals(listOf(ConfigChange.DefaultAdded(def)), added)

        val invalidated = diffConfiguration(
            base.copy(defaultChanges = listOf(def)),
            base.copy(defaultChanges = listOf(def.copy(invalidated = true))),
        )
        assertEquals(listOf(ConfigChange.DefaultInvalidated(def.copy(invalidated = true))), invalidated)

        val reverted = diffConfiguration(base.copy(defaultChanges = listOf(def)), base)
        assertEquals(listOf(ConfigChange.DefaultReverted(def, Action.KEEP)), reverted)
    }

    @Test fun pauseChangePreservesRuleReferenceWhenAppIsNull() {
        val allAppsRule = Rule("r-all", null, "ads", Action.REMOVE, learned = false, order = 0)
        val before = base.copy(rules = listOf(allAppsRule))
        val after = before.copy(paused = setOf("r-all"))
        val change = diffConfiguration(before, after).single() as ConfigChange.PauseChanged
        assertEquals(allAppsRule, change.rule)
        assertTrue(change.paused)
    }

    @Test fun unreadChangesTrackNetRuleAndDefaultUpdatesUntilRemoved() {
        val r1v1 = Rule("r1", appA, "ads", Action.REMOVE, learned = true, order = 0, model = "m@1")
        val r1v2 = r1v1.copy(action = Action.REMIND)
        val r2v2 = Rule("r2", appB, "ads", Action.REMOVE, learned = true, order = 1, model = "m@1")
        val def = DefaultChange("ads", Action.REMOVE, Action.KEEP, "m@1", setOf(appA, appB), setOf(appA, appB), 40, 40, 0)

        val v0 = base
        val v1 = base.copy(rules = listOf(r1v1))
        val v2 = base.copy(rules = listOf(r1v2, r2v2), defaultChanges = listOf(def))
        val versionsDesc = listOf(2L to v2, 1L to v1, 0L to v0)

        // Only v2 is unread: r1 shows action update REMOVE -> REMIND, r2 shows newly added, ads default shows KEEP -> REMOVE.
        val unreadV2 = unreadChanges(versionsDesc, setOf(2L))
        assertEquals(UnreadRuleBadge.Updated(r1v1, r1v2, listOf(RuleFieldChange.ActionChanged(Action.REMOVE, Action.REMIND))), unreadV2.rules["r1"])
        assertEquals(UnreadRuleBadge.Added(r2v2), unreadV2.rules["r2"])
        assertEquals(UnreadDefaultBadge(Action.KEEP, Action.REMOVE), unreadV2.defaults["ads"])

        // Both v1 and v2 are unread: r1 was added in v1 and updated in v2 -> net unread state is still Added.
        val unreadBoth = unreadChanges(versionsDesc, setOf(1L, 2L))
        assertEquals(UnreadRuleBadge.Added(r1v2), unreadBoth.rules["r1"])
        assertEquals(UnreadRuleBadge.Added(r2v2), unreadBoth.rules["r2"])

        // If v3 later removes r2, r2 no longer has an unread badge.
        val v3 = v2.copy(rules = listOf(r1v2))
        val afterRemoval = unreadChanges(listOf(3L to v3) + versionsDesc, setOf(2L))
        assertNull(afterRemoval.rules["r2"])
        assertNotNull(afterRemoval.rules["r1"])
    }

    @Test fun classificationRulesAndSubScopeFieldChangesProduceStructuredDiffs() {
        val cls1 = ClassificationRule("c1", appA, "ads", learned = true, channel = "mkt", channelName = "혜택")
        val cls2 = cls1.copy(category = "utility", aiCondition = "배송 상태")
        val rBefore = Rule("r1", appA, "utility", Action.REMOVE, learned = false, order = 0, channel = "c_old")
        val rAfter = rBefore.copy(channel = "c_new", aiCondition = "이벤트 안내")

        val v0 = base
        val v1 = base.copy(classificationRules = listOf(cls1), rules = listOf(rBefore))
        val v2 = base.copy(classificationRules = listOf(cls2), rules = listOf(rAfter))

        val addedDiff = diffConfiguration(v0, v1)
        assertTrue(addedDiff.contains(ConfigChange.ClassificationRuleAdded(cls1)))

        val updatedDiff = diffConfiguration(v1, v2)
        val clsUpdate = updatedDiff.filterIsInstance<ConfigChange.ClassificationRuleUpdated>().single()
        assertEquals(
            listOf(
                ClassificationFieldChange.TargetCategoryChanged("ads", "utility"),
                ClassificationFieldChange.AiConditionChanged(null, "배송 상태"),
            ),
            clsUpdate.changes,
        )
        val ruleUpdate = updatedDiff.filterIsInstance<ConfigChange.RuleUpdated>().single()
        assertEquals(
            listOf(
                RuleFieldChange.ChannelChanged("c_old", "c_new"),
                RuleFieldChange.AiConditionChanged(null, "이벤트 안내"),
            ),
            ruleUpdate.changes,
        )

        val unread = unreadChanges(listOf(2L to v2, 1L to v1, 0L to v0), setOf(1L, 2L))
        assertEquals(UnreadClassificationBadge.Added(cls2), unread.classificationRules["c1"])
    }
}
