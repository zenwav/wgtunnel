package com.zaneschepke.wireguardautotunnel.core.orchestration

import com.wgtunnel.backend.model.dns.ForeignDnsPolicy
import com.wgtunnel.backend.model.dns.TunnelDnsConfig
import com.wgtunnel.parser.Config
import com.wgtunnel.parser.InterfaceSection
import com.wgtunnel.parser.PeerSection
import com.wgtunnel.parser.crypto.Key
import com.zaneschepke.wireguardautotunnel.domain.enums.ForeignDnsPolicy as AppForeignDnsPolicy
import com.zaneschepke.wireguardautotunnel.domain.enums.TunnelDnsMode
import com.zaneschepke.wireguardautotunnel.domain.enums.TunnelDnsProtocol
import com.zaneschepke.wireguardautotunnel.domain.model.DnsSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RootModeSupportTest {
    private fun config(dns: String?, address: String = "10.2.0.2/32, fd00::2/128") =
        Config(
            `interface` =
                InterfaceSection(
                    address = address,
                    privateKey = Key.generatePrivateKey().toBase64(),
                    dns = dns,
                ),
            peers =
                listOf(
                    PeerSection(
                        publicKey = Key.generatePrivateKey().toBase64(),
                        allowedIPs = "0.0.0.0/0",
                    ),
                ),
        )

    @Test
    fun defaultModeUsesConfigDnsThroughFakeDns() =
        assertEquals(
            TunnelDnsConfig(
                defaultTransport = "plain",
                upstream = listOf("10.2.0.1:53"),
                foreignDnsPolicy = ForeignDnsPolicy.REDIRECT,
            ),
            RootModeSupport.rootTunnelDnsConfig(DnsSettings(), config("10.2.0.1")),
        )

    @Test
    fun defaultModeWithoutDnsIsNull() =
        assertNull(RootModeSupport.rootTunnelDnsConfig(DnsSettings(), config(null)))

    @Test
    fun defaultModeDropsSearchDomains() =
        assertEquals(
            listOf("10.2.0.1:53", "9.9.9.9:5353", "[2001:db8::1]:53", "[2001:db8::2]:5353"),
            RootModeSupport.rootTunnelDnsConfig(
                    DnsSettings(),
                    config(
                        "10.2.0.1, home.arpa, 9.9.9.9:5353, 2001:db8::1, [2001:db8::2]:5353, " +
                            "corp.internal",
                    ),
                )
                ?.upstream,
        )

    @Test
    fun defaultModeWithOnlySearchDomainsIsNull() =
        assertNull(RootModeSupport.rootTunnelDnsConfig(DnsSettings(), config("home.arpa")))

    @Test
    fun defaultModeDropsIpv6ServersWithoutAnIpv6Address() =
        assertEquals(
            listOf("10.2.0.1:53"),
            RootModeSupport.rootTunnelDnsConfig(
                    DnsSettings(),
                    config("2001:db8::1, 10.2.0.1", address = "10.2.0.2/32"),
                )
                ?.upstream,
        )

    @Test
    fun defaultModeKeepsIpv6ServersWhenNoOtherServerIsLeft() =
        assertEquals(
            listOf("[2001:db8::1]:53"),
            RootModeSupport.rootTunnelDnsConfig(
                    DnsSettings(),
                    config("2001:db8::1", address = "10.2.0.2/32"),
                )
                ?.upstream,
        )

    @Test
    fun defaultModeDropsIpv4ServersWithoutAnIpv4Address() =
        assertEquals(
            listOf("[2001:db8::1]:53"),
            RootModeSupport.rootTunnelDnsConfig(
                    DnsSettings(),
                    config("10.2.0.1, 2001:db8::1", address = "fd00::2/128"),
                )
                ?.upstream,
        )

    @Test
    fun defaultModeKeepsIpv4ServersWhenNoOtherServerIsLeft() =
        assertEquals(
            listOf("10.2.0.1:53"),
            RootModeSupport.rootTunnelDnsConfig(
                    DnsSettings(),
                    config("10.2.0.1", address = "fd00::2/128"),
                )
                ?.upstream,
        )

    @Test
    fun defaultModeKeepsEveryServerWithoutAnAddress() =
        assertEquals(
            listOf("10.2.0.1:53", "[2001:db8::1]:53"),
            RootModeSupport.rootTunnelDnsConfig(
                    DnsSettings(),
                    config("10.2.0.1, 2001:db8::1", address = ""),
                )
                ?.upstream,
        )

    @Test
    fun encryptedModeForcesRedirect() {
        val dns =
            DnsSettings(
                tunnelDnsMode = TunnelDnsMode.Encrypted,
                tunnelDnsProtocol = TunnelDnsProtocol.Doh,
                tunnelDnsEndpoint = "https://dns.quad9.net/dns-query",
                foreignDnsPolicy = AppForeignDnsPolicy.Block,
            )
        val result = RootModeSupport.rootTunnelDnsConfig(dns, config("10.2.0.1"))!!
        assertEquals("doh", result.defaultTransport)
        assertEquals(listOf("https://dns.quad9.net/dns-query"), result.upstream)
        assertEquals(ForeignDnsPolicy.REDIRECT, result.foreignDnsPolicy)
    }

    @Test
    fun defaultModeKeepsEveryServerAndItsPort() =
        assertEquals(
            listOf("10.2.0.1:53", "[2001:db8::1]:53", "9.9.9.9:5353"),
            RootModeSupport.rootTunnelDnsConfig(
                    DnsSettings(),
                    config("10.2.0.1, 2001:db8::1, 9.9.9.9:5353"),
                )!!
                .upstream,
        )

    // Root mode has no VpnService to send foreign DNS anywhere else, so Allow is redirected too.
    @Test
    fun systemOnlyModeForcesRedirect() {
        val dns =
            DnsSettings(
                tunnelDnsMode = TunnelDnsMode.AllLocal,
                foreignDnsPolicy = AppForeignDnsPolicy.Allow,
            )
        val result = RootModeSupport.rootTunnelDnsConfig(dns, config("10.2.0.1"))!!
        assertEquals("local", result.defaultTransport)
        assertEquals(ForeignDnsPolicy.REDIRECT, result.foreignDnsPolicy)
    }

    @Test
    fun splitModeKeepsSuffixesAndForcesRedirect() {
        val dns =
            DnsSettings(
                tunnelDnsMode = TunnelDnsMode.Split,
                tunnelDnsProtocol = TunnelDnsProtocol.Doh,
                tunnelDnsEndpoint = "https://dns.quad9.net/dns-query",
                localSuffixes = "lan, example.net",
                foreignDnsPolicy = AppForeignDnsPolicy.Allow,
            )
        val result = RootModeSupport.rootTunnelDnsConfig(dns, config("10.2.0.1"))!!
        assertEquals("doh", result.defaultTransport)
        assertEquals(listOf("https://dns.quad9.net/dns-query"), result.upstream)
        assertEquals(listOf("lan", "example.net"), result.localSuffixes)
        assertEquals(ForeignDnsPolicy.REDIRECT, result.foreignDnsPolicy)
    }

    @Test
    fun splitModeWithTunnelServersUsesTheConfigDns() {
        val dns =
            DnsSettings(
                tunnelDnsMode = TunnelDnsMode.Split,
                tunnelDnsProtocol = TunnelDnsProtocol.Plain,
                useTunnelDnsServersInSplit = true,
                localSuffixes = "lan",
            )
        val result = RootModeSupport.rootTunnelDnsConfig(dns, config("10.2.0.1"))!!
        assertEquals("plain", result.defaultTransport)
        assertEquals(listOf("10.2.0.1:53"), result.upstream)
        assertEquals(ForeignDnsPolicy.REDIRECT, result.foreignDnsPolicy)
    }
}
