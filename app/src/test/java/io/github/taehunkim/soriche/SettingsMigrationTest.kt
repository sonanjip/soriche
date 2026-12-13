package io.github.taehunkim.soriche

import io.github.taehunkim.soriche.rules.AppIdentity
import io.github.taehunkim.soriche.rules.Keyword
import io.github.taehunkim.soriche.settings.Configuration
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

class SettingsMigrationTest {
    @Test fun activeLegacyExceptionsAreDeselectedByProfile() {
        val personal = AppIdentity(0, "example.mail")
        val work = AppIdentity(10, personal.pkg)
        val disabled = AppIdentity(0, "example.calendar")
        val original = Configuration(managed = setOf(personal, work, disabled),
            keywords = listOf(Keyword("keyword", "urgent", setOf(personal))))
        val legacy = JSONObject(original.json()).put("apps", JSONArray(listOf(
            JSONObject().put("app", personal.key).put("enabled", true),
            JSONObject().put("app", disabled.key).put("enabled", false),
        )))

        val migrated = Configuration.read(legacy.toString())
        assertEquals(setOf(work, disabled), migrated.managed)
        assertEquals(original.keywords, migrated.keywords)
        assertEquals(migrated, Configuration.read(migrated.json()))
    }

    @Test fun olderSettingsKeepRealtimeAndRequireDefaultReview() {
        val old = JSONObject(Configuration().json()).apply {
            remove("deferClassification")
            remove("autoApplyDefaults")
            remove("defaultChanges")
            remove("defaultProposals")
        }
        val read = Configuration.read(old.toString())
        assertEquals(false, read.deferClassification)
        assertEquals(false, read.autoApplyDefaults)
        assertEquals(emptyList<Any>(), read.defaultChanges)
        assertEquals(emptyList<Any>(), read.defaultProposals)
    }

    @Test fun settingsSavedBeforeRemovalSummariesUseItsDefaults() {
        val old = JSONObject(Configuration(digest = false, digestCount = 50, digestHours = 1).json())
            .apply { remove("digest"); remove("digestCount"); remove("digestHours") }
        val read = Configuration.read(old.toString())
        assertEquals(true, read.digest)
        assertEquals(10, read.digestCount)
        assertEquals(6, read.digestHours)
        val custom = Configuration(digest = false, digestCount = 20, digestHours = 12)
        assertEquals(custom, Configuration.read(custom.json()))
    }

    @Test fun classificationRulesAndExtendedRuleConditionsRoundTripCleanly() {
        val app = AppIdentity(0, "example.shop")
        val cls = io.github.taehunkim.soriche.rules.ClassificationRule(
            id = "c1", app = app, category = "ads", learned = true, order = 0, pinned = false,
            channel = "mkt", channelName = "쇼핑 혜택", contains = "[특가]", aiCondition = "할인 쿠폰 안내",
            model = "fake@1", evidenceCount = 4, learnedAt = 1234L,
        )
        val rule = io.github.taehunkim.soriche.rules.Rule(
            id = "r1", app = app, category = "utility", action = io.github.taehunkim.soriche.rules.Action.REMOVE,
            learned = true, order = 1, contains = "[출석]", model = "fake@1",
            evidenceCount = 22, dismissedCount = 22, openedCount = 0, learnedAt = 5678L,
            channel = "events", channelName = "이벤트", aiCondition = "출석 포인트 적립",
        )
        val config = Configuration(classificationRules = listOf(cls), rules = listOf(rule))
        assertEquals(config, Configuration.read(config.json()))
    }
}
