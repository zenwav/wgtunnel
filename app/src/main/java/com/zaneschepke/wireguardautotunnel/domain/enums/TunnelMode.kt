package com.zaneschepke.wireguardautotunnel.domain.enums

enum class TunnelMode(val value: Int) {
    VPN(0),
    // 2 was Lockdown, now the kill switch in VPN mode
    PROXY(1),
    // Fork only. Keep the value, it's stored in general_settings.app_mode
    ROOT(3);

    companion object {
        fun fromValue(value: Int): TunnelMode = entries.find { it.value == value } ?: VPN
    }
}
