package com.familyvault.web.app.offline

import java.io.IOException
import java.net.InetAddress
import java.net.Proxy
import java.net.ProxySelector
import java.net.SocketAddress
import java.net.URI
import java.net.UnknownHostException
import java.net.spi.InetAddressResolver
import java.net.spi.InetAddressResolver.LookupPolicy
import java.net.spi.InetAddressResolverProvider
import java.util.Collections
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.stream.Stream

/**
 * Test-only guard that catches any attempt to reach a computer other than this one:
 *
 * 1. Name lookups: Java's resolver is replaced (META-INF/services) by one that refuses every
 *    name except "localhost" and this PC's own name. Any connection to the internet by name
 *    must look the name up first, so it is caught here, before any network traffic.
 * 2. Proxy selection: every web address Java's URL classes would open passes through the
 *    default ProxySelector; ours records any address that is not 127.0.0.1.
 * 3. The connection table: [ConnectionTable] asks Windows (netstat) which connections this
 *    process holds, many times a second, and records any whose far end is not this PC.
 *
 * Records hold only a kind and a count, never document data.
 */
object NetworkGuard {
    /** A name that must always be refused; used to prove the guard is really in place. */
    const val SELF_CHECK_NAME = "family-vault-guard-self-check.invalid"

    val violations: MutableList<String> = Collections.synchronizedList(mutableListOf())
    val selfCheckHits = AtomicInteger()
    val resolverInstalled = AtomicBoolean(false)

    fun record(what: String) {
        violations += what
    }

    fun reset() {
        violations.clear()
        selfCheckHits.set(0)
    }

    private val originalProxySelector: ProxySelector? = ProxySelector.getDefault()

    fun installProxyGuard() {
        ProxySelector.setDefault(object : ProxySelector() {
            override fun select(uri: URI?): List<Proxy> {
                val host = uri?.host
                if (host == null || !isLoopbackName(host)) record("proxy-select:${uri?.scheme}")
                return listOf(Proxy.NO_PROXY)
            }

            override fun connectFailed(uri: URI?, sa: SocketAddress?, ioe: IOException?) = Unit
        })
    }

    fun removeProxyGuard() {
        ProxySelector.setDefault(originalProxySelector)
    }

    fun isLoopbackName(host: String): Boolean {
        val h = host.trim('[', ']').lowercase()
        return h == "localhost" || h.endsWith(".localhost") || h == "127.0.0.1" || h == "::1" ||
            h.startsWith("127.")
    }
}

/** Registered in src/test/resources/META-INF/services/java.net.spi.InetAddressResolverProvider. */
class GuardResolverProvider : InetAddressResolverProvider() {
    override fun get(configuration: Configuration): InetAddressResolver {
        NetworkGuard.resolverInstalled.set(true)
        val builtin = configuration.builtinResolver()
        val ownName = configuration.lookupLocalHostName().lowercase()
        return object : InetAddressResolver {
            override fun lookupByName(host: String, lookupPolicy: LookupPolicy): Stream<InetAddress> {
                val h = host.lowercase()
                if (h == NetworkGuard.SELF_CHECK_NAME) {
                    NetworkGuard.selfCheckHits.incrementAndGet()
                    throw UnknownHostException("refused by the test guard")
                }
                val own = h == ownName || h.substringBefore('.') == ownName.substringBefore('.')
                if (NetworkGuard.isLoopbackName(h) || own) return builtin.lookupByName(host, lookupPolicy)
                NetworkGuard.record("name-lookup")
                throw UnknownHostException("refused by the test guard")
            }

            override fun lookupByAddress(addr: ByteArray): String {
                val a = InetAddress.getByAddress(addr)
                if (a.isLoopbackAddress) return builtin.lookupByAddress(addr)
                NetworkGuard.record("reverse-lookup")
                throw UnknownHostException("refused by the test guard")
            }
        }
    }

    override fun name(): String = "family-vault-test-network-guard"
}
