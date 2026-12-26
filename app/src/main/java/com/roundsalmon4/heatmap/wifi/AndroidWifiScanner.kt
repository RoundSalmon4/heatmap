package com.roundsalmon4.heatmap.wifi

import android.Manifest
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.location.LocationManager
import android.net.wifi.ScanResult
import android.net.wifi.WifiManager
import android.os.Build
import android.os.SystemClock
import androidx.core.content.ContextCompat
import com.roundsalmon4.heatmap.logging.AppLog
import com.roundsalmon4.heatmap.model.Band
import com.roundsalmon4.heatmap.model.Observation
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume

enum class ScanFailureCode {
    PermissionDenied,
    LocationDisabled,
    WifiDisabled,
    Throttled,
    Timeout,
    Error
}

sealed interface ScanOutcome {
    data class Success(
        val observations: List<Observation>,
        val triggered: Boolean,
        val elapsedMs: Long,
        val rawCount: Int
    ) : ScanOutcome

    data class Failure(
        val message: String,
        val code: ScanFailureCode,
        val retryAfterMs: Long = 0L
    ) : ScanOutcome
}

class AndroidWifiScanner(private val context: Context) {
    private val appContext = context.applicationContext
    private val wifiManager: WifiManager
        get() = appContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
    private val acceptedScanElapsedMs = mutableListOf<Long>()

    suspend fun scanOnce(timeoutMs: Long = DEFAULT_TIMEOUT_MS): ScanOutcome {
        val startedNs = SystemClock.elapsedRealtimeNanos()
        preflightFailure()?.let { failure ->
            AppLog.w("WifiScanner", "Preflight failed code=${failure.code}: ${failure.message}")
            return failure
        }
        AppLog.i("WifiScanner", "Starting scan request timeoutMs=$timeoutMs")
        val outcome = withTimeoutOrNull(timeoutMs) { awaitFreshScan(startedNs) }
        return outcome ?: ScanOutcome.Failure(
            "The Wi-Fi scan did not finish within ${timeoutMs / 1000} seconds. Keep this screen open and try again.",
            ScanFailureCode.Timeout
        ).also {
            AppLog.w("WifiScanner", "Scan timed out after ${timeoutMs}ms")
        }
    }

    private fun recordAcceptedScan() {
        val now = SystemClock.elapsedRealtime()
        while (acceptedScanElapsedMs.isNotEmpty() && now - acceptedScanElapsedMs.first() >= SCAN_WINDOW_MS) {
            acceptedScanElapsedMs.removeAt(0)
        }
        acceptedScanElapsedMs.add(now)
        if (acceptedScanElapsedMs.size > MAX_TRACKED_SCANS) {
            acceptedScanElapsedMs.removeAt(0)
        }
    }

    private fun throttleRemainingMs(): Long {
        val now = SystemClock.elapsedRealtime()
        while (acceptedScanElapsedMs.isNotEmpty() && now - acceptedScanElapsedMs.first() >= SCAN_WINDOW_MS) {
            acceptedScanElapsedMs.removeAt(0)
        }
        if (acceptedScanElapsedMs.size < MAX_SCANS_PER_WINDOW) return 0L
        val oldest = acceptedScanElapsedMs.first()
        return (oldest + SCAN_WINDOW_MS - now).coerceAtLeast(0L)
    }

