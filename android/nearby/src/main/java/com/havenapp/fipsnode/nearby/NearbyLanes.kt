package com.havenapp.fipsnode.nearby

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat

/**
 * Every nearby radio this build has, and the permissions they need. Wi-Fi Direct (two phones, no network at all) and
 * the same Wi-Fi or a hotspot (DNS-SD over mDNS). No Bluetooth: FIPS Node's config rules run UDP only.
 */
object NearbyLanes {
    fun all(context: Context): List<NearbyLane> =
        listOf(WifiDirectLane(context.applicationContext), NsdLane(context.applicationContext))

    /** Runtime permissions the switch asks for: nearby Wi-Fi devices on Android 13+, location before that. */
    fun permissions(): Array<String> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) arrayOf(Manifest.permission.NEARBY_WIFI_DEVICES)
        else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)

    fun missing(context: Context): List<String> =
        permissions().filter { ContextCompat.checkSelfPermission(context, it) != PackageManager.PERMISSION_GRANTED }

    fun canFindWifiPeers(context: Context): Boolean = missing(context).isEmpty()
}
