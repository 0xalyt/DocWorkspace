package com.docworkspace.app.net

import android.content.Context
import android.os.Build
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.net.Inet4Address
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean
import com.docworkspace.app.core.DiscoveryIdentity
import com.docworkspace.app.core.HostAddress
import kotlin.coroutines.resume

/** One verified DNS-SD answer. It is a route candidate, never a trust decision. */
data class DiscoveredHostRoute(val address: String, val port: Int)

/**
 * Local discovery for a PC the phone already trusts.
 *
 * The security rule is narrow on purpose: a DNS-SD answer is useful only when
 * its public host id and certificate fingerprint both match the saved pairing.
 * Even then the address is only a route candidate; the HTTPS probe still has
 * to present the pinned certificate and accept the device credential.
 */
class HostDiscovery(private val context: Context) {
    suspend fun discoverPairedHost(
        hostId: String,
        fingerprint: String,
        timeoutMs: Long = 4_000,
    ): DiscoveredHostRoute? = withContext(Dispatchers.IO) {
        val manager = context.getSystemService(NsdManager::class.java) ?: return@withContext null
        val wifi = context.applicationContext.getSystemService(WifiManager::class.java)
        val lock = wifi?.createMulticastLock("docworkspace-discovery")?.apply {
            setReferenceCounted(true)
        }
        try {
            lock?.acquire()
            withTimeoutOrNull(timeoutMs) {
                discoverOnce(manager, hostId, fingerprint.lowercase())
            }
        } finally {
            runCatching {
                if (lock?.isHeld == true) lock.release()
            }
        }
    }

    @Suppress("DEPRECATION")
    private suspend fun discoverOnce(
        manager: NsdManager,
        hostId: String,
        fingerprint: String,
    ): DiscoveredHostRoute? = suspendCancellableCoroutine { continuation ->
        val finished = AtomicBoolean(false)
        var discoveryListener: NsdManager.DiscoveryListener? = null

        fun finish(route: DiscoveredHostRoute?) {
            if (!finished.compareAndSet(false, true)) return
            discoveryListener?.let { listener ->
                runCatching { manager.stopServiceDiscovery(listener) }
            }
            if (continuation.isActive) continuation.resume(route)
        }

        val listener = object : NsdManager.DiscoveryListener {
            override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                if (!serviceInfo.serviceType.contains("_docworkspace._tcp")) return
                val resolveListener = object : NsdManager.ResolveListener {
                    override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) = Unit

                    override fun onServiceResolved(resolved: NsdServiceInfo) {
                        val addresses = if (Build.VERSION.SDK_INT >= 34) {
                            resolved.hostAddresses
                        } else {
                            listOf(resolved.host)
                        }
                        val address = addresses
                            .filterIsInstance<Inet4Address>()
                            .minByOrNull {
                                if (HostAddress.routeKind("https://${it.hostAddress}:1") == HostAddress.RouteKind.LOCAL_NETWORK) 0 else 1
                            } ?: return
                        val attributes = resolved.attributes
                        val id = attributes["host_id"]?.let { String(it) }.orEmpty()
                        val print = attributes["fingerprint"]?.let { String(it) }?.lowercase().orEmpty()
                        if (DiscoveryIdentity.matches(hostId, fingerprint, id, print)) {
                            finish(DiscoveredHostRoute(address.hostAddress ?: return, resolved.port))
                        }
                    }
                }
                runCatching {
                    if (Build.VERSION.SDK_INT >= 34) {
                        manager.resolveService(serviceInfo, Executor { command -> command.run() }, resolveListener)
                    } else {
                        manager.resolveService(serviceInfo, resolveListener)
                    }
                }
            }

            override fun onServiceLost(serviceInfo: NsdServiceInfo) = Unit
            override fun onDiscoveryStarted(serviceType: String) = Unit
            override fun onDiscoveryStopped(serviceType: String) {
                finish(null)
            }
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                finish(null)
            }
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
        }
        discoveryListener = listener
        continuation.invokeOnCancellation { finish(null) }
        runCatching {
            manager.discoverServices(
                "_docworkspace._tcp.",
                NsdManager.PROTOCOL_DNS_SD,
                listener,
            )
        }.onFailure { finish(null) }
    }
}
