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
import kotlin.concurrent.thread

/**
 * Finds the partner's phone on the same Wi-Fi network and connects to it
 * directly. Nothing goes through the internet.
 *
 * Both phones listen for connections on a free port and announce it on the
 * local network with Android's network service discovery (mDNS / DNS-SD,
 * the same system as Apple's Bonjour). Each announcement carries the pair's
 * discovery tag (SyncCrypto.discoveryTag), so the phones recognise each
 * other and ignore everyone else.
 *
 * @param onIncoming called on a background thread for each phone that connects.
 * @param onPartnerFound called when the partner's phone is found (or found again).
 */
class LanTransport(
    context: Context,
    private val onIncoming: (Socket) -> Unit,
    private val onPartnerFound: (InetSocketAddress) -> Unit
) {
    private val nsd = context.applicationContext.getSystemService(NsdManager::class.java)

    // Random each time, so this phone can skip its own announcement
    // without announcing anything that identifies it.
    private val instanceId = ByteArray(6).also(SecureRandom()::nextBytes)
        .joinToString("") { "%02x".format(it) }

    private var serverSocket: ServerSocket? = null
    private var registration: NsdManager.RegistrationListener? = null
    private var discovery: NsdManager.DiscoveryListener? = null
    private var tag: String? = null

    /** Starts listening and looking for the partner with discovery [tag]. */
    @Synchronized
    fun start(tag: String) {
        if (this.tag == tag && serverSocket != null) return
        stop()
        this.tag = tag

        val server = ServerSocket(0)
        serverSocket = server
        thread(name = "sync-accept", isDaemon = true) {
            while (!server.isClosed) {
                val socket = try {
                    server.accept()
                } catch (e: IOException) {
                    break // closed by stop()
                }
                thread(name = "sync-incoming", isDaemon = true) { onIncoming(socket) }
            }
        }

        val info = NsdServiceInfo().apply {
            serviceName = SERVICE_NAME
            serviceType = SERVICE_TYPE
            port = server.localPort
            setAttribute(ATTR_TAG, tag)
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
        nsd.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, discoveryListener)
    }

    @Synchronized
    fun stop() {
        registration?.let { runCatching { nsd.unregisterService(it) } }
        discovery?.let { runCatching { nsd.stopServiceDiscovery(it) } }
        registration = null
        discovery = null
        runCatching { serverSocket?.close() }
        serverSocket = null
        tag = null
    }

    /** Opens a connection to the partner's phone at [address]. */
    fun connect(address: InetSocketAddress): Socket =
        Socket().apply {
            connect(address, CONNECT_TIMEOUT_MS)
            soTimeout = READ_TIMEOUT_MS
        }

    // Looks up a found phone's address and checks it is the partner.
    @Suppress("DEPRECATION") // resolveService still works, and is simpler for one partner.
    private fun resolve(found: NsdServiceInfo) {
        nsd.resolveService(found, object : NsdManager.ResolveListener {
            override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) {}
            override fun onServiceResolved(info: NsdServiceInfo) {
                val attributes = info.attributes
                val theirTag = attributes[ATTR_TAG]?.decodeToString()
                val theirInstance = attributes[ATTR_INSTANCE]?.decodeToString()
                if (theirTag != tag || theirInstance == instanceId) return
                val host: InetAddress = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    info.hostAddresses.firstOrNull()
                } else {
                    info.host
                } ?: return
                onPartnerFound(InetSocketAddress(host, info.port))
            }
        })
    }

    companion object {
        const val SERVICE_TYPE = "_rockgel-sync._tcp."
        private const val SERVICE_NAME = "Rockgel"
        private const val ATTR_TAG = "t"
        private const val ATTR_INSTANCE = "i"
        private const val CONNECT_TIMEOUT_MS = 5_000
        const val READ_TIMEOUT_MS = 30_000
    }
}
