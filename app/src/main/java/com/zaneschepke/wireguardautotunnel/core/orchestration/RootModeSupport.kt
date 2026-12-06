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
                .takeIf { it.isNotEmpty() }
                ?.let {
                    TunnelDnsConfig(
                        defaultTransport = "plain",
                        upstream = it,
                        foreignDnsPolicy = ForeignDnsPolicy.REDIRECT,
                    )
                }
}
