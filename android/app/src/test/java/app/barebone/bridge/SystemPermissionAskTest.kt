package app.barebone.bridge

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SystemPermissionAskTest {
    private val perms = listOf("android.permission.CAMERA", "android.permission.RECORD_AUDIO")

    @Test
    fun grantedWhenAllAreHeld() = runBlocking {
        val ask = SystemPermissionAsk()
        var launched: List<String>? = null
        val answer = async(start = CoroutineStart.UNDISPATCHED) { ask.request(perms) { launched = it.toList() } }
        assertEquals(perms, launched)
        ask.onResult(isGranted = { true }, showsRationale = { false })
        assertEquals(RuntimePermissions.Answer.GRANTED, answer.await())
    }

    @Test
    fun refusalIsDeniedOrBlocked() = runBlocking {
        val ask = SystemPermissionAsk()
        val denied = async(start = CoroutineStart.UNDISPATCHED) { ask.request(perms) { } }
        ask.onResult(isGranted = { it.endsWith("CAMERA") }, showsRationale = { true })
        assertEquals(RuntimePermissions.Answer.DENIED, denied.await())
        val blocked = async(start = CoroutineStart.UNDISPATCHED) { ask.request(perms) { } }
        ask.onResult(isGranted = { false }, showsRationale = { false })
        assertEquals(RuntimePermissions.Answer.BLOCKED, blocked.await())
    }

    @Test
    fun oneRequestAtATime() = runBlocking {
        val first = SystemPermissionAsk()
        val other = SystemPermissionAsk()
        val open = async(start = CoroutineStart.UNDISPATCHED) { first.request(perms) { } }
        assertNull(other.request(perms) { error("must not launch") })
        first.cancel()
        assertEquals(RuntimePermissions.Answer.DENIED, open.await())
    }

    @Test
    fun launchFailureAndTimeoutAreDenied() = runBlocking {
        assertEquals(RuntimePermissions.Answer.DENIED, SystemPermissionAsk().request(perms) { error("no activity") })
        assertEquals(RuntimePermissions.Answer.DENIED, SystemPermissionAsk(timeoutMs = 20).request(perms) { })
    }
}
