package app.deft.data

/** The network-log kinds and the blocked message that bridge modules use (see the launcher's NetworkLog). */
object NetworkKinds {
    const val KIND_TCP = "tcp"
    const val KIND_UDP = "udp"
    const val KIND_NET_FETCH = "net.fetch"

    /** The plain message `net.*` returns while the dashboard's "Block network" switch is on. */
    const val BLOCKED_MESSAGE = "Network is blocked for this app. Turn off \"Block network\" on the dashboard to allow it."
}
