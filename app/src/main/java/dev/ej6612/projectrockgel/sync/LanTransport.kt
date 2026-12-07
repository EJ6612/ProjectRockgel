package dev.ej6612.projectrockgel.sync

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.SecureRandom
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
 */
class LanTransport(
    context: Context,
    private val serviceType: String,
    private val onIncoming: (Socket) -> Unit,
    private val onFound: (attributes: Map<String, String>, address: InetSocketAddress) -> Unit
) {
    private val nsd = context.applicationContext.getSystemService(NsdManager::class.java)

    // Random each time, so this phone can skip its own announcement
    // without announcing anything that identifies it.
    val instanceId: String = ByteArray(6).also(SecureRandom()::nextBytes)
        .joinToString("") { "%02x".format(it) }

    private var serverSocket: ServerSocket? = null
    private val active = AtomicInteger(0)
    private var registration: NsdManager.RegistrationListener? = null
    private var discovery: NsdManager.DiscoveryListener? = null
    private var attributes: Map<String, String>? = null

    /** Starts listening, announcing [attributes], and looking for other phones. */
    @Synchronized
    fun start(attributes: Map<String, String>) {
        if (this.attributes == attributes && serverSocket != null) return
        stop()
        this.attributes = attributes

        val server = ServerSocket(0)
        serverSocket = server
        thread(name = "sync-accept", isDaemon = true) {
            while (!server.isClosed) {
                val socket = try {
                    server.accept()
                } catch (e: IOException) {
                    break // closed by stop()
                }
                // A cap on connections being handled at once, so a stranger
                // on the network can't use up the phone by opening many.
                if (active.incrementAndGet() > MAX_INCOMING) {
                    active.decrementAndGet()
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
                    }
                }
            }
        }

        val info = NsdServiceInfo().apply {
            serviceName = SERVICE_NAME
            serviceType = this@LanTransport.serviceType
            port = server.localPort
            attributes.forEach { (key, value) -> setAttribute(key, value) }
            setAttribute(ATTR_INSTANCE, instanceId)
        }
        val registrationListener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(info: NsdServiceInfo) {}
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
            override fun onServiceFound(info: NsdServiceInfo) = resolve(info)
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
    }

    /** Opens a connection to the phone at [address]. */
    fun connect(address: InetSocketAddress, readTimeoutMs: Int = HANDSHAKE_TIMEOUT_MS): Socket =
        Socket().apply {
            connect(address, CONNECT_TIMEOUT_MS)
            soTimeout = readTimeoutMs
        }

    // Looks up a found phone's address and attributes.
    @Suppress("DEPRECATION") // resolveService still works, and is simpler for one partner.
    private fun resolve(found: NsdServiceInfo) {
        nsd.resolveService(found, object : NsdManager.ResolveListener {
            override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) {}
            override fun onServiceResolved(info: NsdServiceInfo) {
                val theirs = info.attributes.mapValues { (_, value) -> value?.decodeToString().orEmpty() }
                if (theirs[ATTR_INSTANCE] == instanceId) return
                val host: InetAddress = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    info.hostAddresses.firstOrNull()
                } else {
                    info.host
                } ?: return
                onFound(theirs, InetSocketAddress(host, info.port))
            }
        })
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
        private const val MAX_INCOMING = 2
    }
}
