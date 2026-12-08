package com.havenapp.fipsnode.config

import android.content.Context

/**
 * Settings that sit beside the YAML, not in it. "Help route for others"
 * lives here so the saved YAML always stays leaf-only: the Rust rules turn
 * leaf_only off at start only when this switch is on (A4).
 */
class NodeSettings(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("node-settings", Context.MODE_PRIVATE)

    var helpRoute: Boolean
        get() = prefs.getBoolean(KEY_HELP_ROUTE, HELP_ROUTE_DEFAULT)
        set(v) { prefs.edit().putBoolean(KEY_HELP_ROUTE, v).apply() }

    companion object {
        private const val KEY_HELP_ROUTE = "help_route"
        /** Off: a new node is leaf-only and carries only its own traffic. */
        const val HELP_ROUTE_DEFAULT = false
        const val HELP_ROUTE_TITLE = "Help route for others"
        const val HELP_ROUTE_LINE = "Uses more battery and data, and other people's traffic passes through this phone."
    }
}
