package dev.streamdl.app.desktop

import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.StandardProtocolFamily
import java.nio.channels.DatagramChannel

/**
 * Whether there is a way to the internet: the system names the address it would use to go there.
 * Nothing is sent. An adapter that is up says little: those of virtual machines, containers and
 * private networks always are, and have no such way.
 */
internal object Network {
    // (Any address outside will do.)
    private val outside = listOf(
        StandardProtocolFamily.INET to InetAddress.getByAddress(byteArrayOf(1, 1, 1, 1)),
        StandardProtocolFamily.INET6 to InetAddress.getByName("2606:4700:4700::1111"),
    )

    fun connected(): Boolean = outside.any { (family, address) ->
        runCatching {
            DatagramChannel.open(family).use { channel ->
                channel.connect(InetSocketAddress(address, 53))
                usable((channel.localAddress as InetSocketAddress).address)
            }
        }.getOrDefault(false)
    }

    /** Not one that a computer gives itself when nobody else does. */
    private fun usable(own: InetAddress): Boolean = !own.isAnyLocalAddress && !own.isLoopbackAddress && !own.isLinkLocalAddress
}
