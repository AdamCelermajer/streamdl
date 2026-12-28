package dev.streamdl.app.desktop

import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress

/**
 * Whether there is a way to the internet: the system names the address it would use to go there.
 * Nothing is sent. An adapter that is up says little: those of virtual machines, containers and
 * private networks always are, and have no such way.
 */
internal object Network {
    // (Any address outside will do.)
    private val outside = listOf("1.1.1.1", "2606:4700:4700::1111").map { InetSocketAddress(InetAddress.getByName(it), 53) }

    // (Not a DatagramChannel: for the first one Java looks through all of the app's jars for another maker of channels.)
    fun connected(): Boolean = outside.any { address ->
        runCatching {
            DatagramSocket().use { socket ->
                socket.connect(address)
                usable(socket.localAddress)
            }
        }.getOrDefault(false)
    }

    /** Not one that a computer gives itself when nobody else does. */
    private fun usable(own: InetAddress): Boolean = !own.isAnyLocalAddress && !own.isLoopbackAddress && !own.isLinkLocalAddress
}
