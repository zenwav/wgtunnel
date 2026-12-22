package com.zaneschepke.wireguardautotunnel.core.tunnel

import com.wgtunnel.backend.Backend
import com.wgtunnel.backend.event.TunnelEvent
import com.wgtunnel.backend.model.KillSwitchConfig
import com.wgtunnel.backend.service.RuntimeManager
import com.wgtunnel.backend.state.BackendStatus
import com.zaneschepke.wireguardautotunnel.domain.model.LockdownSettings
import com.zaneschepke.wireguardautotunnel.domain.repository.GeneralSettingRepository
import java.lang.reflect.Proxy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test

/** The engine refuses a kill switch in Root mode, so the app must never ask for one there. */
class KillSwitchRootModeTest {
    private val calls = mutableListOf<String>()
    private val scope = CoroutineScope(Dispatchers.Unconfined)

    private inline fun <reified T> unused(): T =
        Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, m, _ ->
            error("Unexpected call to ${m.name}")
        } as T

    private val backend =
        object : Backend by unused<Backend>() {
            override val status = MutableStateFlow(BackendStatus())
            override val events = emptyFlow<TunnelEvent>()

            override suspend fun setKillSwitch(config: KillSwitchConfig): Result<Unit> {
                calls += "on"
                return Result.success(Unit)
            }

            override suspend fun disableKillSwitch(): Result<Unit> {
                calls += "off"
                return Result.success(Unit)
            }

            override suspend fun setAllowedLocalNetworks(networks: Set<String>): Result<Unit> =
                Result.success(Unit)
        }

    private val provider =
        TunnelBackendProvider(
            backend,
            unused<GeneralSettingRepository>(),
            scope,
            Dispatchers.Unconfined,
        )

    private fun apply(rootMode: Boolean, enabled: Boolean) = runBlocking {
        provider.setRootVpnEnabled(rootMode)
        provider.applyKillSwitch(LockdownSettings(enabled = enabled)).getOrThrow()
    }

    @After
    fun tearDown() {
        RuntimeManager.rootVpnEnabled = false
        scope.cancel()
    }

    @Test
    fun rootModeSuspendsAnEnabledKillSwitchAndLeavingRestoresIt() {
        apply(rootMode = true, enabled = true)
        apply(rootMode = false, enabled = true)
        assertEquals(listOf("off", "on"), calls)
    }

    @Test
    fun aDisabledKillSwitchStaysOffInEveryMode() {
        apply(rootMode = true, enabled = false)
        apply(rootMode = false, enabled = false)
        assertEquals(listOf("off", "off"), calls)
    }
}
