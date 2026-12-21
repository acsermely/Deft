package app.barebone.bridge

import android.app.Application

/**
 * The launcher's process-wide pieces that modules reach from places that have no service in hand (receivers, tiles,
 * system services). Set once from Application.onCreate, before any module code runs.
 */
object HostRuntime {
    private var app: Application? = null
    private var repo: HostRepository? = null
    private var hostUi: HostUi? = null

    /** What the `develop` module needs of the launcher; null in a build that has none, so the module answers `unavailable`. */
    @Volatile
    var develop: HostDevelop? = null

    /** The application context. */
    val application: Application get() = checkNotNull(app) { "HostRuntime.install was not called" }

    /** The launcher's repository. */
    val repository: HostRepository get() = checkNotNull(repo) { "HostRuntime.install was not called" }

    /** The launcher's screens. */
    val ui: HostUi get() = checkNotNull(hostUi) { "HostRuntime.install was not called" }

    fun install(application: Application, repository: HostRepository, ui: HostUi) {
        app = application
        repo = repository
        hostUi = ui
    }
}
