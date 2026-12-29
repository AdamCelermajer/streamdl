package dev.streamdl.app.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import dev.streamdl.app.work.DownloadDiary
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/** is there a network with internet access. */
object Connectivity {
    /**
     * The network in use. [metered]: it costs money by the byte (mobile data, a phone's hotspot).
     * [changes]: how often it was another one, or had another address, since it is watched.
     */
    data class State(val online: Boolean, val metered: Boolean, val changes: Int = 0)

    /** True if the device has a network with internet access right now. */
    fun isOnline(context: Context): Boolean = state(context).online

    /** True if that network is a metered one. */
    fun isMetered(context: Context): Boolean = state(context).metered

    fun state(context: Context): State {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return State(online = true, metered = false)
        val caps = cm.getNetworkCapabilities(cm.activeNetwork ?: return OFFLINE) ?: return OFFLINE
        return stateOf(caps)
    }

    /** Which network is in use: only to be compared with what this said before. */
    fun network(context: Context): Any? = context.getSystemService(ConnectivityManager::class.java)?.activeNetwork

    private val OFFLINE = State(online = false, metered = false)

    private fun stateOf(caps: NetworkCapabilities): State {
        val online = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        return State(online, metered = online && !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED))
    }

    /** Emits whether there is a connection now, then every change. */
    fun observe(context: Context): Flow<Boolean> = observeState(context).map { it.online }.distinctUntilChanged()

    /** Emits the current state, then every change. */
    fun observeState(context: Context): Flow<State> = callbackFlow {
        val app = context.applicationContext
        val cm = app.getSystemService(ConnectivityManager::class.java)
        if (cm == null) {
            trySend(state(app))
            awaitClose { }
            return@callbackFlow
        }
        // (The callbacks come one after the other, on one thread.)
        val callback = object : ConnectivityManager.NetworkCallback() {
            private var current: Network? = null
            private var addresses: Set<Any>? = null
            private var blocked = false
            private var changes = 0
            private var last = state(app)

            private fun send(state: State) {
                last = state.copy(changes = 0)
                trySend(if (blocked) OFFLINE.copy(changes = changes) else state.copy(changes = changes))
            }

            override fun onAvailable(network: Network) {
                if (current != null && current != network) changes++
                if (current != network) addresses = null
                current = network
                blocked = false
                send(state(app))
            }

            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) = send(stateOf(caps))

            override fun onLinkPropertiesChanged(network: Network, link: LinkProperties) {
                // One more address is no change; one that went takes its connections along.
                val now = link.linkAddresses.mapTo(HashSet<Any>()) { it.address }
                val before = addresses
                addresses = now
                if (before == null || now.containsAll(before)) return
                changes++
                send(last)
            }

            /** The network is there, but the system does not let the app use it (power or data saving). */
            override fun onBlockedStatusChanged(network: Network, blocked: Boolean) {
                if (this.blocked == blocked) return
                this.blocked = blocked
                DownloadDiary.write(if (blocked) "the system took the network from the app" else "the system gave the network back")
                send(last)
            }

            override fun onLost(network: Network) {
                // The default network went away; a replacement (if any) is reported by onAvailable.
                send(OFFLINE)
            }
        }
        trySend(state(app))
        val registered = runCatching { cm.registerDefaultNetworkCallback(callback) }.isSuccess
        awaitClose { if (registered) runCatching { cm.unregisterNetworkCallback(callback) } }
    }.conflate().distinctUntilChanged()
}
