package io.github.achooluv.lumolinkapp.data

import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.ServerSocket
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit.SECONDS
import kotlin.concurrent.thread

class WebDavCancellationTest {
    @Test fun cancellingDirectoryReadClosesTheHttpConnection() = runBlocking {
        ServerSocket(0).use { listener ->
            listener.soTimeout = 5_000
            val started = CompletableFuture<Unit>()
            val disconnected = CompletableFuture<Boolean>()
            val server = thread(isDaemon = true) {
                try {
                    listener.accept().use { socket ->
                        socket.soTimeout = 5_000
                        val input = socket.getInputStream().bufferedReader()
                        check(input.readLine().startsWith("PROPFIND "))
                        var length = 0
                        while (true) {
                            val line = checkNotNull(input.readLine())
                            if (line.isEmpty()) break
                            if (line.startsWith("Content-Length:", ignoreCase = true)) {
                                length = line.substringAfter(':').trim().toInt()
                            }
                        }
                        repeat(length) { check(input.read() >= 0) }
                        started.complete(Unit)
                        disconnected.complete(input.read() == -1)
                    }
                } catch (e: Exception) {
                    started.completeExceptionally(e)
                    disconnected.completeExceptionally(e)
                }
            }
            val url = "http://127.0.0.1:${listener.localPort}/"
            val request = launch(kotlinx.coroutines.Dispatchers.Default) {
                WebDav().list(DavServer("test", "Test", url, "", ""), url)
            }
            try {
                started.get(5, SECONDS)
                withTimeout(5_000) { request.cancelAndJoin() }
                assertTrue(disconnected.get(5, SECONDS))
            } finally {
                request.cancel()
                server.join(5_000)
            }
        }
    }
}
