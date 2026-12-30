package com.past9.phoneaos.ui.screens

import com.past9.phoneaos.data.SettingsStore
import com.past9.phoneaos.server.ServerClient
import com.past9.phoneaos.server.ServerLink
import kotlinx.coroutines.CancellationException

/**
 * Read-only server guardian summaries shared by Home and the Guardian screen. Nothing is requested when no
 * personal server is linked; a failed read returns empty lists so Home keeps working offline.
 */
object GuardianServer {
    data class Data(
        val subscriptions: List<GuardianSubscriptionView> = emptyList(),
        val obligations: List<GuardianObligationView> = emptyList(),
    )

    suspend fun load(settings: SettingsStore, client: ServerClient = ServerClient()): Data {
        val link = ServerLink(settings)
        if (!link.configured) return Data()
        val base = link.url ?: return Data()
        val token = link.token ?: return Data()
        return try {
            Data(
                subscriptions = GuardianParse.subscriptions(client.request(base, token, "GET", "/subscriptions")),
                obligations = GuardianParse.obligations(client.request(base, token, "GET", "/obligations")),
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Data()
        }
    }
}
