// SPDX-License-Identifier: GPL-3.0-or-later

package dev.ej6612.projectrockgel.sync

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import java.io.IOException
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/**
 * Finds other phones running the app on the same Wi-Fi network and connects
 * to them directly. Nothing goes through the internet.
 *
 * The phone listens for connections on a free port and announces it on the
 * local network with Android's network service discovery (mDNS / DNS-SD,
 * the same system as Apple's Bonjour), with a few attributes that say who
 * it is looking for. Used for syncing ([SYNC_SERVICE]: the attribute is the
 * pair's discovery tag) and for pairing ([PAIRING_SERVICE]).
 *
 * @param serviceType [SYNC_SERVICE] or [PAIRING_SERVICE].
 * @param onIncoming called on a background thread for each phone that connects.
 * @param onFound called with another phone's attributes and address when it
 *   is found (this phone's own announcement is skipped).
 * @param maxIncoming the most connections handled at once. Each other phone
 *   gets at most one, so this is the number of other phones expected to
 *   connect at the same time: 2 today (the partner, plus room for one
 *   stranger who hasn't been turned away yet). A future group with a
 *   wedding planner or read-only members would raise it.
 */
class LanTransport(
    context: Context,
    private val serviceType: String,
    private val onIncoming: (Socket) -> Unit,
    private val onFound: (attributes: Map<String, String>, address: InetSocketAddress) -> Unit,
    private val maxIncoming: Int = DEFAULT_MAX_INCOMING
) {
    private val nsd = context.applicationContext.getSystemService(NsdManager::class.java)

    // Random each time, so this phone can skip its own announcement
    // without announcing anything that identifies it.
    val instanceId: String = ByteArray(6).also(SecureRandom()::nextBytes)
        .joinToString("") { "%02x".format(it) }

    private var serverSocket: ServerSocket? = null
    private val active = AtomicInteger(0)
    // The phones (IP addresses) with a connection being handled now.
    private val activeHosts = ConcurrentHashMap.newKeySet<InetAddress>()
    private var registration: NsdManager.RegistrationListener? = null
    private var discovery: NsdManager.DiscoveryListener? = null
    private var attributes: Map<String, String>? = null

    // The name Android gave this phone's own announcement (it can add
    // " (2)" if the name is taken), so it can be skipped without a lookup.
    @Volatile private var registeredName: String? = null
    // Found phones waiting to be looked up. Older Android versions look up
    // only one service at a time and fail any other started meanwhile, so
    // lookups are made one after another.
    private val resolveQueue = ArrayDeque<NsdServiceInfo>()
    private var resolving = false
    // Changes on every start() and stop(), so lookups from before are ignored.
    @Volatile private var generation = 0

    /** Starts listening, announcing [attributes], and looking for other phones. */
    @Synchronized
    fun start(attributes: Map<String, String>) {
        if (this.attributes == attributes && serverSocket != null) return
        stop()
        this.attributes = attributes
        val myGeneration = generation

        val server = ServerSocket(0)
        serverSocket = server
        thread(name = "sync-accept", isDaemon = true) {
            while (!server.isClosed) {
                val socket = try {
                    server.accept()
                } catch (e: IOException) {
                    break // closed by stop()
                }
                // One connection at a time from each phone, and a cap on all
                // of them, so a stranger on the network can't use up the
                // phone, or keep the partner out, by opening many.
                val host = socket.inetAddress
                if (!activeHosts.add(host)) {
                    runCatching { socket.close() }
                    continue
                }
                if (active.incrementAndGet() > maxIncoming) {
                    active.decrementAndGet()
                    activeHosts.remove(host)
                    runCatching { socket.close() }
                    continue
                }
                thread(name = "sync-incoming", isDaemon = true) {
                    try {
                        // Short until the other phone proves itself; the
                        // handler can allow longer once it has.
                        socket.soTimeout = HANDSHAKE_TIMEOUT_MS
                        onIncoming(socket)
                    } catch (e: Exception) {
                        // Never let one bad connection crash the app.
                    } finally {
                        runCatching { socket.close() }
                        active.decrementAndGet()
                        activeHosts.remove(host)
                    }
                }
            }
        }

        val info = NsdServiceInfo().apply {
            // Unique, so two phones' names never clash (Android would
            // rename one) and this phone can recognise its own.
            serviceName = "$SERVICE_NAME-$instanceId"
            serviceType = this@LanTransport.serviceType
            port = server.localPort
            attributes.forEach { (key, value) -> setAttribute(key, value) }
            setAttribute(ATTR_INSTANCE, instanceId)
        }
        val registrationListener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(info: NsdServiceInfo) {
                registeredName = info.serviceName
            }
            override fun onRegistrationFailed(info: NsdServiceInfo, errorCode: Int) {}
            override fun onServiceUnregistered(info: NsdServiceInfo) {}
            override fun onUnregistrationFailed(info: NsdServiceInfo, errorCode: Int) {}
        }
        registration = registrationListener
        nsd.registerService(info, NsdManager.PROTOCOL_DNS_SD, registrationListener)

        val discoveryListener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String) {}
            override fun onDiscoveryStopped(serviceType: String) {}
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {}
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
            override fun onServiceLost(info: NsdServiceInfo) {}
            override fun onServiceFound(info: NsdServiceInfo) {
                // This phone's own (by the name asked for, or the one Android gave it).
                if (info.serviceName == "$SERVICE_NAME-$instanceId" || info.serviceName == registeredName) return
                enqueue(info, myGeneration, attempt = 1)
            }
        }
        discovery = discoveryListener
        nsd.discoverServices(serviceType, NsdManager.PROTOCOL_DNS_SD, discoveryListener)
    }

    @Synchronized
    fun stop() {
        registration?.let { runCatching { nsd.unregisterService(it) } }
        discovery?.let { runCatching { nsd.stopServiceDiscovery(it) } }
        registration = null
        discovery = null
        runCatching { serverSocket?.close() }
        serverSocket = null
        attributes = null
        registeredName = null
        generation++
        synchronized(resolveQueue) {
            resolveQueue.clear()
            resolving = false
        }
    }

    /** Opens a connection to the phone at [address]. */
    fun connect(address: InetSocketAddress, readTimeoutMs: Int = HANDSHAKE_TIMEOUT_MS): Socket =
        Socket().apply {
            connect(address, CONNECT_TIMEOUT_MS)
            soTimeout = readTimeoutMs
        }

    // Queues a found phone to be looked up, unless it is already waiting.
    private fun enqueue(found: NsdServiceInfo, myGeneration: Int, attempt: Int) {
        val start = synchronized(resolveQueue) {
            if (myGeneration != generation) return
            if (resolveQueue.none { it.serviceName == found.serviceName }) {
                resolveQueue.addLast(found)
            }
            // Starts the next lookup if none is running.
            if (resolving) null else resolveQueue.removeFirstOrNull()?.also { resolving = true }
        }
        start?.let { resolve(it, myGeneration, attempt) }
    }

    // The last lookup finished: starts the next one, if any.
    private fun resolveNext(myGeneration: Int) {
        val next = synchronized(resolveQueue) {
            if (myGeneration != generation) return
            resolveQueue.removeFirstOrNull().also { resolving = it != null }
        }
        next?.let { resolve(it, myGeneration, attempt = 1) }
    }

    // Looks up a found phone's address and attributes.
    @Suppress("DEPRECATION") // resolveService still works, and is simpler for one partner.
    private fun resolve(found: NsdServiceInfo, myGeneration: Int, attempt: Int) {
        val listener = object : NsdManager.ResolveListener {
            override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) {
                resolveNext(myGeneration)
                // Busy with another lookup (e.g. the pairing screen's): try
                // this one again shortly, a few times.
                if (errorCode == NsdManager.FAILURE_ALREADY_ACTIVE && attempt < MAX_RESOLVE_ATTEMPTS) {
                    thread(isDaemon = true) {
                        Thread.sleep(RESOLVE_RETRY_MS)
                        enqueue(found, myGeneration, attempt + 1)
                    }
                }
            }

            override fun onServiceResolved(info: NsdServiceInfo) {
                resolveNext(myGeneration)
                if (myGeneration != generation) return // stopped since
                val theirs = info.attributes.mapValues { (_, value) -> value?.decodeToString().orEmpty() }
                if (theirs[ATTR_INSTANCE] == instanceId) return
                val host: InetAddress = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    // An IPv4 address if there is one: IPv6 link-local
                    // addresses can need a network interface to connect.
                    info.hostAddresses.firstOrNull { it is Inet4Address } ?: info.hostAddresses.firstOrNull()
                } else {
                    info.host
                } ?: return
                onFound(theirs, InetSocketAddress(host, info.port))
            }
        }
        try {
            nsd.resolveService(found, listener)
        } catch (e: IllegalArgumentException) {
            resolveNext(myGeneration) // e.g. Android refused the listener
        }
    }

    companion object {
        /** Paired phones syncing. */
        const val SYNC_SERVICE = "_rockgel-sync._tcp."
        /** Phones on the pairing screen. */
        const val PAIRING_SERVICE = "_rockgel-pair._tcp."
        private const val SERVICE_NAME = "Rockgel"
        /** Each phone's random instance ID, see [instanceId]. */
        const val ATTR_INSTANCE = "i"
        private const val CONNECT_TIMEOUT_MS = 5_000
        /** How long to wait for a phone that hasn't proved itself yet. */
        const val HANDSHAKE_TIMEOUT_MS = 5_000
        /** How long to wait once it has. */
        const val READ_TIMEOUT_MS = 30_000
        const val DEFAULT_MAX_INCOMING = 2
        private const val MAX_RESOLVE_ATTEMPTS = 3
        private const val RESOLVE_RETRY_MS = 500L
    }
}
