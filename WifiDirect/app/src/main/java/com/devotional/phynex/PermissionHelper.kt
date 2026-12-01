package com.devotional.phynex

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.LocationManager
import android.os.Build
import android.provider.Settings
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat

object PermissionHelper {

    fun isAndroid13OrAbove(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU

    fun requiredWifiDirectPermissions(): Array<String> {
        return if (isAndroid13OrAbove()) {
            arrayOf(
                Manifest.permission.NEARBY_WIFI_DEVICES,
                Manifest.permission.POST_NOTIFICATIONS
            )
        } else {
            arrayOf(
                Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.ACCESS_COARSE_LOCATION
            )
        }
    }

    fun missingWifiDirectPermissions(context: Context): List<String> {
        return requiredWifiDirectPermissions().filter { permission ->
            ContextCompat.checkSelfPermission(context, permission) != PackageManager.PERMISSION_GRANTED
        }
    }

    fun hasWifiDirectPermissions(context: Context): Boolean {
        return missingWifiDirectPermissions(context).isEmpty()
    }

    fun isLocationRequiredForWifiDirect(): Boolean = !isAndroid13OrAbove()

    fun isLocationServiceEnabled(context: Context): Boolean {
        if (!isLocationRequiredForWifiDirect()) {
            return true
        }
        val locationManager = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
            ?: return false
        return try {
            LocationManagerCompat.isLocationEnabled(locationManager)
        } catch (_: Exception) {
            false
        }
    }

    fun requestMissingWifiDirectPermissions(activity: Activity, requestCode: Int): Boolean {
        val missing = missingWifiDirectPermissions(activity)
        if (missing.isEmpty()) {
            return true
        }
        ActivityCompat.requestPermissions(activity, missing.toTypedArray(), requestCode)
        return false
    }

    fun ensureWifiDirectReady(
        activity: Activity,
        requestCode: Int,
        onReady: () -> Unit
    ) {
        if (!hasWifiDirectPermissions(activity)) {
            requestMissingWifiDirectPermissions(activity, requestCode)
            return
        }
        if (isLocationRequiredForWifiDirect() && !isLocationServiceEnabled(activity)) {
            promptEnableLocation(activity)
            return
        }
        onReady()
    }

    fun promptEnableLocation(activity: Activity) {
        AlertDialog.Builder(activity)
            .setTitle("Location Required (Android 12 & Below)")
            .setMessage("On Android 12 and below, Location must be turned ON for Wi-Fi Direct discovery and transfer. Please turn on Location to continue.")
            .setPositiveButton("Turn On Location") { _, _ ->
                try {
                    activity.startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS))
                } catch (_: Exception) {
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }
}

