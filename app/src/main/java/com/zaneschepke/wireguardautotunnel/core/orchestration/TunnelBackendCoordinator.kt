package com.zaneschepke.wireguardautotunnel.core.orchestration

import com.zaneschepke.wireguardautotunnel.core.tunnel.TunnelProvider
import com.zaneschepke.wireguardautotunnel.domain.enums.TunnelMode
import com.zaneschepke.wireguardautotunnel.domain.repository.GeneralSettingRepository
import com.zaneschepke.wireguardautotunnel.domain.repository.LockdownSettingsRepository
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

class TunnelBackendCoordinator(
    private val tunnelCoordinator: TunnelCoordinator,
    private val tunnelProvider: TunnelProvider,
    private val settingsRepository: GeneralSettingRepository,
    private val lockdownRepository: LockdownSettingsRepository,
) {

    suspend fun changeMode(newMode: TunnelMode): Result<Unit> {

        val settings = settingsRepository.getGeneralSettings()
        val oldMode = settings.tunnelMode

        if (oldMode == newMode) {
            return Result.success(Unit)
        }

        // Asked before taking the tunnel lock, because the root manager may show a prompt
        if (newMode == TunnelMode.ROOT && !tunnelProvider.requestRootAccess()) {
            return Result.failure(RootAccessDeniedException())
        }

        // Holds the tunnel lock so a lockdown save or tunnel start can't rebuild the kill switch
        // in between, and is not cancellable so a half finished switch can't be left behind
        return withContext(NonCancellable) {
            tunnelCoordinator.exclusively {
                runCatching {
                    // The kill switch stays up through the switch, except into Root mode
                    tunnelProvider.stopActiveTunnels().getOrThrow()
                    if (oldMode == TunnelMode.ROOT) tunnelProvider.cleanupRootVpn()
                    tunnelProvider.setRootVpnEnabled(newMode == TunnelMode.ROOT)
                    // Suspends the kill switch when entering Root mode, restores it when leaving
                    if (oldMode == TunnelMode.ROOT || newMode == TunnelMode.ROOT) {
                        tunnelProvider
                            .applyKillSwitch(lockdownRepository.getLockdownSettings())
                            .getOrThrow()
                    }
                    settingsRepository.updateAppMode(newMode)

                    // A start queued on the lock runs as soon as it is released and reads the
                    // cached settings snapshot, which only catches up with the write a moment later
                    tunnelCoordinator.awaitSnapshotMode(newMode)
                }
                    .onFailure { tunnelProvider.setRootVpnEnabled(oldMode == TunnelMode.ROOT) }
            }
        }
    }

    /** Whether switching to [newMode] needs Android's VPN permission. Doesn't ask for it. */
    suspend fun needsVpnPermission(newMode: TunnelMode): Boolean =
        when (newMode) {
            TunnelMode.VPN -> true
            // Leaving Root mode turns a suspended kill switch back on
            TunnelMode.PROXY ->
                settingsRepository.getGeneralSettings().tunnelMode == TunnelMode.ROOT &&
                    lockdownRepository.getLockdownSettings().enabled
            TunnelMode.ROOT -> false
        }

    suspend fun setKillSwitchEnabled(enabled: Boolean): Result<Unit> =
        withContext(NonCancellable) {
            val updated = lockdownRepository.getLockdownSettings().copy(enabled = enabled)
            tunnelCoordinator.applyKillSwitch(updated).onSuccess {
                lockdownRepository.upsert(updated)
            }
        }
}
