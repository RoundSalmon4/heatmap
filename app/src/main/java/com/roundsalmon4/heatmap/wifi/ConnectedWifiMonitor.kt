package com.roundsalmon4.heatmap.wifi

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.LocationManager
import android.net.wifi.WifiManager
import android.os.Build
import androidx.core.content.ContextCompat

data class ConnectedWifiReading(
    val ssid: String,
    val bssid: String,
    val rssiDbm: Int,
    val frequencyMhz: Int
)

sealed interface ConnectedWifiState {
    data class Available(val reading: ConnectedWifiReading) : ConnectedWifiState
    data class Unavailable(val reason: String) : ConnectedWifiState
}

class ConnectedWifiMonitor(context: Context) {
    private val appContext = context.applicationContext
    private val wifiManager: WifiManager
        get() = appContext.getSystemService(Context.WIFI_SERVICE) as WifiManager

    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    fun read(): ConnectedWifiState {
        val fineGranted = ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        if (!fineGranted) {
            return ConnectedWifiState.Unavailable("Location permission is required to read the Wi-Fi signal.")
        }
        if (!isLocationEnabled()) {
            return ConnectedWifiState.Unavailable("Location is off. Turn on Location so the app can read the Wi-Fi signal.")
        }
        if (!wifiManager.isWifiEnabled) {
            return ConnectedWifiState.Unavailable("Wi-Fi is off. Connect to the network you want to test.")
        }
        return try {
            val info = wifiManager.connectionInfo
            val ssid = info.ssid?.trim()?.removeSurrounding("\"")?.trim().orEmpty()
            if (info.networkId == -1 || ssid.isEmpty() || ssid == "<unknown ssid>") {
                return ConnectedWifiState.Unavailable("Not connected to Wi-Fi. Connect to the network you want to test.")
            }
            val rssi = info.rssi
            if (rssi <= -120 || rssi > 0) {
                return ConnectedWifiState.Unavailable("Waiting for a valid signal reading from the connected Wi-Fi network.")
            }
            ConnectedWifiState.Available(
                ConnectedWifiReading(
                    ssid = ssid,
                    bssid = info.bssid.orEmpty(),
                    rssiDbm = rssi,
                    frequencyMhz = info.frequency
                )
            )
        } catch (se: SecurityException) {
            ConnectedWifiState.Unavailable("Location permission is required to read the Wi-Fi signal.")
        } catch (t: Throwable) {
            ConnectedWifiState.Unavailable("Could not read the Wi-Fi connection: ${t.message ?: "unknown error"}")
        }
    }

    private fun isLocationEnabled(): Boolean {
        val locationManager = appContext.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
            ?: return false
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            locationManager.isLocationEnabled
        } else {
            locationManager.isProviderEnabled(LocationManager.GPS_PROVIDER) ||
                locationManager.isProviderEnabled(LocationManager.NETWORK_PROVIDER)
        }
    }
}
