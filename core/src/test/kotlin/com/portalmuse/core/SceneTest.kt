package com.portalmuse.core

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class SceneTest {
    private class Host : SceneHost {
        var on = true
        var quality = SceneQuality.FULL
        var day = false
        var night = false
        val clips = linkedSetOf<String>()
        val loaded = mutableListOf<String>()
        var playing: String? = null
        var broken = false

        override fun enabled() = on
        override fun quality() = quality
        override fun catalog() = SceneCatalog(day, night, clips.toSet())
        override fun loadVideo(path: String): Any? {
            loaded.add(path)
            return path.takeUnless { broken || "missing" in path }
        }
        override fun saveScene(video: Any, night: Boolean): SceneSave? {
            if (video == "bad") return null
            if (night) this.night = true else day = true
            return SceneSave(quality.width, quality.height, 12)
        }
        override fun clearScene(which: String) {
            if (which != "night") day = false
            if (which != "day") night = false
        }
        override fun saveAction(name: String, video: Any): SceneSave? {
            if (video == "bad") return null
            clips.add(name)
            return SceneSave(quality.width, quality.height, 8)
        }
        override fun removeAction(name: String) = clips.remove(name)
        override fun playAction(name: String): Double? {
            if (!on) return null
            playing = name
            return 2.5
        }
    }

    private val host = Host()
    private var minute = 10 * 60
    private val commands = SceneCommands(host) { minute }
    private fun run(name: String, params: JSONObject = JSONObject()) = commands.run(name, params)!!
    private fun payload(name: String, params: JSONObject = JSONObject()): JSONObject {
        val result = run(name, params)
        assertTrue(result.toString(), result.getBoolean("ok"))
        return result.getJSONObject("payload")
    }

    @Test fun sevenCommandsAreDeclared() {
        assertEquals(
            setOf(
                "scene.brief", "display.set_scene", "display.clear_scene", "scene.add_action",
                "scene.action", "scene.list", "scene.remove_action",
            ),
            commands.specs().keys,
        )
        assertTrue(commands.specs().getValue("display.set_scene").getInt("timeout_ms") >= 180_000)
        assertNull(commands.run("display.close", JSONObject()))
    }

    @Test fun briefReportsPortalGeometryAndQuality() {
        val full = payload("scene.brief")
        assertEquals(1280, full.getInt("width"))
        assertEquals(800, full.getInt("height"))
        assertEquals("full", full.getString("quality"))
        assertEquals(1280, full.getInt("generate_width"))
        val brief = full.getString("brief")
        assertTrue(brief, "1280x800" in brief)
        assertTrue(brief, "18:00" in brief)
        host.quality = SceneQuality.HALF
        val half = payload("scene.brief")
        assertEquals("half", half.getString("quality"))
        assertEquals(640, half.getInt("generate_width"))
        assertEquals(400, half.getInt("generate_height"))
        assertTrue(half.getString("brief"), "640x400" in half.getString("brief"))
        assertTrue(half.getString("brief"), "half size" in half.getString("brief"))
    }

    @Test fun briefStaysEnglishOnAFrenchDevice() {
        val before = Locale.getDefault()
        try {
            Locale.setDefault(Locale.FRANCE)
            val brief = payload("scene.brief").getString("brief")
            assertTrue(brief, "Portal 10 inch" in brief)
            assertFalse(brief, "pouces" in brief)
        } finally {
            Locale.setDefault(before)
        }
    }

    @Test fun nightRunsFromSixInTheEveningToSixInTheMorning() {
        assertTrue(SceneClock.isNight(18 * 60))
        assertTrue(SceneClock.isNight(5 * 60 + 59))
        assertFalse(SceneClock.isNight(6 * 60))
        assertFalse(SceneClock.isNight(17 * 60 + 59))
    }

    @Test fun nightClipWinsWhenPresentOtherwiseDay() {
        val files = setOf("wave", "wave-night", "bow")
        assertEquals("wave", SceneLogic.pickClip(files, "wave", night = false))
        assertEquals("wave-night", SceneLogic.pickClip(files, "wave", night = true))
        assertEquals("bow", SceneLogic.pickClip(files, "bow", night = true))
        assertNull(SceneLogic.pickClip(files, "jump", night = false))
    }

    @Test fun olderStateNamesAreRenamed() {
        assertEquals("connect", SceneLogic.clipName("connecting"))
        assertEquals("listen-night", SceneLogic.clipName("listening-night"))
        assertEquals("think", SceneLogic.clipName("working"))
        assertEquals("speak", SceneLogic.clipName("Speaking"))
        assertNull(SceneLogic.clipName("Bad Name"))
        assertNull(SceneLogic.clipName("../x"))
    }

    @Test fun resolvePrefersStateLoopThenIdleScene() {
        val catalog = SceneCatalog(day = true, night = true, clips = setOf("listen", "listen-night", "sleep"))
        assertEquals("clip:listen", SceneLogic.resolve(catalog, SceneState.LISTEN, night = false))
        assertEquals("clip:listen-night", SceneLogic.resolve(catalog, SceneState.LISTEN, night = true))
        assertEquals("clip:sleep", SceneLogic.resolve(catalog, SceneState.SLEEP, night = false))
        assertEquals("scene:day", SceneLogic.resolve(catalog, SceneState.IDLE, night = false))
        assertEquals("scene:night", SceneLogic.resolve(catalog, SceneState.IDLE, night = true))
        assertEquals("scene:day", SceneLogic.resolve(SceneCatalog(day = true), SceneState.THINK, night = true))
        assertNull(SceneLogic.resolve(SceneCatalog(), SceneState.IDLE, night = false))
    }

    @Test fun sceneAndNightSceneAreSavedFromVmPaths() {
        val day = payload("display.set_scene", JSONObject().put("path", "workspace/room.mp4"))
        assertEquals("day", day.getString("saved"))
        assertTrue(day.getBoolean("shown_now"))
        minute = 20 * 60
        val night = payload(
            "display.set_scene",
            JSONObject().put("path", "workspace/room-night.mp4").put("time", "night"),
        )
        assertEquals("night", night.getString("saved"))
        assertTrue(night.getBoolean("shown_now"))
        val listed = payload("scene.list")
        assertTrue(listed.getBoolean("day") && listed.getBoolean("night"))
        assertEquals("night", listed.getString("now"))
        payload("display.clear_scene", JSONObject().put("time", "night"))
        assertTrue(host.day && !host.night)
        payload("display.clear_scene")
        assertFalse(host.catalog().configured)
    }

    @Test fun actionsAreSavedListedPlayedAndRemoved() {
        payload("scene.add_action", JSONObject().put("name", "listening").put("path", "workspace/listen.mp4"))
        payload("scene.add_action", JSONObject().put("name", "wave").put("path", "workspace/wave.mp4"))
        val listed = payload("scene.list").getJSONArray("actions")
        assertEquals("listen", listed.getString(0))
        assertEquals("wave", listed.getString(1))
        val loop = run("scene.action", JSONObject().put("name", "listen"))
        assertFalse(loop.getBoolean("ok"))
        val played = payload("scene.action", JSONObject().put("name", "wave"))
        assertEquals("wave", played.getString("playing"))
        assertEquals("once", played.getString("plays"))
        assertEquals(2.5, played.getDouble("seconds"), 0.0)
        assertTrue(payload("scene.remove_action", JSONObject().put("name", "wave")).getBoolean("removed"))
        assertFalse(run("scene.action", JSONObject().put("name", "wave")).getBoolean("ok"))
    }

    @Test fun badPathsAndTimesAreRefused() {
        assertFalse(run("display.set_scene", JSONObject().put("path", "../secret.mp4")).getBoolean("ok"))
        assertFalse(run("display.set_scene", JSONObject().put("path", "workspace/room.mp4").put("time", "dusk")).getBoolean("ok"))
        host.broken = true
        assertFalse(run("display.set_scene", JSONObject().put("path", "workspace/room.mp4")).getBoolean("ok"))
        host.broken = false
        host.day = true
        host.on = false
        payload("scene.add_action", JSONObject().put("name", "wave").put("path", "workspace/wave.mp4"))
        assertFalse(run("scene.action", JSONObject().put("name", "wave")).getBoolean("ok"))
    }

    @Test fun acceptedSizesFollowThePortalPanel() {
        assertTrue(SceneLogic.sizeOk(1280, 800, SceneQuality.FULL))
        assertTrue(SceneLogic.sizeOk(640, 400, SceneQuality.HALF))
        assertTrue(SceneLogic.sizeOk(1280, 800, SceneQuality.HALF))
        assertFalse(SceneLogic.sizeOk(1440, 480, SceneQuality.FULL))
        assertFalse(SceneLogic.sizeOk(0, 800, SceneQuality.FULL))
    }
}
