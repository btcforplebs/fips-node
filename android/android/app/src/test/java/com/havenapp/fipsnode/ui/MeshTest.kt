package com.havenapp.fipsnode.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MeshTest {
    @Test fun splitMixMatchesTheReference() {
        // SplitMix64 from seed 0: first output 0xE220A8397B1DCDAF (Vigna's reference).
        val r = SplitMix(0)
        assertEquals((0xE220A8397B1DCDAFuL shr 11).toDouble() / (1L shl 53).toDouble(), r.next(), 0.0)
    }

    @Test fun sameMeshEveryTime() {
        val a = Mesh3D.make(78, 0xF195L)
        val b = Mesh3D.make(78, 0xF195L)
        assertEquals(a.edgeCount, b.edgeCount)
        assertTrue("each node links to its 3 nearest, deduped", a.edgeCount in 78..(78 * 3))
    }
}
