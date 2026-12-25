package com.portalmuse.core

import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.IOException

/**
 * [FIXTURE] is not a credential. It is the value the mock server expects in the Authorization header.
 */
private const val FIXTURE = "fixture-token-value"

class HomeAssistantTest {
    private val server = MockWebServer()

    @Before fun start() {
        server.start()
    }

    @After fun stop() {
        server.shutdown()
    }

    private fun http() = HouseHttp.forTests(server.url("/"))

    private fun state(id: String, name: String?, state: String = "unknown"): JSONObject {
        val attributes = JSONObject()
        if (name != null) attributes.put("friendly_name", name)
        return JSONObject().put("entity_id", id).put("state", state).put("attributes", attributes)
    }

    @Test fun onlyAHomeAddressIsAccepted() {
        assertEquals(HomeTarget("192.168.1.40", 8123, false), HomeTarget.parse("192.168.1.40"))
        assertEquals(HomeTarget("192.168.1.40", 8123, false), HomeTarget.parse("  http://192.168.1.40:8123/ "))
        assertEquals(HomeTarget("10.1.2.3", 8123, true), HomeTarget.parse("https://10.1.2.3"))
        assertEquals(HomeTarget("172.16.0.5", 443, true), HomeTarget.parse("https://172.16.0.5:443"))
        assertEquals("http://192.168.0.2:8123", HomeTarget("192.168.0.2", 8123, false).toString())
        for (bad in listOf(
            "", "   ", "8.8.8.8", "http://1.2.3.4:8123", "http://127.0.0.1:8123", "homeassistant.local",
            "http://homeassistant.local:8123", "http://192.168.1.2/api", "http://192.168.1.2:8123/api/states",
            "http://192.168.1.2:8123?token=$FIXTURE", "http://user:secret@192.168.1.2", "192.168.1.2:0",
            "192.168.1.2:99999", "https://192.168.1.2:8123#token", "192.168.1.\n2", "ftp://192.168.1.2",
        )) assertNull(bad, HomeTarget.parse(bad))
        assertThrows(IllegalArgumentException::class.java) { HomeTarget("8.8.8.8", 8123, false) }
        assertThrows(IllegalArgumentException::class.java) { HomeTarget("192.168.1.2", 0, false) }
        // The production client cannot be aimed at a public address: the target itself is refused.
        HouseHttp(HomeTarget("192.168.1.9", 8123, false))
    }

    @Test fun theTokenShapeCannotBreakTheHeader() {
        assertTrue(HomeToken.isValid(FIXTURE))
        assertTrue(HomeToken.isValid("a".repeat(20) + "." + "b".repeat(20) + "." + "c".repeat(20)))
        for (bad in listOf("", "short", "has space inside", "$FIXTURE\nX-Evil: 1", "$FIXTURE\r\n", "Bearer $FIXTURE",
            "$FIXTURE/", "a".repeat(801))) {
            assertFalse(bad.replace("\n", "\\n").replace("\r", "\\r"), HomeToken.isValid(bad))
        }
    }

    @Test fun entityIdsOutsideTheThreeDomainsAreRejected() {
        assertTrue(HomeIds.isScene("scene.bonne_nuit"))
        assertTrue(HomeIds.isAllowed("script.je_pars"))
        assertTrue(HomeIds.isAllowed("switch.porche"))
        assertEquals(HomeKind.SWITCH, HomeIds.kind("switch.porche"))
        for (bad in listOf(
            "light.cuisine", "automation.nuit", "scene.Bad", "scene.", "script.a/b", "scene.ok;rm",
            "switch.porche/../scene.x", "scene.a b", "person.thomas", "",
        )) {
            assertFalse(bad, HomeIds.isAllowed(bad))
            assertNull(bad, HomeIds.kind(bad))
        }
        assertFalse(HomeIds.isScene("script.je_pars"))
    }

    @Test fun statesKeepOnlyScenesScriptsAndSwitches() {
        val body = JSONArray()
            .put(state("scene.nuit", "Bonne nuit"))
            .put(state("script.depart", "Je pars", "off"))
            .put(state("switch.porche", "Porche", "on"))
            .put(state("switch.cave", "Cave", "off"))
            .put(state("light.salon", "Salon", "on"))
            .put(state("automation.matin", "Matin", "on"))
            .put(state("scene.bad name", "Nope"))
            .put(state("script.sans_nom", null))
            .put(state("scene.espace", "  Ligne\ndeux  "))
            .put(JSONObject().put("entity_id", "scene.casse").put("state", "unknown"))
        server.enqueue(MockResponse().setBody(body.toString()))
        val catalog = HouseApi.states(http(), FIXTURE)
        val request = server.takeRequest()
        assertEquals("GET", request.method)
        assertEquals("/api/states", request.path)
        assertEquals("Bearer $FIXTURE", request.getHeader("Authorization"))
        assertFalse(request.requestUrl.toString().contains(FIXTURE))
        assertEquals(listOf("scene.nuit", "scene.espace", "script.depart", "switch.cave", "switch.porche"),
            catalog.entities.map { it.id })
        assertEquals("Ligne deux", catalog.entities.first { it.id == "scene.espace" }.name)
        assertEquals(true, catalog.entities.first { it.id == "switch.porche" }.on)
        assertEquals(false, catalog.entities.first { it.id == "switch.cave" }.on)
        assertNull(catalog.entities.first { it.id == "scene.nuit" }.on)
        assertFalse(catalog.truncated)
    }

