package app.barebone.bridge

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppsSpecTest {
    @Test
    fun packageNamesAreDottedAndBounded() {
        assertTrue(AppsSpec.validPackage("com.example.app"))
        assertTrue(AppsSpec.validPackage("org.signal.app_2"))
        assertFalse(AppsSpec.validPackage("nodots"))
        assertFalse(AppsSpec.validPackage("com..example"))
        assertFalse(AppsSpec.validPackage("1com.example"))
        assertFalse(AppsSpec.validPackage("com.example/Main"))
        assertFalse(AppsSpec.validPackage(""))
        assertFalse(AppsSpec.validPackage(null))
        assertFalse(AppsSpec.validPackage("a." + "b".repeat(254)))
    }
}
