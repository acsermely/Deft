package app.barebone.update

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.util.Log
import android.widget.Toast
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.IntentCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.barebone.BuildConfig
import app.barebone.ui.settings.SettingsActivity
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.DigestOutputStream
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Updates of Barebone itself, which comes from barebone.dev and not from a store. Once a day it reads which version is
 * the newest; a newer one shows a notification and a row in Settings. Only a tap there downloads it, and Android's own
 * install screen asks.
 *
 * The file on the site has no signature of its own: Android installs an update only when it is signed with the key of
 * the installed app and not older, so the site can offer nothing else.
 */
object AppUpdate {
    /** What scripts/publish-apk.sh uploads. */
    @Serializable
    data class Info(
        @SerialName("versionCode") val versionCode: Int,
        @SerialName("version") val version: String,
        /** Of the APK, in lowercase hex. */
        @SerialName("sha256") val sha256: String,
    )

    private const val TAG = "AppUpdate"
    private const val WORK = "app-update"
    private const val CHANNEL = "app_update"
    private const val NOTIFICATION = 0x0BDA7E
    private const val PREFS = "app_update"
    private const val KEY_FOUND = "found"
    private const val KEY_NOTIFIED = "notified"
    private const val MAX_INFO = 64 * 1024
    private const val MAX_APK = 100 * 1024 * 1024
    private val json = Json { ignoreUnknownKeys = true }
    private val VERSION = Regex("[0-9]+(\\.[0-9]+){0,3}")
    private val SHA256 = Regex("[0-9a-f]{64}")

    /** False in a debug build: it has another package name and key, so no published APK can update it. */
    val supported: Boolean get() = BuildConfig.UPDATE_SITE.isNotEmpty()

    private val installing = Mutex()

    /** Answered by [UpdateReceiver] when Android asks the user, or refuses before that. */
    @Volatile
    internal var asked: CompletableDeferred<String?>? = null

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** At every start of the process. The first run is as soon as there is a network. */
    fun start(context: Context) {
        val work = WorkManager.getInstance(context.applicationContext)
        if (!supported) {
            work.cancelUniqueWork(WORK)
            return
        }
        // After an update: the notification that offered it is out of date.
        if (available(context) == null) NotificationManagerCompat.from(context).cancel(NOTIFICATION)
        val request = PeriodicWorkRequestBuilder<UpdateWorker>(1, TimeUnit.DAYS)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        work.enqueueUniquePeriodicWork(WORK, ExistingPeriodicWorkPolicy.KEEP, request)
    }

    /** The newer version the last check found. */
    fun available(context: Context): Info? = prefs(context).getString(KEY_FOUND, null)?.let { parse(it) }?.takeIf { isNewer(it) }

    /** Asks the site now. Null when this is the newest version. */
    suspend fun check(context: Context): Info? = withContext(Dispatchers.IO) {
        val text = ByteArrayOutputStream()
            .also { download("${BuildConfig.UPDATE_SITE}/download/Barebone-android.json", MAX_INFO, it) }
            .toString("UTF-8")
        val info = parse(text) ?: throw IOException("The update information is not readable")
        prefs(context).edit().putString(KEY_FOUND, text).apply()
        info.takeIf { isNewer(it) }
    }

    /**
     * Downloads the newest version and hands it to Android. Returns once Android's screen asks the user; a yes there
     * ends this process. Throws with a message for the user.
     */
    suspend fun install(context: Context) {
        if (!installing.tryLock()) throw IOException("The update is already being downloaded")
        try {
            // Asked again, because the site keeps only the newest APK.
            val info = check(context) ?: throw IOException("Barebone is up to date")
            // Cloudflare keeps a copy of each address; the version makes a new release a new address.
            val address = "${BuildConfig.UPDATE_SITE}/barebone.apk?v=${info.version}"
            val answer = CompletableDeferred<String?>()
            asked = answer
            withContext(Dispatchers.IO) { handOver(context.applicationContext, address, info.sha256) }
            withTimeoutOrNull(60_000) { answer.await() }?.let { throw IOException(it) }
        } finally {
            asked = null
            installing.unlock()
        }
    }

