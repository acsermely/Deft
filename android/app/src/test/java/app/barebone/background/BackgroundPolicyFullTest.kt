package app.barebone.background

import app.barebone.TestProviders
import app.barebone.catalog.BridgeCatalog
import app.barebone.catalog.Capability
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The parts of BackgroundPolicyTest about capabilities only the full build has. */
class BackgroundPolicyFullTest {
    init {
        TestProviders.install()
    }

    private val none = JsonObject(emptyMap())

    private fun needs(method: String, args: JsonObject = none): Boolean {
        val cap = BridgeCatalog.capabilityFor(method)
        assertNotNull("unmapped $method", cap)
        return BackgroundPolicy.needsForeground(method, args, cap!!)
    }

    @Test
    fun largeExportsNeedTheForeground() {
        assertFalse(needs("android.sms.listMessages"))
        assertFalse(needs("android.sms.listMessages", JsonObject(mapOf("limit" to JsonPrimitive(500)))))
        assertTrue(needs("android.sms.listMessages", JsonObject(mapOf("limit" to JsonPrimitive(501)))))
        assertTrue(needs("android.calllog.list", JsonObject(mapOf("limit" to JsonPrimitive("5000")))))
        assertFalse(needs("android.sms.listThreads"))
    }
}
