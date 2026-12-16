package dev.conor.scoreboard.wifi

import java.net.URLDecoder

// The plain-text parts of Wi-Fi setup, kept separate so they can be tested without a phone.
object WifiText {
    enum class Security { OPEN, WPA, WPA3_ONLY, UNSUPPORTED }

    data class Network(val ssid: String, val security: Security, val level: Int)

    // "[WPA2-PSK-CCMP][ESS]" and friends, as Android describes a network
    fun security(capabilities: String): Security = when {
        capabilities.contains("PSK") -> Security.WPA
        capabilities.contains("SAE") -> Security.WPA3_ONLY
        capabilities.contains("EAP") || capabilities.contains("WEP") -> Security.UNSUPPORTED
        else -> Security.OPEN
    }

    // One entry per name, strongest first, without hidden networks or ones that can't work.
    fun tidy(found: List<Network>): List<Network> = found
        .filter { it.ssid.isNotBlank() && it.security != Security.UNSUPPORTED }
        .sortedByDescending { it.level }
        .distinctBy { it.ssid }

    // The standard "join this Wi-Fi" QR code text that iPhone and Android cameras understand
    fun joinQr(ssid: String, password: String): String =
        "WIFI:T:WPA;S:${qrEscape(ssid)};P:${qrEscape(password)};;"

    private fun qrEscape(s: String) = s.map { if (it in "\\;,:\"") "\\$it" else "$it" }.joinToString("")

    // A 64-digit hex password is a raw key and goes in without quotes.
    fun quotedPassword(password: String): String =
        if (password.matches(Regex("[0-9a-fA-F]{64}"))) password else "\"$password\""

    fun passwordLooksValid(password: String) = password.length in 8..63 || password.matches(Regex("[0-9a-fA-F]{64}"))

    fun parseForm(body: String): Map<String, String> = body.split("&")
        .filter { it.contains("=") }
        .associate {
            val (k, v) = it.split("=", limit = 2)
            URLDecoder.decode(k, "UTF-8") to URLDecoder.decode(v, "UTF-8")
        }

    fun html(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        .replace("\"", "&quot;").replace("'", "&#39;")
}