    /** Downloads straight into Android's installer, which only gets the word to install when the checksum is right. */
    private fun handOver(context: Context, address: String, sha256: String) {
        val installer = context.packageManager.packageInstaller
        // What an earlier try left, for example when the user closed Android's screen.
        installer.mySessions.forEach { runCatching { installer.abandonSession(it.sessionId) } }
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        // Android refuses an APK of another app.
        params.setAppPackageName(context.packageName)
        val id = installer.createSession(params)
        try {
            installer.openSession(id).use { session ->
                val digest = MessageDigest.getInstance("SHA-256")
                session.openWrite("Barebone.apk", 0, -1).use { out ->
                    download(address, MAX_APK, DigestOutputStream(out, digest))
                    session.fsync(out)
                }
                if (hex(digest.digest()) != sha256) {
                    throw IOException("The download is damaged or was just replaced. Try again in a few minutes.")
                }
                // Mutable, because Android adds the status. The intent names our own receiver, which is not exported.
                val status = PendingIntent.getBroadcast(
                    context,
                    id,
                    Intent(context, UpdateReceiver::class.java),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
                )
                session.commit(status.intentSender)
            }
        } catch (e: Exception) {
            runCatching { installer.abandonSession(id) }
            throw e
        }
    }

    /** One notification for each new version. */
    internal fun notify(context: Context, info: Info) {
        val prefs = prefs(context)
        if (prefs.getInt(KEY_NOTIFIED, 0) >= info.versionCode) return
        val manager = NotificationManagerCompat.from(context)
        manager.createNotificationChannel(
            // Not a low importance: Android puts all quiet notifications of an app into one group, and a tap on that opens
            // the home screen and not this one's page.
            NotificationChannelCompat.Builder(CHANNEL, NotificationManagerCompat.IMPORTANCE_DEFAULT)
                .setSound(null, null)
                .setName("Barebone updates")
                .setDescription("Says when there is a new version of Barebone.")
                .build(),
        )
        val open = PendingIntent.getActivity(
            context,
            NOTIFICATION,
            SettingsActivity.intent(context, "about"),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(app.barebone.bridge.core.R.drawable.ic_notification)
            .setContentTitle("Barebone ${info.version} is available")
            .setContentText("Tap to update.")
            .setContentIntent(open)
            .setGroup(CHANNEL)
            .setAutoCancel(true)
            .build()
        // Without the notification permission nothing shows; the row in Settings still does.
        if (!manager.areNotificationsEnabled()) return
        runCatching { manager.notify(NOTIFICATION, notification) }
            .onSuccess { prefs.edit().putInt(KEY_NOTIFIED, info.versionCode).apply() }
            .onFailure { Log.w(TAG, "notification not shown", it) }
    }

    internal fun parse(text: String): Info? = runCatching { json.decodeFromString(Info.serializer(), text) }.getOrNull()
        ?.takeIf { it.versionCode > 0 && VERSION.matches(it.version) && SHA256.matches(it.sha256) }

    internal fun isNewer(info: Info, installed: Int = BuildConfig.VERSION_CODE): Boolean = info.versionCode > installed

    internal fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }

    private fun download(address: String, limit: Int, out: OutputStream) {
        val connection = URL(address).openConnection() as HttpURLConnection
        connection.connectTimeout = 20_000
        connection.readTimeout = 30_000
        connection.useCaches = false
        try {
            if (connection.responseCode != 200) throw IOException("Could not load the update: HTTP ${connection.responseCode}")
            connection.inputStream.use { input ->
                val buffer = ByteArray(64 * 1024)
                var size = 0
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    size += read
                    if (size > limit) throw IOException("The update is too large")
                    out.write(buffer, 0, read)
                }
            }
        } catch (e: java.net.UnknownHostException) {
            throw IOException("No connection to barebone.dev", e)
        } finally {
            connection.disconnect()
        }
    }
}

/** The daily check. */
class UpdateWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        runCatching { AppUpdate.check(applicationContext) }
            .onSuccess { found -> found?.let { AppUpdate.notify(applicationContext, it) } }
            .onFailure { Log.i("AppUpdate", "check skipped: ${it.message}") }
        return Result.success()
    }
}

/** What Android says about the install: that the user has to answer, or why it did not work. */
class UpdateReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        val problem = when (status) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val confirm = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_INTENT, Intent::class.java)
                val opened = runCatching { context.startActivity(confirm!!.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                if (opened.isSuccess) null else "Android's install screen did not open"
            }
            // Success ends this process; "aborted" is the user's no.
            PackageInstaller.STATUS_SUCCESS, PackageInstaller.STATUS_FAILURE_ABORTED -> null
            PackageInstaller.STATUS_FAILURE_STORAGE -> "There is not enough free storage for the update"
            PackageInstaller.STATUS_FAILURE_CONFLICT, PackageInstaller.STATUS_FAILURE_INVALID, PackageInstaller.STATUS_FAILURE_INCOMPATIBLE ->
                "Android refused the update. Install Barebone from barebone.dev."
            else -> "The update was not installed"
        }
        if (problem != null) Log.w("AppUpdate", "$problem: ${intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)}")
        // The page still waits, or the user has answered Android's screen since.
        if (AppUpdate.asked?.complete(problem) != true && problem != null) {
            Toast.makeText(context, problem, Toast.LENGTH_LONG).show()
        }
    }
}
