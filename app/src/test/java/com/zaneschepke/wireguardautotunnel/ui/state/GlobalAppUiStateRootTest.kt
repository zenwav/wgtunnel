package com.zaneschepke.wireguardautotunnel.ui.state

import com.zaneschepke.wireguardautotunnel.R
import com.zaneschepke.wireguardautotunnel.domain.enums.TunnelMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GlobalAppUiStateRootTest {

    @Test
    fun rootModeSplitsAppsButHasNoVpnOnlySettings() {
        val root = GlobalAppUiState(tunnelMode = TunnelMode.ROOT)
        assertTrue(root.splitsApps)
        assertNull(root.splitInactiveReason)
        assertEquals(R.string.not_applied_in_root_mode, root.vpnOnlyInactiveReason)
    }

    @Test
    fun otherModesMatchUpstream() {
        val vpn = GlobalAppUiState(tunnelMode = TunnelMode.VPN)
        val killSwitch = vpn.copy(killSwitchEnabled = true)
        val proxy = GlobalAppUiState(tunnelMode = TunnelMode.PROXY)
        assertTrue(vpn.splitsApps)
        assertNull(vpn.splitInactiveReason)
        for (state in listOf(killSwitch, proxy)) {
            assertFalse(state.splitsApps)
            assertEquals(state.vpnOnlyInactiveReason, state.splitInactiveReason)
        }
    }
}
