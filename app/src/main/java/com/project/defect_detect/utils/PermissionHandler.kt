package com.project.defect_detect.utils

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.location.LocationManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.result.ActivityResultCaller
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.google.android.gms.common.api.ResolvableApiException
import com.google.android.gms.location.*

class SmartPermissionRequest(
    internal var granted: () -> Unit = {},
    internal var denied: (List<String>) -> Unit = {},
    internal var permanentlyDenied: (List<String>) -> Unit = {},
    internal var locationRejected: () -> Unit = {}
) {
    fun granted(block: () -> Unit) {
        granted = block
    }

    fun denied(block: (List<String>) -> Unit) {
        denied = block
    }

    fun permanentlyDenied(block: (List<String>) -> Unit) {
        permanentlyDenied = block
    }

    fun locationRejected(block: () -> Unit) {
        locationRejected = block
    }
}

class PermissionHandler(
    private val caller: ActivityResultCaller,
    private val context: Context
) {

    private var currentRequest: SmartPermissionRequest? = null
    private var requestedPermissions: List<String> = emptyList()

    //  PERMISSION LAUNCHER
    private val permissionLauncher =
        caller.registerForActivityResult(
            ActivityResultContracts
                .RequestMultiplePermissions()
        ) { result ->

            val denied = result.filterValues { !it }.keys.toList()

            val permanentlyDenied = denied.filter {
                !ActivityCompat
                    .shouldShowRequestPermissionRationale(context as Activity, it)
            }

            currentRequest?.let { req ->
                when {
                    denied.isNotEmpty() -> {
                        if (permanentlyDenied.isNotEmpty()) {
                            req.permanentlyDenied(permanentlyDenied)
                            showSettingsDialog()
                        } else {
                            req.denied(denied)
                        }
                    }

                    else -> handleAfterPermissions(req)
                }
            }
        }
    //  LOCATION DIALOG LAUNCHER
    private val locationLauncher =
        caller.registerForActivityResult(ActivityResultContracts
            .StartIntentSenderForResult()) {

            if (isLocationEnabled()) {
                currentRequest?.granted?.invoke()
            } else {
                currentRequest?.locationRejected?.invoke()
            }
        }

    // PUBLIC API
    fun request(vararg permissions: String, block: SmartPermissionRequest.() -> Unit) {
        val req = SmartPermissionRequest().apply(block)
        currentRequest = req

        requestedPermissions = permissions.toList()

        permissionLauncher.launch(permissions.toList().toTypedArray())
    }

    // SMART POST-PERMISSION LOGIC
    private fun handleAfterPermissions(req: SmartPermissionRequest) {

        // STRICT CHECK: Ensure every requested permission is actually granted
        val missing = requestedPermissions.filter { perm ->
            ContextCompat.checkSelfPermission(context, perm) !=
                    android.content.pm.PackageManager.PERMISSION_GRANTED
        }

        if (missing.isNotEmpty()) {
            req.denied(missing)
            return
        }

        // Auto-location requirement detection
        if (requiresLocation(requestedPermissions)) {
            if (!isLocationEnabled()) {
                showLocationDialog(req)
                return
            }
        }

        // Everything satisfied -> call granted
        req.granted()
    }

    //  LOCATION HELPERS
    private fun requiresLocation(perms: List<String>): Boolean {
        return perms.any {
            it == android.Manifest.permission.ACCESS_FINE_LOCATION ||
                    it == android.Manifest.permission.ACCESS_COARSE_LOCATION ||
                    it == android.Manifest.permission.NEARBY_WIFI_DEVICES
        }
    }

    private fun isLocationEnabled(): Boolean {
        val lm = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        return lm.isProviderEnabled(LocationManager.GPS_PROVIDER) ||
                lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)
    }

    private fun showLocationDialog(req: SmartPermissionRequest) {
        val locationRequest = LocationRequest.Builder(
            Priority.PRIORITY_HIGH_ACCURACY, 1000
        ).build()

        val builder = LocationSettingsRequest.Builder()
            .addLocationRequest(locationRequest)
            .setAlwaysShow(true)

        val client = LocationServices.getSettingsClient(context as Activity)
        val task = client.checkLocationSettings(builder.build())

        task.addOnSuccessListener {
            req.granted()
        }

        task.addOnFailureListener { exception ->
            if (exception is ResolvableApiException) {
                val intent =
                    IntentSenderRequest.Builder(exception.resolution).build()
                locationLauncher.launch(intent)
            } else {
                req.locationRejected()
            }
        }
    }

    // SETTINGS DIALOG FOR PERMANENT DENIAL
    private fun showSettingsDialog() {
        AlertDialog.Builder(context)
            .setTitle("Permission Required")
            .setMessage("Some permissions are permanently denied. Enable them in app settings.")
            .setPositiveButton("Open Settings") { _, _ ->
                val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                intent.data = Uri.fromParts("package", context.packageName,
                    null)
                context.startActivity(intent)
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    // Optional helper
    fun isGranted(permission: String): Boolean {
        return ContextCompat.checkSelfPermission(
            context, permission
        ) == android.content.pm.PackageManager.PERMISSION_GRANTED
    }
}