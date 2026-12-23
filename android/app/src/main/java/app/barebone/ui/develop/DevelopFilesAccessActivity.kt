package app.barebone.ui.develop

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import app.barebone.flavor.FlavorFeatures

/**
 * A transparent hop that opens Android's All files access screen for the launcher (`develop.allowImport`) and tells the
 * waiting bridge call when the user is back, whatever they chose; the call then reads the permission itself.
 */
class DevelopFilesAccessActivity : ComponentActivity() {
    private var id = ""
    private val launcher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { finish() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        id = intent.getStringExtra(EXTRA_ID).orEmpty()
        val folders = FlavorFeatures.sharedFolders
        if (folders == null) {
            finish()
            return
        }
        // Not relaunched after a rotation or process restore: the saved state already holds the pending result.
        if (savedInstanceState == null) launcher.launch(folders.allFilesAccessIntent(this))
    }

    override fun onDestroy() {
        // Turning the phone rebuilds this screen; only its real end is an answer.
        if (isFinishing) DevelopRequests.accessReturned(id)
        super.onDestroy()
    }

    companion object {
        private const val EXTRA_ID = "id"
        fun intent(context: Context, id: String) =
            Intent(context, DevelopFilesAccessActivity::class.java).putExtra(EXTRA_ID, id).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
}