    @Test fun aLongListIsCappedPerKind() {
        val body = JSONArray()
        for (index in 0 until 41) body.put(state("scene.s$index", "Scene $index"))
        server.enqueue(MockResponse().setBody(body.toString()))
        val catalog = HouseApi.states(http(), FIXTURE)
        assertEquals(40, catalog.entities.size)
        assertTrue(catalog.truncated)
        assertTrue(catalog.entities.all { it.kind == HomeKind.SCENE })
    }

    @Test fun anUnreadableOrHugeAnswerDoesNotEchoTheToken() {
        server.enqueue(MockResponse().setBody("<html>$FIXTURE</html>"))
        val broken = assertThrows(IOException::class.java) { HouseApi.states(http(), FIXTURE) }
        assertFalse(broken.message.orEmpty().contains(FIXTURE))
        server.enqueue(MockResponse().setBody("x".repeat(2 * 1024 * 1024 + 8)))
        val huge = assertThrows(IOException::class.java) { HouseApi.states(http(), FIXTURE) }
        assertFalse(huge.toString().contains(FIXTURE))
        assertFalse(huge.message.orEmpty().contains("x".repeat(20)))
    }

    @Test fun aRefusalDoesNotKeepTheAnswer() {
        server.enqueue(MockResponse().setResponseCode(401).setBody("""{"message":"$FIXTURE leaked"}"""))
        val refused = assertThrows(HomeRefused::class.java) { HouseApi.states(http(), FIXTURE) }
        assertEquals(401, refused.status)
        assertFalse(refused.message!!.contains(FIXTURE))
        assertFalse(refused.toString().contains("leaked"))
        server.enqueue(MockResponse().setResponseCode(500).setBody(FIXTURE))
        val failed = assertThrows(IOException::class.java) { HouseApi.states(http(), FIXTURE) }
        assertFalse(failed is HomeRefused)
        assertFalse(failed.toString().contains(FIXTURE))
    }

