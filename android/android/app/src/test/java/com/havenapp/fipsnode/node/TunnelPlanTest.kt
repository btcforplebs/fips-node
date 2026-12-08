package com.havenapp.fipsnode.node

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class TunnelPlanTest {
    @Test fun routesOnlyTheMeshAndLeavesTheRestAlone() {
        val p = TunnelPlan("fd12:3456::1")
        assertEquals(listOf("fd00::" to 8), p.routes)
        assertEquals(128, p.addressPrefix)
        assertEquals(1280, p.mtu)
        assertTrue("IPv4 must bypass, or every app loses IPv4", p.ipv4Bypasses)
        assertTrue("the node's own UDP must not loop into its VPN", p.excludeSelf)
    }

    @Test fun refusesAnythingOutsideTheMeshRange() {
        assertThrows(IllegalArgumentException::class.java) { TunnelPlan("2001:db8::1") }
        assertThrows(IllegalArgumentException::class.java) { TunnelPlan("fd00::1", routes = listOf("::" to 0)) }
        assertThrows(IllegalArgumentException::class.java) { TunnelPlan("fd00::1", routes = emptyList()) }
        assertThrows(IllegalArgumentException::class.java) { TunnelPlan("fd00::1", mtu = 1200) }
    }
}
