package com.havenapp.fipsnode.config

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class NodeSettingsTest {
    @Test fun helpRouteIsOffByDefaultWithTodsWording() {
        assertFalse(NodeSettings.HELP_ROUTE_DEFAULT)
        assertEquals("Help route for others", NodeSettings.HELP_ROUTE_TITLE)
        assertEquals("Uses more battery and data, and other people's traffic passes through this phone.", NodeSettings.HELP_ROUTE_LINE)
    }

    @Test fun theStarterStaysLeafOnlySoOnlyTheSwitchRoutes() {
        // The Rust rules refuse leaf_only false in a saved YAML; the starter must keep it.
        assert(NodeConfig.STARTER_YAML.contains("  leaf_only: true\n"))
    }
}
