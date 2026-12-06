package com.zaneschepke.wireguardautotunnel.domain.model

import com.zaneschepke.wireguardautotunnel.domain.enums.TunnelMode
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TunnelConfigRootTest {
    private fun strict(mode: TunnelMode) =
        TunnelConfig(name = "t")
            .toBackendTunnel(
                MonitoringSettings(),
                false,
                GeneralSettings(tunnelMode = mode, strictSplitTunnelEnabled = true),
            )
            .strictSplitTunnel

    @Test fun strictSplitOffInRootMode() = assertFalse(strict(TunnelMode.ROOT))

    @Test fun strictSplitKeptInVpnMode() = assertTrue(strict(TunnelMode.VPN))
}
