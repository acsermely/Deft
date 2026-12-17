package app.barebone.sms

import app.barebone.bridge.HostRuntime
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class SendToActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val data: Uri? = intent.data
        val to = data?.schemeSpecificPart?.substringBefore('?').orEmpty()
            .removePrefix("//")
        val body = data?.getQueryParameter("body")
            ?: intent.getStringExtra(Intent.EXTRA_TEXT).orEmpty()
        app.barebone.bridge.SmsEvents.compose(this, to, body)
        lifecycleScope.launch {
            val holder = withContext(Dispatchers.IO) {
                HostRuntime.repository.smsHolderId()
            }
            if (holder != null) {
                startActivity(HostRuntime.ui.appIntent(this@SendToActivity, holder, null))
            }
            finish()
        }
    }
}
