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
}
