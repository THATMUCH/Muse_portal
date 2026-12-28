package com.portalmuse.core

import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class VmFilesTest {
    private val executor = Executors.newCachedThreadPool()
    private var session: LinkSession? = null

    @After fun stop() {
        session?.stop()
        executor.shutdownNow()
    }

    @Test fun onlySafeRelativePathsAreAccepted() {
        assertEquals("workspace/room.mp4", VmFiles.clean("workspace/room.mp4"))
        assertEquals("workspace/room.mp4", VmFiles.clean("/workspace/room.mp4"))
        assertNull(VmFiles.clean("../secret.mp4"))
        assertNull(VmFiles.clean("workspace/../x.mp4"))
        assertNull(VmFiles.clean("workspace/room file.mp4"))
        assertNull(VmFiles.clean(""))
        assertEquals("/fs/raw/workspace/room.mp4", VmFiles.requestPath("workspace/room.mp4"))
    }

    @Test fun filesAreReadFromTheDaemonInRanges() {
        val file = ByteArray(35_000) { (it % 249).toByte() }
        val vm = fileVm(file)
        val client = connect(vm)
        val out = ByteArrayOutputStream()
        assertTrue(client.download("workspace/room.mp4", 1_000_000, out))
        assertArrayEquals(file, out.toByteArray())
        val call = vm.calls.first()
        assertEquals(ServiceType.DAEMON, call.service)
        assertEquals("/fs/raw/workspace/room.mp4", call.path)
        assertEquals(
            listOf("bytes=0-9999", "bytes=10000-19999", "bytes=20000-29999", "bytes=30000-34999"),
            vm.calls.map { it.headers.getValue("Range") },
        )
    }

    @Test fun refusedPathsAreNotRequested() {
        val vm = fileVm(ByteArray(10))
        val out = ByteArrayOutputStream()
        assertFalse(connect(vm).download("../x.mp4", 1000, out))
        assertTrue(vm.calls.isEmpty())
    }

    private fun fileVm(file: ByteArray) = FakeVm(
        onRequest = { call ->
            val (from, to) = Regex("bytes=(\\d+)-(\\d+)").find(call.headers.getValue("Range"))!!.destructured
            val start = from.toInt()
            if (start >= file.size) {
                sendFrame(ServiceFrame.Response(call.streamId, 416, endBody = true))
            } else {
                val end = minOf(to.toInt() + 1, file.size)
                val headers = listOf("content-range" to "bytes $start-${end - 1}/${file.size}")
                sendFrame(ServiceFrame.Response(call.streamId, 206, file.copyOfRange(start, end), true, headers))
            }
        },
        onMessage = { send(JSONObject().put("id", it.getString("id")).put("ok", true)) },
    )

    private fun connect(vm: FakeVm): VmFileClient {
        val registered = CountDownLatch(1)
        val link = LinkSession(
            vm, DeviceDescription("homelink-abcdef", "p", "1", "m", "M"), DeviceCommands({ JSONObject() }, "x"),
            executor, onRegistered = { registered.countDown() },
        )
        session = link
        executor.execute { link.run() }
        assertTrue(registered.await(5, TimeUnit.SECONDS))
        return VmFileClient(link, chunkBytes = 10_000, timeoutMillis = 2_000)
    }
}
