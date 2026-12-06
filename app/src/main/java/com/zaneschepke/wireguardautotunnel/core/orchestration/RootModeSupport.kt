package com.zaneschepke.wireguardautotunnel.core.orchestration

/** Switching to Root mode failed because the root manager did not grant access. */
class RootAccessDeniedException : Exception("Root access denied")
