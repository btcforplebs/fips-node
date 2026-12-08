package com.havenapp.fipsnode

import org.junit.Assert.assertEquals
import org.junit.Test

class FormatTest {
    @Test fun duration() {
        assertEquals("0 s", Format.duration(0))
        assertEquals("59 s", Format.duration(59))
        assertEquals("1 min 15 s", Format.duration(75))
        assertEquals("2 h 5 min", Format.duration(2 * 3600 + 5 * 60 + 9))
        assertEquals("3 d 4 h", Format.duration(3 * 86_400 + 4 * 3600 + 59))
    }

    @Test fun bytes() {
        assertEquals("512 bytes", Format.bytes(512))
        assertEquals("1.5 KB", Format.bytes(1536))
        assertEquals("23 MB", Format.bytes(23L * 1024 * 1024))
    }

    @Test fun ms() {
        assertEquals("0.8 ms", Format.ms(0.84))
        assertEquals("14 ms", Format.ms(14.2))
    }
}
