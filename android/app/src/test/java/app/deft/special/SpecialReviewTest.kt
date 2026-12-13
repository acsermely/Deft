package app.deft.special

import app.deft.catalog.Capability
import app.deft.catalog.GrantLevel
import app.deft.catalog.Risk
import app.deft.flavor.FlavorFeatures
import app.deft.special.SpecialReview.Action
import app.deft.special.SpecialReview.DAY_MS
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpecialReviewTest {
    private val t0 = 1_700_000_000_000L

    @Test
    fun freshGrantDoesNothing() {
        assertEquals(Action.NONE, SpecialReview.decide(t0, null, null, t0 + 29 * DAY_MS))
    }

    @Test
    fun remindsAfterThirtyIdleDays() {
        assertEquals(Action.REMIND, SpecialReview.decide(t0, null, null, t0 + 30 * DAY_MS))
    }

    @Test
    fun recentUseResetsTheClock() {
        val used = t0 + 70 * DAY_MS
        assertEquals(Action.NONE, SpecialReview.decide(t0, used, null, t0 + 95 * DAY_MS))
        assertEquals(Action.REMIND, SpecialReview.decide(t0, used, null, used + 30 * DAY_MS))
    }

    @Test
    fun remindsOncePerThirtyDays() {
        val reminded = t0 + 30 * DAY_MS
        assertEquals(Action.NONE, SpecialReview.decide(t0, null, reminded, t0 + 31 * DAY_MS))
        assertEquals(Action.NONE, SpecialReview.decide(t0, null, reminded, t0 + 59 * DAY_MS))
        assertEquals(Action.REMIND, SpecialReview.decide(t0, null, reminded, t0 + 60 * DAY_MS))
    }

    @Test
    fun reminderBeforeLastUseDoesNotCount() {
        val reminded = t0 + 30 * DAY_MS
        val used = t0 + 40 * DAY_MS
        assertEquals(Action.REMIND, SpecialReview.decide(t0, used, reminded, used + 30 * DAY_MS))
    }

    @Test
    fun revokesAfterNinetyIdleDays() {
        assertEquals(Action.REVOKE, SpecialReview.decide(t0, null, t0 + 60 * DAY_MS, t0 + 90 * DAY_MS))
        assertEquals(Action.REVOKE, SpecialReview.decide(t0, t0 - DAY_MS, null, t0 + 200 * DAY_MS))
    }

    @Test
    fun keepRestartsTheClock() {
        val kept = t0 + 89 * DAY_MS
        assertEquals(Action.NONE, SpecialReview.decide(kept, null, null, t0 + 100 * DAY_MS))
    }

    @Test
    fun clockGoingBackwardsDoesNothing() {
        assertEquals(Action.NONE, SpecialReview.decide(t0, null, null, t0 - 100 * DAY_MS))
    }

    @Test
    fun everySpecialCapabilityHasAWarning() {
        val special = Capability.entries.filter { it.risk == Risk.SPECIAL }
        assertTrue(special.isNotEmpty())
        for (cap in special) assertTrue("${cap.id} needs a warning", cap.warning.isNotBlank())
        for (cap in Capability.entries.filter { it.risk != Risk.SPECIAL }) {
            assertFalse("${cap.id} is not special", cap.persistentWhileActive)
        }
    }

    @Test
    fun firstSpecialCapabilitiesMatchThePlan() {
        val expected = mapOf(
            "apps.list" to null,
            "clipboard.watch" to null,
            "accounts.read" to null,
        )
        // Every capability in this list has a module.
        val live = setOf(
            "apps.list", "clipboard.watch", "accounts.read",
        )
        for ((id, group) in expected) {
            val cap = Capability.fromId(id)!!
            assertEquals(Risk.SPECIAL, cap.risk)
            assertEquals(id, group, cap.exclusiveGroup)
            assertEquals("$id module state", id in live, cap.available)
        }
        // Those three are full-only; the play build has no capability that stays "in use" while active.
        val persistent = Capability.supported.filter { it.persistentWhileActive }.map { it.id }.toSet()
        val expectedPersistent = if (FlavorFeatures.FULL) setOf("notifications.listen", "accessibility", "location.background") else emptySet()
        assertEquals(expectedPersistent, persistent)
    }

    @Test
    fun rolesAreExclusiveSpecialCapabilities() {
        // One holder per role, refused (not replaced) while another app has it.
        val expected = mapOf(
            "role.browser" to "role-browser",
            "role.assistant" to "role-assistant",
            "wallpaper" to "role-wallpaper",
        )
        for ((id, group) in expected) {
            val cap = Capability.fromId(id)!!
            assertEquals(id, Risk.SPECIAL, cap.risk)
            assertEquals(id, group, cap.exclusiveGroup)
            assertTrue(id, cap.available)
            assertFalse(id, cap.persistentWhileActive)
            assertTrue(
                "$id says how to undo it in Android",
                "Default apps" in cap.warning || "under Wallpaper" in cap.warning,
            )
        }
    }

    @Test
    fun dashboardRemoveOfSpecialAccessIsAudited() {
        // Review: "Remove" on the dashboard leaves a `special` / `revoked` row; other changes add none here.
        assertEquals("revoked", SpecialReview.dashboardAudit(Capability.CLIPBOARD_WATCH, GrantLevel.DENIED))
        assertNull(SpecialReview.dashboardAudit(Capability.CLIPBOARD_WATCH, GrantLevel.WHILE_USING))
        assertNull(SpecialReview.dashboardAudit(Capability.TORCH, GrantLevel.DENIED))
    }
}
