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
            AppLinks.pickApkAsset(
                urls, "DustOra", listOf("arm64-v8a", "armeabi-v7a"),
            ),
        )
        assertEquals(
            null,
            AppLinks.pickApkAsset(
                emptyList(), "DustOra", listOf("arm64-v8a"),
            ),
        )
        // x86_64 机：x86_64 包优先于 x86 包，不看返回顺序。
        val x86Urls = listOf(
            "https://x/app-x86.apk",
            "https://x/app.apk",
            "https://x/app-x86_64.apk",
            "https://x/app-arm64-v8a.apk",
        )
        assertEquals(
            "https://x/app-x86_64.apk",
            AppLinks.pickApkAsset(x86Urls, "app", listOf("x86_64", "x86")),
        )
        // arm32 机：armeabi 包优先于无标记包，arm64 包不兼容排除。
        val armUrls = listOf(
            "https://x/app.apk",
            "https://x/app-arm64-v8a.apk",
            "https://x/app-armeabi-v7a.apk",
        )
        assertEquals(
            "https://x/app-armeabi-v7a.apk",
            AppLinks.pickApkAsset(armUrls, "app", listOf("armeabi-v7a")),
        )
        // 64 位-only 机（架构表只有 arm64-v8a）：32 位包装不上，
        // 不能压过通用包；只有 32 位包时返回 null。
        assertEquals(
            "https://x/app-universal.apk",
            AppLinks.pickApkAsset(
                listOf(
                    "https://x/app-armeabi-v7a.apk",
                    "https://x/app-universal.apk",
                ),
                "app", listOf("arm64-v8a"),
            ),
        )
        assertEquals(
            null,
            AppLinks.pickApkAsset(
                listOf("https://x/app-armeabi-v7a.apk"),
                "app", listOf("arm64-v8a"),
            ),
        )
        // 只有不兼容架构包时返回 null，不硬下装不上的包。
        assertEquals(
            null,
            AppLinks.pickApkAsset(
                listOf("https://x/app-arm64-v8a.apk"),
                "app", listOf("x86_64", "x86"),
            ),
        )
    }
}
