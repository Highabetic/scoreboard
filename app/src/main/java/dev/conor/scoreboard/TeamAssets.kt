package dev.conor.scoreboard

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.util.Log
import org.json.JSONArray

// Team colors and logos bundled in the app (downloaded by scripts/fetch_team_assets.py).
// Teams are matched by full name ("Baltimore Orioles"), which ESPN and MLB both use,
// then by abbreviation as a backup.
class TeamAssets(private val context: Context) {

    class Style(val color: Int, val altColor: Int, val logoPath: String?)

    private val byName = HashMap<String, Style>()
    private val byAbbr = HashMap<String, Style>()
    private val logos = HashMap<String, Bitmap?>()

    init {
        for (league in League.entries) {
            val file = "teams/${league.name.lowercase()}.json"
            try {
                val arr = JSONArray(context.assets.open(file).bufferedReader().use { it.readText() })
                for (i in 0 until arr.length()) {
                    val t = arr.getJSONObject(i)
                    val style = Style(
                        color = parseColor(t.optString("color"), Color.DKGRAY),
                        altColor = parseColor(t.optString("altColor"), Color.GRAY),
                        logoPath = t.optString("logo").ifEmpty { null }.takeIf { !t.isNull("logo") },
                    )
                    byName["${league.name}|${t.optString("fullName")}"] = style
                    byAbbr["${league.name}|${t.optString("abbr")}"] = style
                }
            } catch (e: Exception) {
                Log.w(TeamFeed.TAG, "couldn't load $file", e)
            }
        }
    }

    fun style(team: TeamRef): Style? =
        byName["${team.league.name}|${team.fullName}"] ?: byAbbr["${team.league.name}|${team.abbr}"]

    fun color(team: TeamRef): Int = style(team)?.color ?: Color.DKGRAY

    // null means draw the abbreviation in team colors instead.
    fun logo(team: TeamRef): Bitmap? {
        val path = style(team)?.logoPath ?: return null
        return logos.getOrPut(path) {
            try {
                context.assets.open(path).use { BitmapFactory.decodeStream(it) }
            } catch (e: Exception) {
                Log.w(TeamFeed.TAG, "couldn't load logo $path", e)
                null
            }
        }
    }

    private fun parseColor(s: String, fallback: Int): Int =
        try { Color.parseColor(s) } catch (e: IllegalArgumentException) { fallback }
}
