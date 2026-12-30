package li.gkd.app.network

import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.junit.Test

/**
 * fetchLatest grace behavior against a local server: the first
 * success starts an 800ms grace window, a newer manifest inside
 * the window wins, a slower one does not hold the check up, and
 * all-failure throws.
 */
class UpdateClientFetchLatestTest {

    private fun manifest(code: Int): ByteArray =
        """{"versionCode":$code,"versionName":"$code","downloadUrl":"gkd.apk","fileSize":1}"""
            .toByteArray()

    @Test
    fun graceWindowTakesNewerAndDoesNotWaitForSlowest() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/fast") { request ->
            val body = manifest(2)
            request.responseHeaders.add("Content-Type", "application/json")
            request.sendResponseHeaders(200, body.size.toLong())
            request.responseBody.use { it.write(body) }
        }
        server.createContext("/newer") { request ->
            Thread.sleep(250)
            val body = manifest(3)
            request.responseHeaders.add("Content-Type", "application/json")
            request.sendResponseHeaders(200, body.size.toLong())
            request.responseBody.use { it.write(body) }
        }
        server.createContext("/slowest") { request ->
            Thread.sleep(4_000)
            val body = manifest(4)
            request.responseHeaders.add("Content-Type", "application/json")
            runCatching {
                request.sendResponseHeaders(200, body.size.toLong())
                request.responseBody.use { it.write(body) }
            }
        }
        server.executor = java.util.concurrent.Executors.newCachedThreadPool()
        server.start()
        try {
            val base = "http://127.0.0.1:${server.address.port}"
            val started = System.currentTimeMillis()
            val (url, version) = runBlocking {
                UpdateClient.fetchLatest(
                    listOf("$base/fast", "$base/newer", "$base/slowest"),
                )
            }
            val elapsed = System.currentTimeMillis() - started
            // The newer manifest inside the grace window wins;
            // the slowest edge (4s) is not waited for.
            assertEquals(3, version.versionCode)
            assertEquals("$base/newer", url)
            assertTrue(elapsed < 3_000, "elapsed ${elapsed}ms")
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun allFailureThrows() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/error") { request ->
            val body = "nope".toByteArray()
            request.sendResponseHeaders(503, body.size.toLong())
            request.responseBody.use { it.write(body) }
        }
        server.start()
        try {
            val base = "http://127.0.0.1:${server.address.port}"
            assertFailsWith<Exception> {
                runBlocking {
                    UpdateClient.fetchLatest(
                        listOf("$base/error", "$base/error"),
                    )
                }
            }
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun pickApkAssetSkipsDebugAndPrefersRepoArm64() {
        // 开源弹窗下载挑包：不取第一个，debug/未签名排除，
        // 优先带仓库名的 arm64 正式包。
        val urls = listOf(
            "https://x/app-x86_64.apk",
            "https://x/dustora-debug.apk",
            "https://x/dustora-arm64-v8a.apk",
            "https://x/other.apk",
        )
        assertEquals(
            "https://x/dustora-arm64-v8a.apk",
            AppLinks.pickApkAsset(urls, "DustOra", "aarch64"),
        )
        assertEquals(null, AppLinks.pickApkAsset(emptyList(), "DustOra", "aarch64"))
    }
}
