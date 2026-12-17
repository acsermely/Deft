package app.barebone.bridge

import app.barebone.flavor.FlavorFeatures

/** The argument limits that have not moved into a bridge module yet (see LauncherProvider): the keyboard's. */
object LauncherArgs {
    val schemas: Map<String, ArgSchema> = FlavorFeatures.argSchemas
}
