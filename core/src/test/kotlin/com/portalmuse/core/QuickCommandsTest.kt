package com.portalmuse.core

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class QuickCommandsTest {
    private class Host(val registry: QuickRegistry = QuickRegistry()) : QuickHost {
        override fun enabled() = registry.enabled
        override fun phrases() = registry.phrases()
        override fun put(phrase: QuickPhrase) = registry.put(phrase)
        override fun remove(phrase: String) = registry.remove(phrase)
    }

    private val host = Host()
    private val commands = QuickCommands(host)

    private fun run(name: String, params: JSONObject = JSONObject()) = commands.run(name, params)!!

    @Test fun threeCommandsAreDeclared() {
        assertEquals(setOf("quick.add", "quick.list", "quick.remove"), commands.specs().keys)
        assertTrue(commands.run("quick.other", JSONObject()) == null)
    }

    @Test fun addListAndRemove() {
        val added = run(
            "quick.add",
            JSONObject().put("phrase", "au calme").put(
                "steps",
                JSONArray().put(JSONObject().put("command", "audio.volume_down").put("params", JSONObject().put("small", true)))
                    .put(JSONObject().put("command", "display.night_mode").put("params", JSONObject().put("enabled", true))),
            ),
        )
        assertTrue(added.toString(), added.getBoolean("ok"))
        val listed = run("quick.list").getJSONObject("payload")
        assertTrue(listed.getBoolean("enabled"))
        assertEquals(1, listed.getJSONArray("actions").length())
        assertEquals("au calme", listed.getJSONArray("actions").getJSONObject(0).getString("phrase"))
        assertTrue(run("quick.remove", JSONObject().put("phrase", "au calme")).getBoolean("ok"))
        assertFalse(run("quick.remove", JSONObject().put("phrase", "au calme")).getBoolean("ok"))
    }

    @Test fun refusesUnknownSteps() {
        val result = run(
            "quick.add",
            JSONObject().put("phrase", "pirate").put(
                "steps",
                JSONArray().put(JSONObject().put("command", "system.run")),
            ),
        )
        assertFalse(result.getBoolean("ok"))
        assertTrue(host.phrases().isEmpty())
    }
}
