package dev.conor.scoreboard

import dev.conor.scoreboard.update.UpdateRules
import dev.conor.scoreboard.wifi.WifiText
import dev.conor.scoreboard.wifi.WifiText.Network
import dev.conor.scoreboard.wifi.WifiText.Security
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime

class SetupAndUpdateTest {
    @Test
    fun readsNetworkSecurity() {
        assertEquals(Security.WPA, WifiText.security("[WPA2-PSK-CCMP][RSN-PSK-CCMP][ESS]"))
        assertEquals(Security.WPA, WifiText.security("[RSN-PSK+SAE-CCMP][ESS]"))
        assertEquals(Security.WPA3_ONLY, WifiText.security("[RSN-SAE-CCMP][ESS]"))
        assertEquals(Security.UNSUPPORTED, WifiText.security("[RSN-EAP/SHA1-CCMP][ESS]"))
        assertEquals(Security.OPEN, WifiText.security("[ESS]"))
    }

    @Test
    fun listsEachNetworkOnceStrongestFirst() {
        val list = WifiText.tidy(listOf(
            Network("Home", Security.WPA, -80), Network("", Security.WPA, -20),
            Network("Work", Security.UNSUPPORTED, -30), Network("Cafe", Security.OPEN, -60),
            Network("Home", Security.WPA, -40)))
        assertEquals(listOf("Home", "Cafe"), list.map { it.ssid })
        assertEquals(-40, list[0].level)
    }

    @Test
    fun escapesOddCharacters() {
        assertEquals("""WIFI:T:WPA;S:a\;b;P:p\:w\\d;;""", WifiText.joinQr("a;b", """p:w\d"""))
        assertEquals("&lt;b&gt;&quot;&#39;&amp;", WifiText.html("<b>\"'&"))
    }

    @Test
    fun readsTheFormEvenWithOddPasswords() {
        val form = WifiText.parseForm("ssid=Conch+House&other=&password=a%26b%3Dc%2Bd+e")
        assertEquals("Conch House", form["ssid"])
        assertEquals("a&b=c+d e", form["password"])
    }

    @Test
    fun checksPasswords() {
        assertFalse(WifiText.passwordLooksValid("short"))
        assertTrue(WifiText.passwordLooksValid("longenough"))
        assertEquals("\"longenough\"", WifiText.quotedPassword("longenough"))
        assertEquals("a".repeat(64), WifiText.quotedPassword("a".repeat(64)))
    }

    @Test
    fun updatesOncePerNight() {
        val fourAm = LocalDateTime.of(2026, 12, 20, 4, 10)
        assertTrue(UpdateRules.isDue(fourAm, null))
        assertTrue(UpdateRules.isDue(fourAm, "2026-12-19"))
        assertFalse(UpdateRules.isDue(fourAm, "2026-12-20"))
        assertFalse(UpdateRules.isDue(fourAm.withHour(3), "2026-12-19"))
        assertTrue(UpdateRules.isDue(fourAm.withHour(13), "2026-12-19")) // missed 4 AM, catch up
        assertFalse(UpdateRules.isDue(fourAm.withHour(13), "2026-12-20"))
    }

    @Test
    fun countsDown() {
        assertEquals("3:00", Format.countdown(180_000))
        assertEquals("2:05", Format.countdown(124_200))
        assertEquals("0:01", Format.countdown(1))
        assertEquals("0:00", Format.countdown(-500))
    }

    @Test
    fun restsWhenHotUntilCool() {
        assertFalse(HeatRules.shouldRest(false, 344))
        assertFalse(HeatRules.shouldRest(false, 449))
        assertTrue(HeatRules.shouldRest(false, 450))
        assertTrue(HeatRules.shouldRest(true, 420))
        assertFalse(HeatRules.shouldRest(true, 400))
        assertFalse(HeatRules.shouldRest(false, Int.MIN_VALUE)) // no reading: change nothing
        assertTrue(HeatRules.shouldRest(true, Int.MIN_VALUE))
    }

    @Test
    fun readsGithubReleases() {
        val good = JSONObject("""{"tag_name":"v7","assets":[{"name":"notes.txt","browser_download_url":"https://x/n"},
            {"name":"scoreboard.apk","browser_download_url":"https://x/a"}]}""")
        assertEquals(7, UpdateRules.parse(good)!!.version)
        assertEquals("https://x/a", UpdateRules.parse(good)!!.url)
        assertNull(UpdateRules.parse(JSONObject("""{"tag_name":"v7","assets":[]}""")))
        assertNull(UpdateRules.parse(JSONObject("""{"tag_name":"beta","assets":[]}""")))
    }
}
