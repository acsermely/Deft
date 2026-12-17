package app.barebone.workspace

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OriginIdsTest {
    @Test
    fun localIdsAreRandomAndWellFormed() {
        val ids = (1..200).map { OriginIds.local() }.toSet()
        assertEquals(200, ids.size)
        assertTrue(ids.all { OriginIds.isValid(it) })
    }

    @Test
    fun twoAppsWithTheSameSlugGetDifferentOrigins() {
        assertNotEquals(MyAppsStore.originFor(OriginIds.local()), MyAppsStore.originFor(OriginIds.local()))
    }
}
