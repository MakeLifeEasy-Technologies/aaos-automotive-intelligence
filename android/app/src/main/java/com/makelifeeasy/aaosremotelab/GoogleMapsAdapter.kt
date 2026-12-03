package com.makelifeeasy.aaosremotelab

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri

/** Thin, allowlisted adapter for Google Maps for Android Automotive. */
class GoogleMapsAdapter(private val activity: Activity) {
    enum class RouteChange(val uri: String, val spokenConfirmation: String) {
        AVOID_TOLLS("geo.action:?act=avoid_tolls", "I asked Maps to avoid tolls."),
        ALLOW_TOLLS("geo.action:?act=allow_tolls", "I asked Maps to allow toll roads."),
        AVOID_HIGHWAYS("geo.action:?act=avoid_highways", "I asked Maps to avoid highways."),
        ALLOW_HIGHWAYS("geo.action:?act=allow_highways", "I asked Maps to allow highways."),
        AVOID_FERRIES("geo.action:?act=avoid_ferries", "I asked Maps to avoid ferries."),
        ALLOW_FERRIES("geo.action:?act=allow_ferries", "I asked Maps to allow ferries."),
        EXIT_NAVIGATION("geo.action:?act=exit_navigation", "I asked Maps to end navigation."),
    }

    fun navigateTo(destination: String): Result {
        val cleanDestination = destination.trim()
        if (cleanDestination.isEmpty() || cleanDestination.length > 200) return Result.INVALID_DESTINATION
        val uri = Uri.parse("google.navigation:q=${Uri.encode(cleanDestination)}")
        return launch(uri)
    }

    fun changeRoute(change: RouteChange): Result = launch(Uri.parse(change.uri))

    private fun launch(uri: Uri): Result {
        val intent = Intent(Intent.ACTION_VIEW, uri).setPackage(GOOGLE_MAPS_PACKAGE)
        if (intent.resolveActivity(activity.packageManager) == null) return Result.MAPS_UNAVAILABLE
        return try {
            activity.startActivity(intent)
            Result.LAUNCHED
        } catch (_: ActivityNotFoundException) {
            Result.MAPS_UNAVAILABLE
        } catch (_: SecurityException) {
            Result.BLOCKED
        }
    }

    enum class Result { LAUNCHED, MAPS_UNAVAILABLE, INVALID_DESTINATION, BLOCKED }

    companion object {
        const val GOOGLE_MAPS_PACKAGE = "com.google.android.apps.maps"
    }
}