    private fun preflightFailure(): ScanOutcome.Failure? {
        val fineGranted = ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        if (!fineGranted) {
            return ScanOutcome.Failure(
                "Location permission is required to read Wi-Fi scan results.",
                ScanFailureCode.PermissionDenied
            )
        }
        if (!isLocationEnabled()) {
            return ScanOutcome.Failure(
                "Location services are off. Turn on Location so Android can return Wi-Fi scan results.",
                ScanFailureCode.LocationDisabled
            )
        }
        if (!wifiManager.isWifiEnabled) {
            return ScanOutcome.Failure(
                "Wi-Fi is off. Turn on Wi-Fi and connect to the network you want to survey.",
                ScanFailureCode.WifiDisabled
            )
        }
        return null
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

    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    private suspend fun awaitFreshScan(startedNs: Long): ScanOutcome =
        suspendCancellableCoroutine { continuation ->
            val manager = wifiManager
            val requestedAtMicros = SystemClock.elapsedRealtimeNanos() / 1000L
            val finished = AtomicBoolean(false)
            val cleaned = AtomicBoolean(false)
            var startedByApp = false
            var callback: WifiManager.ScanResultsCallback? = null
            var receiver: BroadcastReceiver? = null

            fun cleanupOnce() {
                if (!cleaned.compareAndSet(false, true)) return
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    callback?.let {
                        try {
                            manager.unregisterScanResultsCallback(it)
                        } catch (t: Throwable) {
                            AppLog.w("WifiScanner", "unregisterScanResultsCallback failed: ${t.message}")
                        }
                    }
                } else {
                    receiver?.let {
                        try {
                            appContext.unregisterReceiver(it)
                        } catch (t: Throwable) {
                            AppLog.w("WifiScanner", "unregisterReceiver failed: ${t.message}")
                        }
                    }
                }
            }

            fun finish(outcome: ScanOutcome) {
                if (!finished.compareAndSet(false, true)) return
                cleanupOnce()
                if (continuation.isActive) continuation.resume(outcome)
            }

            fun handleScanResults() {
                if (finished.get()) return
                val results = try {
                    manager.scanResults
                } catch (se: SecurityException) {
                    AppLog.e("WifiScanner", "Permission denied while reading scan results", se)
                    finish(
                        ScanOutcome.Failure(
                            "Location permission is required to read Wi-Fi scan results.",
                            ScanFailureCode.PermissionDenied
                        )
                    )
                    return
                } catch (t: Throwable) {
                    AppLog.e("WifiScanner", "Could not read scan results", t)
                    finish(
                        ScanOutcome.Failure(
                            "Could not read Wi-Fi scan results: ${t.message ?: "unknown error"}",
                            ScanFailureCode.Error
                        )
                    )
                    return
                }

                val nowMicros = SystemClock.elapsedRealtimeNanos() / 1000L
                val newest = results.maxOfOrNull { it.timestamp } ?: 0L
                val fresh = newest >= requestedAtMicros - FRESH_TOLERANCE_MICROS
                AppLog.i(
                    "WifiScanner",
                    "Scan callback results=${results.size} ageMs=${(nowMicros - newest).coerceAtLeast(0L) / 1000} fresh=$fresh triggeredByApp=$startedByApp"
                )
                if (!fresh) return

                val observations = convert(results)
                if (observations.isEmpty()) {
                    AppLog.w("WifiScanner", "Fresh scan returned no usable SSIDs, count=${results.size}")
                    finish(
                        ScanOutcome.Failure(
                            "The scan finished but no usable Wi-Fi networks were found.",
                            ScanFailureCode.Error
                        )
                    )
                    return
                }
                val elapsedMs = (SystemClock.elapsedRealtimeNanos() - startedNs) / 1_000_000L
                AppLog.i(
                    "WifiScanner",
                    "Fresh scan accepted observations=${observations.size} raw=${results.size} triggeredByApp=$startedByApp elapsedMs=$elapsedMs"
                )
                finish(
                    ScanOutcome.Success(
                        observations = observations,
                        triggered = startedByApp,
                        elapsedMs = elapsedMs,
                        rawCount = results.size
                    )
                )
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val scanCallback = object : WifiManager.ScanResultsCallback() {
                    override fun onScanResultsAvailable() {
                        handleScanResults()
                    }
                }
                callback = scanCallback
                try {
                    manager.registerScanResultsCallback(ContextCompat.getMainExecutor(appContext), scanCallback)
                } catch (t: Throwable) {
                    AppLog.e("WifiScanner", "registerScanResultsCallback failed", t)
                    finish(
                        ScanOutcome.Failure(
                            "Could not register for Wi-Fi scan results: ${t.message ?: "unknown error"}",
                            ScanFailureCode.Error
                        )
                    )
                    return@suspendCancellableCoroutine
                }
            } else {
                val scanReceiver = object : BroadcastReceiver() {
                    override fun onReceive(context: Context?, intent: Intent?) {
                        handleScanResults()
                    }
                }
                receiver = scanReceiver
                try {
                    ContextCompat.registerReceiver(
                        appContext,
                        scanReceiver,
                        IntentFilter(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION),
                        ContextCompat.RECEIVER_NOT_EXPORTED
                    )
                } catch (t: Throwable) {
                    AppLog.e("WifiScanner", "registerReceiver failed", t)
                    finish(
                        ScanOutcome.Failure(
                            "Could not register for Wi-Fi scan broadcasts: ${t.message ?: "unknown error"}",
                            ScanFailureCode.Error
                        )
                    )
                    return@suspendCancellableCoroutine
                }
            }

            continuation.invokeOnCancellation {
                AppLog.w("WifiScanner", "Scan wait canceled")
                cleanupOnce()
            }

            startedByApp = try {
                manager.startScan()
            } catch (t: Throwable) {
                AppLog.e("WifiScanner", "startScan failed", t)
                finish(
                    ScanOutcome.Failure(
                        "Could not start a Wi-Fi scan: ${t.message ?: "unknown error"}",
                        ScanFailureCode.Error
                    )
                )
                return@suspendCancellableCoroutine
            }
            AppLog.i(
                "WifiScanner",
                "Listening for scan results, triggerAccepted=$startedByApp api=${Build.VERSION.SDK_INT}"
            )
            if (startedByApp) {
                recordAcceptedScan()
            } else {
                val remaining = throttleRemainingMs()
                val retryAfterMs = (if (remaining <= 0L) FALLBACK_THROTTLE_RETRY_MS else remaining + 1_000L)
                val seconds = ((retryAfterMs + 999L) / 1000L).coerceAtLeast(1L)
                val message = "Android limits Wi-Fi scans to $MAX_SCANS_PER_WINDOW every ${SCAN_WINDOW_MS / 60_000} minutes. " +
                    "Next reading can start in about $seconds seconds."
                AppLog.w(
                    "WifiScanner",
                    "Scan trigger rejected; retryAfterMs=$retryAfterMs message=$message"
                )
                finish(ScanOutcome.Failure(message, ScanFailureCode.Throttled, retryAfterMs))
            }
        }

