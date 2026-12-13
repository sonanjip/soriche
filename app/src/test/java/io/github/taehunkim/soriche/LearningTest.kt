package io.github.taehunkim.soriche

import io.github.taehunkim.soriche.archive.Sample
import io.github.taehunkim.soriche.learning.*
import io.github.taehunkim.soriche.rules.*
import org.junit.Assert.*
import org.junit.Test

class LearningTest {
    private val proposal = Proposal("0:fake.app", "ads", Action.REMOVE, 20)
    private fun sample(i: Int, event: String = "USER_DISMISSED") =
        Sample("life-$i", proposal.identity, proposal.category, "", "", "[]", "fake@1", event, false, i.toLong())

    @Test fun rejectToolCallsExtraFieldsAndWrongEvidenceType() {
        val valid = """{"identity":"0:fake.app","category":"ads","action":"REMOVE","count":20,"reason":"Recent samples"}"""
        assertEquals(proposal, Proposal.parse(valid))
        assertNull(Proposal.parse(valid.dropLast(1) + ""","tool":"cancel"}"""))
        assertNull(Proposal.parse(valid.replace(":20", """:"20"""")))
        assertNull(Proposal.parse(valid + " {}"))
    }

    @Test fun acceptsOneSurroundingCodeFenceOnly() {
        val valid = """{"identity":"0:fake.app","category":"ads","action":"REMOVE","count":20,"reason":"Recent samples"}"""
        assertEquals(proposal, Proposal.parse("```json\n$valid\n```"))
        assertEquals(proposal, Proposal.parse("  ```\n$valid\n```\n"))
        assertNull(Proposal.parse("Here you go:\n```json\n$valid\n```"))
        assertNull(Proposal.parse("```json\n$valid\n```\nDone."))
        assertNull(Proposal.parse("```json\n$valid {}\n```"))
    }

    @Test fun removalRequiresIndependentEvidenceWithoutContradictions() {
        val evidence = (1..20).map { sample(it) }
        assertTrue(validEvidence(proposal, evidence, false))
        assertFalse(validEvidence(proposal, List(20) { sample(1) }, false))
        assertFalse(validEvidence(proposal, evidence.dropLast(1) + sample(20, "CLICK_REMOVED"), false))
        assertFalse(validEvidence(proposal, evidence, true))
        assertFalse(validEvidence(proposal, evidence.map { it.copy(kind = "SELF_DISMISSED") }, false))
    }

    @Test fun removalReasonsNeverInferMissingInteraction() {
        assertEquals("CLICK_REMOVED", removalKind(1, false))
        assertEquals("USER_DISMISSED", removalKind(2, false))
        assertEquals("USER_DISMISSED_ALL", removalKind(3, false))
        assertEquals("SOURCE_CANCELLED", removalKind(8, false))
        assertEquals("OTHER_REMOVAL", removalKind(10, false))
        assertEquals("SELF_DISMISSED", removalKind(10, true))
        assertEquals("GROUP_CHANGE", removalKind(12, false))
    }

    @Test fun learningSummaryRoundTripsAndSupportsLegacyFormat() {
        val summary = LearningSummary(
            identity = "0:fake.app",
            category = "ads",
            action = Action.REMIND,
            outcome = LearningOutcome.RULE_UPDATED,
            count = 40,
            dismissed = 1,
            opened = 39,
            previousAction = Action.REMOVE,
            previousModel = "m@1",
            model = "m@2",
            defaultOutcome = DefaultOutcome(
                category = "ads",
                fromAction = Action.KEEP,
                toAction = Action.REMIND,
                applied = true,
                reverted = false,
                count = 60,
                dismissed = 1,
                opened = 59,
                supporting = listOf("0:fake.app", "0:fake.other"),
            ),
        )
        assertEquals(summary, LearningSummary.parse(summary.toJson()))
        val legacy = LearningSummary.parse("0:fake.app / ads / REMOVE / 20")
        assertEquals(
            LearningSummary("0:fake.app", "ads", Action.REMOVE, LearningOutcome.SUGGESTED, 20),
            legacy,
        )
        assertNull(LearningSummary.parse("malformed"))
        assertNull(LearningSummary.parse(""))
    }

    @Test fun versionEvidenceRoundTripsAndRejectsInvalidValues() {
        val evidence = VersionEvidence(
            count = 40,
            dismissed = 38,
            opened = 2,
            supporting = listOf(AppIdentity(0, "fake.a"), AppIdentity(0, "fake.b")),
        )
        assertEquals(evidence, VersionEvidence.parse(evidence.toJson()))
        assertNull(VersionEvidence.parse(null))
        assertNull(VersionEvidence.parse("""{"count":-1,"dismissed":0,"opened":0}"""))
    }

    @Test fun proposalSupportsSubScopesAndClassificationRulesWithStrictValidation() {
        val subAction = Proposal.parse(
            """{"identity":"0:fake.app","category":"utility","channel":"promo","contains":"[특가]","aiCondition":null,"action":"REMOVE","count":20,"reason":"Promo items dismissed"}""",
        )
        assertEquals(
            Proposal("0:fake.app", "utility", Action.REMOVE, 20, ProposalKind.ACTION, channel = "promo", contains = "[특가]"),
            subAction,
        )

        val clsProposal = Proposal.parse(
            """{"kind":"classify","identity":"0:fake.app","category":"ads","channel":"mkt","contains":null,"aiCondition":"특가 쿠폰 안내","count":4,"reason":"Consistent corrections"}""",
        )
        assertEquals(
            Proposal("0:fake.app", "ads", Action.KEEP, 4, ProposalKind.CLASSIFY, channel = "mkt", aiCondition = "특가 쿠폰 안내"),
            clsProposal,
        )

        // Classification rule without any condition must be rejected.
        assertNull(Proposal.parse(
            """{"kind":"classify","identity":"0:fake.app","category":"ads","channel":null,"contains":null,"aiCondition":null,"count":4,"reason":"Too broad"}""",
        ))
        // Control characters or structural delimiters in condition must be rejected.
        assertNull(Proposal.parse(
            """{"identity":"0:fake.app","category":"ads","contains":"bad`text","action":"REMOVE","count":20,"reason":"Bad"}""",
        ))

        // Sub-scoped validEvidence succeeds even when non-matching items in the same (app, category) were clicked.
        val mixedRows = (1..20).map {
            Sample("p-$it", "0:fake.app", "utility", "[특가] 쿠폰 $it", "", "[]", "fake@1", "USER_DISMISSED", false, it.toLong(), channel = "promo")
        } + (21..30).map {
            Sample("o-$it", "0:fake.app", "utility", "배송 출발 $it", "", "[]", "fake@1", "CLICK_REMOVED", false, it.toLong(), channel = "orders")
        }
        assertTrue(validEvidence(subAction!!, mixedRows, counterexample = false))
        assertFalse(validEvidence(Proposal("0:fake.app", "utility", Action.REMOVE, 30), mixedRows, counterexample = false))
    }
}
