package io.github.taehunkim.soriche

import io.github.taehunkim.soriche.archive.Sample
import io.github.taehunkim.soriche.archive.Snapshot
import io.github.taehunkim.soriche.learning.extractDeterministicClassificationCandidates
import io.github.taehunkim.soriche.learning.extractSubgroups
import org.junit.Assert.*
import org.junit.Test

class SubgroupsTest {
    private val identity = "0:example.shop"

    @Test fun extractsChannelAndPhraseSubgroupsFromMixedCohort() {
        val clickedOrders = (1..10).map { i ->
            Sample(
                life = "order-$i",
                identity = identity,
                category = "utility",
                title = "배송 출발 안내 #$i",
                body = "주문하신 상품이 출발했습니다",
                conversation = "[]",
                model = "fake@1",
                kind = "CLICK_REMOVED",
                feedback = false,
                id = i.toLong(),
                channel = "orders",
                channelName = "주문/배송",
            )
        }
        val dismissedPromos = (1..20).map { i ->
            Sample(
                life = "promo-$i",
                identity = identity,
                category = "utility",
                title = "[특가] 주말 깜짝 쿠폰 #$i",
                body = "지금 확인하세요",
                conversation = "[]",
                model = "fake@1",
                kind = "USER_DISMISSED",
                feedback = false,
                id = (100 + i).toLong(),
                channel = "promo",
                channelName = "쇼핑 혜택",
            )
        }

        val subgroups = extractSubgroups(clickedOrders + dismissedPromos)
        val promoChannel = subgroups.firstOrNull { it.channel == "promo" }
        assertNotNull(promoChannel)
        assertEquals("쇼핑 혜택", promoChannel!!.channelName)
        assertEquals(20, promoChannel.count)
        assertEquals(20, promoChannel.dismissed)
        assertEquals(0, promoChannel.opened)

        val tagSubgroup = subgroups.firstOrNull { it.contains == "[특가]" }
        assertNotNull(tagSubgroup)
        assertEquals(20, tagSubgroup!!.count)
        assertEquals(0, tagSubgroup.opened)

        assertNull(subgroups.firstOrNull { it.channel == "orders" })
    }

    @Test fun extractsClassificationCandidatesAndRejectsConflictingCorrections() {
        fun snap(i: Int, channel: String, title: String, category: String = "utility", corrected: String? = "ads", feedback: Boolean = false) =
            Snapshot(
                life = "s-$i", revision = 1, key = "k-$i", identity = identity, appLabel = "Shop",
                channel = channel, groupKey = null, postedAt = 1L, capturedAt = 1L,
                title = title, body = "body", conversation = "[]", buttons = "[]", format = "text",
                progress = null, progressMax = 0, indeterminate = false, icon = null, image = null,
                assetsIncomplete = false, protected = false, exceptionId = null, settingsVersion = 0,
                exceptionVersion = 0, category = category, model = "fake@1", feedback = feedback,
                observedFromPost = true, correctedCategory = corrected, correctedAt = if (corrected != null) 10L else null,
                channelName = if (channel == "mkt") "혜택 알림" else "주문 알림",
            )

        val corrections = listOf(
            snap(1, "mkt", "[이벤트] 출석 포인트 1"),
            snap(2, "mkt", "[이벤트] 출석 포인트 2"),
            snap(3, "mkt", "[이벤트] 출석 포인트 3"),
        )
        val untouchedSameChannel = snap(4, "mkt", "[이벤트] 출석 포인트 4", corrected = null)
        val otherChannel = snap(5, "orders", "배송 출발", corrected = "utility")

        val valid = extractDeterministicClassificationCandidates(
            identity = identity,
            targetCategory = "ads",
            correctionsToTarget = corrections,
            allAppSnapshots = corrections + untouchedSameChannel + otherChannel,
        )
        assertTrue(valid.any { it.channel == "mkt" && it.channelName == "혜택 알림" })
        assertTrue(valid.any { it.contains == "[이벤트]" })

        // Adding a conflicting user correction in channel "mkt" to "personal" invalidates the channel candidate.
        val conflicting = snap(6, "mkt", "개인 혜택 문의 답변", corrected = "personal")
        val afterConflict = extractDeterministicClassificationCandidates(
            identity = identity,
            targetCategory = "ads",
            correctionsToTarget = corrections,
            allAppSnapshots = corrections + conflicting,
        )
        assertFalse(afterConflict.any { it.channel == "mkt" })
        assertTrue(afterConflict.any { it.contains == "[이벤트]" })
    }
}
