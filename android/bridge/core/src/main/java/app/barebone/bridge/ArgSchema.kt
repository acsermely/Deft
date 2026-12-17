package app.barebone.bridge

/** Longest text of each argument, and longest array, a method accepts (see BridgeArgs). */
data class ArgSchema(
    val stringMax: Map<String, Int> = emptyMap(),
    val arrayMax: Map<String, Int> = emptyMap(),
)
