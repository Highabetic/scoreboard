package dev.conor.scoreboard

import org.json.JSONObject

object Fixtures {
    fun json(name: String): JSONObject {
        val stream = Fixtures::class.java.classLoader!!.getResourceAsStream(name)
            ?: error("missing test file $name")
        return JSONObject(stream.bufferedReader().use { it.readText() })
    }
}
