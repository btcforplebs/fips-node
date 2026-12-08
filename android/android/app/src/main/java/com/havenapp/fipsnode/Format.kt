package com.havenapp.fipsnode

import java.util.Locale

/** Numbers as Home shows them, matching the iOS app (FipsNodeStatus Format.swift). */
object Format {
    /** 42 s, 5 min 3 s, 2 h 5 min, 3 d 4 h. */
    fun duration(seconds: Long): String {
        val s = seconds.coerceAtLeast(0)
        val m = s / 60; val h = m / 60; val d = h / 24
        return when {
            s < 60 -> "$s s"
            d > 0 -> "$d d ${h % 24} h"
            h > 0 -> "$h h ${m % 60} min"
            else -> "$m min ${s % 60} s"
        }
    }

    /** 512 bytes, 1.4 KB, 23 MB: 1024-based, like ByteCountFormatter .binary. */
    fun bytes(n: Long): String {
        if (n < 1024) return "$n bytes"
        val units = listOf("KB", "MB", "GB", "TB")
        var v = n / 1024.0
        var i = 0
        while (v >= 1024 && i < units.lastIndex) { v /= 1024; i++ }
        return if (v < 10) String.format(Locale.ROOT, "%.1f %s", v, units[i]) else String.format(Locale.ROOT, "%.0f %s", v, units[i])
    }

    /** 0.8 ms, 14 ms. */
    fun ms(v: Double): String = if (v < 10) String.format(Locale.ROOT, "%.1f ms", v) else String.format(Locale.ROOT, "%.0f ms", v)
}
