package br.com.smellsliketech.audiohub.audio.lan

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import java.net.DatagramSocket
import java.net.Inet4Address

data class DiscoveredReceiver(val serviceName: String, val host: String)

/** Anuncia o SLT Receiver na rede local via mDNS/DNS-SD (NsdManager). */
class LanServiceAdvertiser(context: Context) {
    private val nsd = context.applicationContext.getSystemService(Context.NSD_SERVICE) as NsdManager
    private var listener: NsdManager.RegistrationListener? = null

    fun register(name: String) {
        unregister()
        val info = NsdServiceInfo().apply {
            serviceName = name
            serviceType = LanWire.SERVICE_TYPE
            port = LanWire.RECEIVER_PORT
        }
        val l = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(serviceInfo: NsdServiceInfo) = Unit
            override fun onRegistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) = Unit
            override fun onServiceUnregistered(serviceInfo: NsdServiceInfo) = Unit
            override fun onUnregistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) = Unit
        }
        listener = l
        runCatching { nsd.registerService(info, NsdManager.PROTOCOL_DNS_SD, l) }
    }

    fun unregister() {
        listener?.let { runCatching { nsd.unregisterService(it) } }
        listener = null
    }
}

/**
 * Procura SLT Receivers na rede local. As resoluções são feitas uma por vez, porque o NsdManager
 * recusa resoluções simultâneas em várias versões do Android.
 */
class LanReceiverBrowser(context: Context, private val onFound: (DiscoveredReceiver) -> Unit) {
    private val nsd = context.applicationContext.getSystemService(Context.NSD_SERVICE) as NsdManager
    private var discovery: NsdManager.DiscoveryListener? = null
    private val pending = ArrayDeque<NsdServiceInfo>()
    private var resolving = false

    fun start() {
        if (discovery != null) return
        val l = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String) = Unit
            override fun onDiscoveryStopped(serviceType: String) = Unit
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
            override fun onServiceLost(serviceInfo: NsdServiceInfo) = Unit
            override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                synchronized(pending) { pending.addLast(serviceInfo) }
                resolveNext()
            }
        }
        discovery = l
        runCatching { nsd.discoverServices(LanWire.SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, l) }
    }

    fun stop() {
        discovery?.let { runCatching { nsd.stopServiceDiscovery(it) } }
        discovery = null
        synchronized(pending) {
            pending.clear()
            resolving = false
        }
    }

    @Suppress("DEPRECATION")
    private fun resolveNext() {
        val next = synchronized(pending) {
            if (resolving || pending.isEmpty()) return
            resolving = true
            pending.removeFirst()
        }
        val result = runCatching {
            nsd.resolveService(next, object : NsdManager.ResolveListener {
                override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) = finished()
                override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
                    val host = serviceInfo.host?.hostAddress
                    if (host != null) onFound(DiscoveredReceiver(serviceInfo.serviceName, host))
                    finished()
                }
            })
        }
        if (result.isFailure) finished()
    }

    private fun finished() {
        synchronized(pending) { resolving = false }
        resolveNext()
    }
}

/**
 * Rede Wi-Fi (ou cabo) deste aparelho, mesmo quando o Android usa os dados móveis como rede
 * padrão (HyperOS "acelerar com dados móveis", Samsung "Mudar para dados móveis"). Nessas situações
 * um socket comum sai pelos dados móveis e não alcança os outros aparelhos da casa.
 */
fun localLanNetwork(context: Context): Network? {
    val cm = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    val candidates = buildList {
        cm.activeNetwork?.let { add(it) }
        @Suppress("DEPRECATION")
        cm.allNetworks.forEach { if (it !in this) add(it) }
    }
    return candidates.firstOrNull { net ->
        val caps = cm.getNetworkCapabilities(net) ?: return@firstOrNull false
        val lan = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
        lan && cm.getLinkProperties(net)?.linkAddresses?.any { it.address is Inet4Address && !it.address.isLoopbackAddress } == true
    }
}

/** Prende o socket à rede Wi-Fi/cabo, para que o tráfego da rede local não saia pelos dados móveis. */
fun lanSocketBinder(context: Context): ((DatagramSocket) -> Unit)? {
    val network = localLanNetwork(context) ?: return null
    return { socket -> network.bindSocket(socket) }
}

/** Avisa quando a rede Wi-Fi/cabo aparece, some ou muda. */
class LanNetworkWatcher(context: Context, private val onChange: () -> Unit) {
    private val cm = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    private var callback: ConnectivityManager.NetworkCallback? = null

    fun start() {
        if (callback != null) return
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) = onChange()
            override fun onLost(network: Network) = onChange()
            override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) = onChange()
        }
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .addTransportType(NetworkCapabilities.TRANSPORT_ETHERNET)
            .build()
        if (runCatching { cm.registerNetworkCallback(request, cb) }.isSuccess) callback = cb
    }

    fun stop() {
        callback?.let { runCatching { cm.unregisterNetworkCallback(it) } }
        callback = null
    }
}

/** Endereço IPv4 deste aparelho na rede Wi-Fi/cabo (para mostrar no receptor e permitir entrada manual). */
fun localIpv4Address(context: Context): String? {
    val cm = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    val network = localLanNetwork(context) ?: cm.activeNetwork ?: return null
    val props = cm.getLinkProperties(network) ?: return null
    return props.linkAddresses
        .map { it.address }
        .firstOrNull { it is Inet4Address && !it.isLoopbackAddress }
        ?.hostAddress
}
