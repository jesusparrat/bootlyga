package es.bootleague.tv.prefs

import android.content.Context

class ConnectionPreferences(context: Context) {
    private val prefs = context.getSharedPreferences(NAME, Context.MODE_PRIVATE)

    fun readGatewayUrl(): String = prefs.getString(KEY_URL, "").orEmpty()

    fun readToken(): String = prefs.getString(KEY_TOKEN, "").orEmpty()

    fun save(gatewayUrl: String, token: String) {
        prefs.edit()
            .putString(KEY_URL, gatewayUrl.trim())
            .putString(KEY_TOKEN, token.trim())
            .apply()
    }

    fun clear() {
        prefs.edit()
            .remove(KEY_URL)
            .remove(KEY_TOKEN)
            .apply()
    }

    fun isConfigured(): Boolean = readGatewayUrl().isNotBlank() && readToken().isNotBlank()

    companion object {
        const val NAME = "bootleague_connection"
        private const val KEY_URL = "gateway_url"
        private const val KEY_TOKEN = "bearer_token"
    }
}