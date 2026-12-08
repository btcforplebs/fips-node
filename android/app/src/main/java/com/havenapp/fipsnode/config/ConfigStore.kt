package com.havenapp.fipsnode.config

import java.io.File
import java.io.IOException

/** The node's YAML on disk. Until the user saves one, it is the starter config. */
class ConfigStore(private val file: File) {
    @Synchronized
    fun load(): String = if (file.exists()) file.readText() else NodeConfig.STARTER_YAML

    /** True when the user has saved a config of their own. */
    @Synchronized
    fun isCustom(): Boolean = file.exists()

    /**
     * Saves [yaml] if it passes [NodeConfig.problem] and [engineCheck] (the
     * engine's validation: null when fine). Returns the reason when refused.
     */
    @Synchronized
    fun save(yaml: String, engineCheck: (String) -> String?): String? {
        (NodeConfig.problem(yaml) ?: engineCheck(yaml))?.let { return it }
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeText(yaml)
        if (!tmp.renameTo(file)) throw IOException("could not replace ${file.name}")
        return null
    }

    /** Why [yaml] would be refused, or null; saves nothing. */
    fun check(yaml: String, engineCheck: (String) -> String?): String? = NodeConfig.problem(yaml) ?: engineCheck(yaml)

    /** Back to the starter config. */
    @Synchronized
    fun reset() {
        file.delete()
    }
}
