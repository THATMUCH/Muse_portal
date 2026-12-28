package com.portalmuse.core

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProactiveCommandsTest {
    private class Host : ProactiveHost {
        var available = true
        var blocked: ProactiveBlock? = null
        var announced: Pair<ByteArray?, String?>? = null
        var called: Triple<String, ByteArray?, String?>? = null
        var answer = ProactiveAnswer.ACCEPTED
        var play = true
        val files = mutableMapOf("workspace/hello.mp3" to byteArrayOf(1, 2, 3))
        val speeches = mutableMapOf("m1" to byteArrayOf(4, 5))
        override fun isAvailable() = available
        override fun block() = blocked
        override fun loadMp3(path: String) = files[path]
        override fun loadSpeech(messageId: String) = speeches[messageId]
        override fun announce(mp3: ByteArray?, text: String?) = play.also { announced = mp3 to text }
        override fun call(topic: String, mp3: ByteArray?, text: String?) = answer.also { called = Triple(topic, mp3, text) }
    }

    private val host = Host()
    private val commands = ProactiveCommands(host)
    private fun run(name: String, params: JSONObject = JSONObject()) = commands.run(name, params)!!
    private fun payload(name: String, params: JSONObject): JSONObject {
        val result = run(name, params)
        assertTrue(result.toString(), result.getBoolean("ok"))
        return result.getJSONObject("payload")
    }

    @Test fun twoCommandsAreDeclared() {
        assertEquals(setOf("sound.speak", "muse.call"), commands.specs().keys)
        assertTrue(commands.specs().getValue("muse.call").getInt("timeout_ms") > 60_000)
        assertNull(commands.run("sound.play", JSONObject()))
    }

    @Test fun speakPlaysTextOrAnMp3WithoutAConversation() {
        payload("sound.speak", JSONObject().put("text", "C'est prêt."))
        assertEquals("C'est prêt.", host.announced!!.second)
        payload("sound.speak", JSONObject().put("path", "workspace/hello.mp3"))
        assertTrue(host.announced!!.first!!.contentEquals(byteArrayOf(1, 2, 3)))
        payload("sound.speak", JSONObject().put("message_id", "m1"))
        assertTrue(host.announced!!.first!!.contentEquals(byteArrayOf(4, 5)))
        assertFalse(run("sound.speak").getBoolean("ok"))
        assertFalse(run("sound.speak", JSONObject().put("path", "../secret.mp3")).getBoolean("ok"))
    }

    @Test fun callReturnsTheOwnerAnswer() {
        val accepted = payload("muse.call", JSONObject().put("topic", "Vidéo prête").put("text", "On regarde ?"))
        assertEquals("accepted", accepted.getString("answer"))
        assertEquals("Vidéo prête", host.called!!.first)
        host.answer = ProactiveAnswer.DECLINED
        assertEquals("declined", payload("muse.call", JSONObject().put("topic", "Rappel").put("path", "workspace/hello.mp3")).getString("answer"))
        host.answer = ProactiveAnswer.NO_ANSWER
        assertEquals("no_answer", payload("muse.call", JSONObject().put("topic", "Rappel").put("text", "Tu es là ?")).getString("answer"))
        assertFalse(run("muse.call", JSONObject().put("text", "hello")).getBoolean("ok"))
    }

    @Test fun nightOffAndBusyAreRefused() {
        host.blocked = ProactiveBlock.OFF
        assertTrue("turned off" in run("sound.speak", JSONObject().put("text", "x")).getString("error"))
        host.blocked = ProactiveBlock.NIGHT
        assertTrue("night" in run("muse.call", JSONObject().put("topic", "t").put("text", "x")).getString("error"))
        host.blocked = ProactiveBlock.DND
        assertTrue("disturb" in run("sound.speak", JSONObject().put("text", "x")).getString("error"))
        host.blocked = ProactiveBlock.BUSY
        assertTrue("already" in run("sound.speak", JSONObject().put("text", "x")).getString("error"))
        host.blocked = null
        host.available = false
        assertFalse(run("sound.speak", JSONObject().put("text", "x")).getBoolean("ok"))
    }

    @Test fun pathsAndPayloadsAreChecked() {
        assertEquals("workspace/a.mp3", ProactiveAudio.path("/workspace/a.mp3"))
        assertNull(ProactiveAudio.path("../a.mp3"))
        assertNull(ProactiveAudio.path("a b.mp3"))
        assertTrue(ProactiveAudio.decode("AQID")!!.contentEquals(byteArrayOf(1, 2, 3)))
        assertNull(ProactiveAudio.decode("@@@"))
        payload("sound.speak", JSONObject().put("audio_base64", "AQID"))
        assertTrue(host.announced!!.first!!.contentEquals(byteArrayOf(1, 2, 3)))
    }
}
