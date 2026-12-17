package com.hsm.beardylog.data

import com.hsm.beardylog.data.GitHubUpdateChecker.Companion.isNewerVersion
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.ServerSocket
import kotlin.concurrent.thread

class GitHubUpdateCheckerTest {
    @Test
    fun numericParts() {
        assertTrue(isNewerVersion("2.0.2", "2.0.1"))
        assertTrue(isNewerVersion("2.1", "2.0.9"))
        assertFalse(isNewerVersion("2.0.1", "2.0.1"))
        assertFalse(isNewerVersion("2.0.0", "2.0.1"))
    }

    @Test
    fun stableBeatsBetaOfSameVersion() {
        assertTrue(isNewerVersion("2.0.1", "2.0.1-b3"))
        assertFalse(isNewerVersion("2.0.1-b3", "2.0.1"))
    }

    @Test
    fun betaNumbers() {
        assertTrue(isNewerVersion("2.0.1-b2", "2.0.1-b1"))
        assertTrue(isNewerVersion("2.0.1-b10", "2.0.1-b9"))
        assertFalse(isNewerVersion("2.0.1-b1", "2.0.1-b1"))
        assertTrue(isNewerVersion("2.0.2-b1", "2.0.1"))
    }

    /** 1KB씩 천천히 보내는 로컬 HTTP 서버. [bytes]를 다 보내면 연결을 닫는다. */
    private fun trickleServer(bytes: Int): ServerSocket {
        val server = ServerSocket(0)
        thread(isDaemon = true) {
            runCatching {
                server.accept().use { socket ->
                    val out = socket.getOutputStream()
                    out.write("HTTP/1.1 200 OK\r\nContent-Length: $bytes\r\nConnection: close\r\n\r\n".toByteArray())
                    var sent = 0
                    while (sent < bytes) {
                        val chunk = minOf(1024, bytes - sent)
                        out.write(ByteArray(chunk))
                        out.flush()
                        sent += chunk
                        Thread.sleep(50)
                    }
                }
            }
        }
        return server
    }

    private fun tempDir() = File(System.getProperty("java.io.tmpdir"), "update-test-${System.nanoTime()}").apply { mkdirs() }

    @Test
    fun completedDownloadLeavesOnlyTarget() = runBlocking {
        val server = trickleServer(4096)
        val dir = tempDir()
        val target = File(dir, "update.apk")
        GitHubUpdateChecker().downloadApk("http://127.0.0.1:${server.localPort}/a.apk", target) { _, _ -> }
        assertTrue(target.exists() && target.length() == 4096L)
        assertTrue(dir.listFiles()!!.none { it.name.endsWith(".part") })
        server.close()
        dir.deleteRecursively()
        Unit
    }

    /** 받는 도중 취소하면 금방 끝나고, 설치 대상(update.apk)도 조각(.part)도 남기지 않는다. */
    @Test
    fun cancelLeavesNoFiles() = runBlocking {
        val server = trickleServer(1_000_000)
        val dir = tempDir()
        val target = File(dir, "update.apk")
        var received = 0L
        val job = launch(Dispatchers.IO) {
            GitHubUpdateChecker().downloadApk("http://127.0.0.1:${server.localPort}/a.apk", target) { r, _ -> received = r }
        }
        withTimeout(5_000) { while (received < 2048) delay(20) }
        job.cancel()
        withTimeout(2_000) { job.join() }
        assertFalse(target.exists())
        assertTrue(dir.listFiles()!!.none { it.name.endsWith(".part") })
        server.close()
        dir.deleteRecursively()
        Unit
    }
}
