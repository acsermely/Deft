package app.barebone.bridge

/**
 * The shape of every bridge method and event in the build: the merge of the module catalogs
 * ([BridgeModuleProvider.catalog]). A method has its argument names (in catalog order), the ones it requires, and the
 * top-level fields of its result when that is one object or a list of objects ([Method.resultFields] null otherwise);
 * an event has its payload fields. Read by BridgeArgs.validate and the web Agent's sandbox.
 */
object BridgeShapes {
    class Method(val args: List<String>, val required: Set<String>, val resultFields: Set<String>?, val resultList: Boolean)

    val methods: Map<String, Method> by lazy { BridgeModules.providers.flatMap { it.catalog.methods.entries }.associate { it.key to it.value } }

    val events: Map<String, List<String>> by lazy { BridgeModules.providers.flatMap { it.catalog.events.entries }.associate { it.key to it.value } }
}
