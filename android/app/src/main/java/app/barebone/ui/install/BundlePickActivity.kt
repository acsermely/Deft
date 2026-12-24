package app.barebone.ui.install

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts

/**
 * A transparent hop for Settings' "Install from file": opens Android's document picker and hands the file to
 * [BundleActivity]. The picker needs no storage permission, and the file arrives as a read grant on one URI.
 * It offers every file: pickers often do not know the .barebone type, and [BundleActivity] checks the file itself.
 *
 * DEVICE-UNCHECKED (bundle-pick): Settings > Apps > Install from file opens the system picker, and a .barebone file
 * chosen there opens the install sheet.
 */
class BundlePickActivity : ComponentActivity() {
    private val picker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) startActivity(BundleActivity.intent(this, uri))
        finish()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Not reopened after a rotation: the picker's result is kept by the activity result registry.
        if (savedInstanceState == null) picker.launch(arrayOf("*/*"))
    }

    companion object {
        fun intent(context: Context): Intent =
            Intent(context, BundlePickActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
}
