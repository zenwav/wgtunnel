package com.zaneschepke.wireguardautotunnel.core.orchestration

import android.content.Context
import co.touchlab.kermit.Logger
import com.wgtunnel.backend.BackendRuntime
import com.zaneschepke.wireguardautotunnel.R
import com.zaneschepke.wireguardautotunnel.domain.enums.TunnelMode
import com.zaneschepke.wireguardautotunnel.domain.repository.AppStateRepository
import com.zaneschepke.wireguardautotunnel.domain.repository.GeneralSettingRepository
import com.zaneschepke.wireguardautotunnel.domain.repository.IntegrationSettingsRepository
import com.zaneschepke.wireguardautotunnel.domain.repository.TunnelRepository
import com.zaneschepke.wireguardautotunnel.notification.TunnelNotificationService
import kotlinx.coroutines.flow.first

private val log = Logger.withTag("StartupCoordinator")

class StartupCoordinator(
    private val tunnelCoordinator: TunnelCoordinator,
    private val integrationRepository: IntegrationSettingsRepository,
    private val autoTunnelCoordinator: AutoTunnelCoordinator,
    private val tunnelRepository: TunnelRepository,
    private val bootstrapCoordinator: AppBoostrapCoordinator,
    private val appStateRepository: AppStateRepository,
    private val generalSettingRepository: GeneralSettingRepository,
    private val tunnelNotificationService: TunnelNotificationService,
    private val context: Context,
) {

    @Volatile private var vpnRevokedThisProcess = false
    @Volatile private var stickyRestoreRequested = false

    suspend fun applyStartupPolicy(): Result<Unit> = runCatching {
        val shouldRestoreAutoTunnel = autoTunnelCoordinator.shouldRestoreOnBoot()
        val settings = integrationRepository.getIntegrationSettings()
        val shouldRestoreDefaultTunnel = settings.isRestoreOnBootEnabled

        if (!shouldRestoreAutoTunnel && !shouldRestoreDefaultTunnel) {
            log.d { "Boot policy: nothing to restore" }
            return@runCatching
        }

        bootstrapCoordinator.isReady.first { it }

        if (shouldRestoreAutoTunnel) {
            log.d { "Boot policy: restoring auto-tunnel" }
            autoTunnelCoordinator.start()
            return@runCatching
        }

        val defaultTunnel = tunnelRepository.getDefaultTunnel() ?: return@runCatching
        log.d { "Boot policy: starting default tunnel ${defaultTunnel.name}" }
        tunnelCoordinator.startTunnelIfIdle(defaultTunnel)
    }

    suspend fun restoreAfterPackageReplace(): Result<Unit> = restoreRuntimeState("package replace")

    suspend fun restoreAfterStickyRestart(): Result<Unit> {
        if (stickyRestoreRequested) {
            log.d { "sticky restart: restore already requested" }
            return Result.success(Unit)
        }
        stickyRestoreRequested = true
        return restoreRuntimeState("sticky restart")
    }

    fun markVpnRevoked() {
        vpnRevokedThisProcess = true
    }

    suspend fun handleVpnRevoked() {
        vpnRevokedThisProcess = true
        log.d { "VPN revoked — clearing last-active tunnels so sticky restart does not take over" }
        appStateRepository.clearLastActiveTunnelIds()
    }

    private suspend fun restoreRuntimeState(reason: String): Result<Unit> = runCatching {
        if (vpnRevokedThisProcess) {
            log.d { "$reason: skipping restore after VPN revoke" }
            return@runCatching
        }

        bootstrapCoordinator.isReady.first { it }

        if (autoTunnelCoordinator.isEnabled()) {
            log.d { "$reason: resuming auto-tunnel" }
            autoTunnelCoordinator.start()
            return@runCatching
        }

        val lastIds = appStateRepository.getLastActiveTunnelIds()
        val tunnels = lastIds.mapNotNull { tunnelRepository.getById(it) }
        if (tunnels.size != lastIds.size) {
            appStateRepository.setLastActiveTunnelIds(tunnels.map { it.id })
        }
        if (tunnels.isEmpty()) {
            appStateRepository.clearLastActiveTunnelIds()
            log.d { "$reason: no active tunnels to restore" }
            return@runCatching
        }

        log.d { "$reason: restoring tunnels ${tunnels.map { it.id }}" }
        tunnels.forEach { tunnelCoordinator.startTunnel(it) }
    }

    suspend fun handleAlwaysOnTrigger() {
        // Android starts our VpnService for Always-on whatever the app's own setting says. Root
        // mode does not use the VPN slot, so release it for the user's other VPN app.
        if (generalSettingRepository.getGeneralSettings().tunnelMode == TunnelMode.ROOT) {
            log.d { "Always-On trigger in Root mode: stopping the VpnService" }
            bootstrapCoordinator.isReady.first { it }
            runCatching {
                BackendRuntime.requireManager().stopVpnService()
                // VpnService's start also brought up the companion service, which nothing
                // else stops while no tunnel runs. Under the lock, so a start can't slip in.
                tunnelCoordinator.exclusively {
                    if (tunnelCoordinator.backendStatus.value.activeTunnels.isEmpty()) {
                        BackendRuntime.requireManager().stopCompanionService()
                    }
                }
            }
                .onFailure { log.w(it) { "Failed to stop the VpnService in Root mode" } }
            tunnelNotificationService.showError(
                context.getString(R.string.root_mode_always_on_conflict),
            )
            return
        }

        val settings = integrationRepository.getIntegrationSettings()
        if (!settings.isAlwaysOnVpnEnabled) {
            log.d { "Always-On trigger ignored: support is disabled" }
            return
        }

        bootstrapCoordinator.isReady.first { it }

        // Auto-tunnel decides which tunnel, if any, so Always-on does not override it
        if (autoTunnelCoordinator.isEnabled()) {
            log.d { "Always-On trigger: starting auto-tunnel" }
            autoTunnelCoordinator.start()
            return
        }

        val defaultTunnel = tunnelRepository.getDefaultTunnel() ?: return
        log.d { "Always-On trigger: starting default tunnel ${defaultTunnel.name}" }
        tunnelCoordinator.startTunnelIfIdle(defaultTunnel)
    }
}
