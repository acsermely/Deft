package app.deft.ui.setup

import android.app.role.RoleManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.deft.ui.theme.AppDeftTheme

/**
 * Asks to make Deft the home app. The home screen opens it each time the user opens Deft while
 * another app is the home app ([OpenTracker]). It closes as soon as Deft is the home app; Not now
 * closes it for this open only.
 *
 * There is no SMS or Phone step: taking the default SMS role costs the user RCS in their messages
 * app, so it is asked only when an app that needs it is opened (ConsentActivity). Other access is
 * asked the same way, the first time an app needs it, so this screen does not explain it up front.
 */
class SetupActivity : ComponentActivity() {
    private val roleRequest = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        finishIfHome()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            AppDeftTheme {
                Column(
                    Modifier.fillMaxSize().safeDrawingPadding().padding(24.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    Text("Set up Deft", style = MaterialTheme.typography.headlineSmall)
                    Text("Make Deft your home app. Your other apps stay in the app drawer.")
                    Button(onClick = { requestHome() }) { Text("Set as home app") }
                    TextButton(onClick = { finish() }) { Text("Not now") }
                }
            }
        }
    }

    // The Settings fallback (no home role on this device) has no result to wait for, so
    // coming back to this screen is when to check.
    override fun onResume() {
        super.onResume()
        finishIfHome()
    }

    private fun requestHome() {
        val roles = getSystemService(RoleManager::class.java)
        if (roles == null || !roles.isRoleAvailable(RoleManager.ROLE_HOME)) {
            startActivity(Intent(Settings.ACTION_HOME_SETTINGS))
            return
        }
        if (roles.isRoleHeld(RoleManager.ROLE_HOME)) {
            finish()
            return
        }
        roleRequest.launch(roles.createRequestRoleIntent(RoleManager.ROLE_HOME))
    }

    private fun finishIfHome() {
        if (isDefaultHome(this)) finish()
    }

    companion object {
        /** False once Deft is the home app, however it got there (this screen, Settings, the Home chooser). */
        fun needed(context: Context): Boolean = !isDefaultHome(context)

        private fun isDefaultHome(context: Context): Boolean {
            val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
            return context.packageManager.resolveActivity(home, PackageManager.MATCH_DEFAULT_ONLY)
                ?.activityInfo?.packageName == context.packageName
        }
    }
}
