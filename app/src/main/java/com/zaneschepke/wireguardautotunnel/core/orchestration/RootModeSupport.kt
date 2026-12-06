package com.zaneschepke.wireguardautotunnel.core.orchestration

import com.wgtunnel.backend.model.dns.ForeignDnsPolicy
import com.wgtunnel.backend.model.dns.TunnelDnsConfig
import com.wgtunnel.backend.util.DnsHostUtils
import com.wgtunnel.backend.util.parseDnsServersOnly
import com.wgtunnel.parser.Config
import com.zaneschepke.wireguardautotunnel.domain.model.DnsSettings
import com.zaneschepke.wireguardautotunnel.util.extensions.toTunnelDnsConfigOrNull

/** Switching to Root mode failed because the root manager did not grant access. */
class RootAccessDeniedException : Exception("Root access denied")

object RootModeSupport {

    /**
     * Root mode has no VpnService to hand DNS servers to apps, so DNS always goes through FakeDNS
     * and foreign DNS is always redirected to it, whatever the transit DNS setting says. The DNS
     * mode the user picked is kept. With DNS off, the config's own DNS servers are the upstream.
     */
    fun rootTunnelDnsConfig(dnsSettings: DnsSettings, config: Config): TunnelDnsConfig? =
        dnsSettings
            .toTunnelDnsConfigOrNull(config)
            ?.copy(foreignDnsPolicy = ForeignDnsPolicy.REDIRECT)
            ?: config
                .parseDnsServersOnly()
                .map { DnsHostUtils.ensurePort53(it) }
                // WireGuard's DNS line also lists search domains, which are not servers
                .filter { DnsHostUtils.isIpAddress(DnsHostUtils.extractHost(it)) }
                // Upstreams are tried in order, so one the tunnel cannot reach delays every
                // query. As for a resolved upstream, a server needs an interface address of its
                // family; when none has one, all are kept.
                .let { servers ->
                    val hasIpv4 = config.`interface`.address?.split(",").orEmpty().any { '.' in it }
                    val hasIpv6 = config.`interface`.hasIpv6Address
                    servers
                        .filter { if (':' in DnsHostUtils.extractHost(it)) hasIpv6 else hasIpv4 }
                        .ifEmpty { servers }
                }
                .takeIf { it.isNotEmpty() }
                ?.let {
                    TunnelDnsConfig(
                        defaultTransport = "plain",
                        upstream = it,
                        foreignDnsPolicy = ForeignDnsPolicy.REDIRECT,
                    )
                }
}