    @Test fun redirectsAreNotFollowed() {
        server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "https://example.com/api/states"))
        val error = assertThrows(IOException::class.java) { HouseApi.states(http(), FIXTURE) }
        assertFalse(error.toString().contains(FIXTURE))
        assertFalse(error.toString().contains("example.com"))
        assertEquals(1, server.requestCount)
        val seen = server.takeRequest()
        assertFalse(seen.requestUrl.toString().contains("example.com"))
    }

    @Test fun onlyTheAllowListCanBeCalled() {
        val allowed = setOf("scene.nuit", "switch.porche")
        assertThrows(IOException::class.java) {
            HouseGate.activate(http(), FIXTURE, allowed, "script.depart", null)
        }
        assertThrows(IOException::class.java) {
            HouseGate.activate(http(), FIXTURE, setOf("scene.nuit/../script.x"), "scene.nuit/../script.x", null)
        }
        assertThrows(IOException::class.java) {
            HouseGate.activate(http(), FIXTURE, allowed, "light.salon", null)
        }
        assertThrows(IOException::class.java) {
            HouseGate.activate(http(), FIXTURE, allowed, "scene.nuit", true)
        }
        assertEquals(0, server.requestCount)
        server.enqueue(MockResponse().setBody("[]"))
        HouseGate.activate(http(), FIXTURE, allowed, "scene.nuit", null)
        val scene = server.takeRequest()
        assertEquals("POST", scene.method)
        assertEquals("/api/services/scene/turn_on", scene.path)
        assertEquals("Bearer $FIXTURE", scene.getHeader("Authorization"))
        assertEquals("scene.nuit", JSONObject(scene.body.readUtf8()).getString("entity_id"))
        server.enqueue(MockResponse().setBody("[]"))
        HouseGate.activate(http(), FIXTURE, allowed, "switch.porche", false)
        val off = server.takeRequest()
        assertEquals("/api/services/switch/turn_off", off.path)
        assertEquals("switch.porche", JSONObject(off.body.readUtf8()).getString("entity_id"))
    }

    @Test fun otherServicesAreNotRequested() {
        val error = assertThrows(IOException::class.java) {
            http().call("POST", "/api/services/shell_command/run", """{"x":"$FIXTURE"}""", FIXTURE)
        }
        assertFalse(error.message.orEmpty().contains(FIXTURE))
        assertThrows(IOException::class.java) { http().call("GET", "/api/config", null, FIXTURE) }
        assertThrows(IOException::class.java) { http().call("POST", "/api/states", "{}", FIXTURE) }
        assertThrows(HomeRefused::class.java) { http().call("GET", "/api/states", null, "not a token") }
        assertEquals(0, server.requestCount)
    }

    @Test fun theAllowListHidesEverythingElse() {
        val all = listOf(
            HomeEntity("scene.nuit", "Bonne nuit", HomeKind.SCENE, null),
            HomeEntity("script.depart", "Je pars", HomeKind.SCRIPT, null),
            HomeEntity("switch.porche", "Porche", HomeKind.SWITCH, true),
        )
        assertEquals(listOf("scene.nuit"), HouseNames.visible(all, setOf("scene.nuit", "light.salon")).map { it.id })
        assertEquals(HouseMatch.Unknown, HouseNames.resolve(all.take(1), "Porche"))
        val twins = listOf(
            HomeEntity("scene.a", "Nuit", HomeKind.SCENE, null),
            HomeEntity("script.b", "Nuit", HomeKind.SCRIPT, null),
        )
        assertTrue(HouseNames.resolve(twins, "nuit") is HouseMatch.Ambiguous)
    }

    private class FakeHouse(private val entities: List<HomeEntity>) : HouseHost {
        val ran = mutableListOf<Pair<String, Boolean?>>()
        override fun list() = entities
        override fun run(entity: HomeEntity, on: Boolean?) {
            ran.add(entity.id to on)
        }
    }

    private fun commands(house: FakeHouse = FakeHouse(listOf(
        HomeEntity("scene.nuit", "Bonne nuit", HomeKind.SCENE, null),
        HomeEntity("script.depart", "Je pars", HomeKind.SCRIPT, null),
        HomeEntity("switch.porche", "Porche", HomeKind.SWITCH, false),
    ))) = house to HouseCommands(house)

    @Test fun museSeesNamesAndCannotRunAnythingElse() {
        val (house, commands) = commands()
        assertEquals(setOf("home.list", "home.run"), commands.specs().keys)
        val listed = commands.run("home.list", JSONObject())!!
        assertTrue(listed.getBoolean("ok"))
        val payload = listed.getJSONObject("payload")
        assertEquals("Bonne nuit", payload.getJSONArray("scenes").getString(0))
        assertEquals("Je pars", payload.getJSONArray("scripts").getString(0))
        assertEquals(false, payload.getJSONArray("switches").getJSONObject(0).getBoolean("on"))
        assertFalse(listed.toString().contains("scene."))
        assertFalse(listed.toString().contains("script."))
        assertFalse(listed.toString().contains("switch."))
        val ran = commands.run("home.run", JSONObject().put("name", "bonne nuit"))!!
        assertTrue(ran.getBoolean("ok"))
        assertEquals("scene", ran.getJSONObject("payload").getString("kind"))
        assertFalse(ran.toString().contains("scene."))
        assertEquals(listOf("scene.nuit" to null), house.ran)
        val script = commands.run("home.run", JSONObject().put("name", "Je pars"))!!
        assertTrue(script.getBoolean("ok"))
        val switched = commands.run("home.run", JSONObject().put("name", "Porche").put("on", true))!!
        assertTrue(switched.getBoolean("ok"))
        assertEquals(true, switched.getJSONObject("payload").getBoolean("on"))
        assertEquals(listOf("scene.nuit" to null, "script.depart" to null, "switch.porche" to true), house.ran)
        for (bad in listOf(
            JSONObject(),
            JSONObject().put("name", "Cuisine"),
            JSONObject().put("name", "scene.nuit"),
            JSONObject().put("name", "Bonne nuit").put("on", true),
            JSONObject().put("name", "Porche"),
            JSONObject().put("name", "Porche").put("on", "yes"),
        )) {
            val answer = commands.run("home.run", bad)!!
            assertFalse(answer.toString(), answer.getBoolean("ok"))
        }
        assertEquals(3, house.ran.size)
        assertNull(commands.run("lights.set", JSONObject()))
    }

    @Test fun anAmbiguousNameIsNotRun() {
        val (house, commands) = commands(FakeHouse(listOf(
            HomeEntity("scene.a", "Nuit", HomeKind.SCENE, null),
            HomeEntity("script.b", "Nuit", HomeKind.SCRIPT, null),
        )))
        val answer = commands.run("home.run", JSONObject().put("name", "Nuit"))!!
        assertFalse(answer.getBoolean("ok"))
        assertTrue(house.ran.isEmpty())
    }

    @Test fun aDownHouseIsAnErrorWithoutItsAnswer() {
        val commands = HouseCommands(object : HouseHost {
            override fun list() = throw HomeRefused(401)
            override fun run(entity: HomeEntity, on: Boolean?) = Unit
        })
        val refused = commands.run("home.list", JSONObject())!!
        assertFalse(refused.getBoolean("ok"))
        assertFalse(refused.getString("error").contains(FIXTURE))
        val down = HouseCommands(object : HouseHost {
            override fun list() = throw IOException("connection to 192.168.1.2 failed, token $FIXTURE")
            override fun run(entity: HomeEntity, on: Boolean?) = Unit
        }).run("home.list", JSONObject())!!
        assertEquals("home assistant does not answer", down.getString("error"))
        assertFalse(down.toString().contains(FIXTURE))
        assertFalse(down.toString().contains("192.168"))
    }
}
