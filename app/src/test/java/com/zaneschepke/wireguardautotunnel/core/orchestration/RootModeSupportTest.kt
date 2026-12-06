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
    private fun config(dns: String?) =
        Config(
            `interface` =
                InterfaceSection(
                    address = "10.2.0.2/32",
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
}