    private fun convert(results: List<ScanResult>): List<Observation> {
        val bestByRadio = LinkedHashMap<String, Observation>()
        for (result in results) {
            val ssid = result.SSID?.trim().orEmpty()
            val bssid = result.BSSID.orEmpty()
            if (ssid.isEmpty() || bssid.isEmpty()) continue
            if (result.frequency <= 0 || result.level > 0 || result.level < -120) continue
            val observation = Observation(
                bssid = bssid,
                ssid = ssid,
                frequencyMhz = result.frequency,
                channel = channelForFrequency(result.frequency),
                band = bandForFrequency(result.frequency),
                rssiDbm = result.level,
                channelWidthMhz = channelWidthMhz(result.channelWidth),
                wifiStandard = wifiStandardLabel(result),
                security = result.capabilities.orEmpty(),
                scanTimestampMicros = result.timestamp
            )
            val key = "${result.BSSID}|${result.frequency}"
            val existing = bestByRadio[key]
            if (existing == null || observation.rssiDbm > existing.rssiDbm) {
                bestByRadio[key] = observation
            }
        }
        return bestByRadio.values.sortedWith(
            compareByDescending<Observation> { it.rssiDbm }.thenBy { it.ssid }
        )
    }

    companion object {
        const val DEFAULT_TIMEOUT_MS = 20_000L
        private const val FRESH_TOLERANCE_MICROS = 5_000_000L
        private const val MAX_SCANS_PER_WINDOW = 4
        private const val SCAN_WINDOW_MS = 120_000L
        private const val MAX_TRACKED_SCANS = 8
        private const val FALLBACK_THROTTLE_RETRY_MS = 30_000L

        fun bandForFrequency(frequencyMhz: Int): Band = when (frequencyMhz) {
            in 2400..2500 -> Band.GHz24
            in 4900..5895 -> Band.GHz5
            in 5925..7125 -> Band.GHz6
            else -> Band.Unknown
        }

        fun channelForFrequency(frequencyMhz: Int): Int = when {
            frequencyMhz == 2484 -> 14
            frequencyMhz in 2400..2500 -> (frequencyMhz - 2407) / 5
            frequencyMhz in 4900..5895 -> (frequencyMhz - 5000) / 5
            frequencyMhz in 5925..7125 -> (frequencyMhz - 5950) / 5
            else -> 0
        }

        fun channelWidthMhz(channelWidth: Int): Int = when (channelWidth) {
            ScanResult.CHANNEL_WIDTH_20MHZ -> 20
            ScanResult.CHANNEL_WIDTH_40MHZ -> 40
            ScanResult.CHANNEL_WIDTH_80MHZ -> 80
            ScanResult.CHANNEL_WIDTH_160MHZ -> 160
            ScanResult.CHANNEL_WIDTH_80MHZ_PLUS_MHZ -> 80
            else -> if (Build.VERSION.SDK_INT >= 34 && channelWidth == ScanResult.CHANNEL_WIDTH_320MHZ) 320 else 0
        }

        fun wifiStandardLabel(result: ScanResult): String {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return ""
            return when (result.wifiStandard) {
                ScanResult.WIFI_STANDARD_LEGACY -> "Wi-Fi 1/2/3"
                ScanResult.WIFI_STANDARD_11N -> "Wi-Fi 4"
                ScanResult.WIFI_STANDARD_11AC -> "Wi-Fi 5"
                ScanResult.WIFI_STANDARD_11AX -> "Wi-Fi 6/6E"
                ScanResult.WIFI_STANDARD_11AD -> "WiGig"
                ScanResult.WIFI_STANDARD_11BE -> "Wi-Fi 7"
                else -> ""
            }
        }
    }
}
