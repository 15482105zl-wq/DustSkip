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
    fun slowRouteBeyondGraceMarksResultIncomplete() {
        // 慢网新版在宽限外：先按已回来的旧清单返回，但必须标
        // 不完整，调用方不能报已是最新并锁一天。
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/fast") { request ->
            val body = manifest(2)
            request.responseHeaders.add("Content-Type", "application/json")
            request.sendResponseHeaders(200, body.size.toLong())
            request.responseBody.use { it.write(body) }
        }
        server.createContext("/slow-newer") { request ->
            Thread.sleep(4_000)
            val body = manifest(3)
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
            val result = runBlocking {
                UpdateClient.fetchLatestDetailed(
                    listOf("$base/fast", "$base/slow-newer"),
                )
            }
            val elapsed = System.currentTimeMillis() - started
            assertEquals(2, result.version.versionCode)
            assertTrue(result.partialFailure)
            assertTrue(elapsed < 3_000, "elapsed ${elapsed}ms")
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun allRoutesFastMarksResultComplete() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/a") { request ->
            val body = manifest(2)
            request.responseHeaders.add("Content-Type", "application/json")
            request.sendResponseHeaders(200, body.size.toLong())
            request.responseBody.use { it.write(body) }
        }
        server.createContext("/b") { request ->
            val body = manifest(3)
            request.responseHeaders.add("Content-Type", "application/json")
            request.sendResponseHeaders(200, body.size.toLong())
            request.responseBody.use { it.write(body) }
        }
        server.executor = java.util.concurrent.Executors.newCachedThreadPool()
        server.start()
        try {
            val base = "http://127.0.0.1:${server.address.port}"
            val result = runBlocking {
                UpdateClient.fetchLatestDetailed(listOf("$base/a", "$base/b"))
            }
            assertEquals(3, result.version.versionCode)
            assertEquals(false, result.partialFailure)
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

    @Test
    fun parseReleaseApkAssetsIgnoresFieldOrder() {
        // 字段顺序打乱、多余字段、digest 在前 size 在后，
        // JSON 解析都不受影响；非 apk 资产过滤。
        val text = """
            {"tag_name":"v1","assets":[
              {"browser_download_url":"https://x/app-arm64.apk",
               "digest":"sha256:ABCDEF0123","name":"app-arm64.apk",
               "size":12345,"extra":{"nested":true}},
              {"size":999,"name":"notes.txt",
               "browser_download_url":"https://x/notes.txt"},
              {"name":"app.apk","size":777,
               "browser_download_url":"https://x/app.apk"}
            ]}
        """.trimIndent()
        val assets = AppLinks.parseReleaseApkAssets(text)
        assertEquals(2, assets.size)
        assertEquals("https://x/app-arm64.apk", assets[0].url)
        assertEquals(12345L, assets[0].size)
        assertEquals("abcdef0123", assets[0].sha256)
        // 版本号取 tag_name 去 v 前缀，弹窗标题要显示。
        assertEquals("1", assets[0].version)
        assertEquals(777L, assets[1].size)
        assertEquals(null, assets[1].sha256)
        // 坏 JSON/无 assets 返回空，不抛。
        assertEquals(emptyList(), AppLinks.parseReleaseApkAssets("nope"))
        assertEquals(emptyList(), AppLinks.parseReleaseApkAssets("{}"))
    }

    @Test
    fun openSourceDownloadUrlsMirrorFirst() {
        // DustGo/DustSpeak 国内镜像（jsDelivr 三域名）排前面，
        // GitHub 直链最后兜底；DustOra 无单文件镜像只走直链。
        val asset = AppLinks.ApkAsset("https://github.com/x/app.apk", 1)
        val go = AppLinks.openSourceDownloadUrls(
            "https://github.com/15482105zl-wq/DustGo", asset,
        )
        assertEquals(4, go.size)
        assertTrue(go.first().contains("jsdelivr.net"))
        assertTrue(go.first().endsWith("@mirror/dustgo.apk"))
        assertEquals("https://github.com/x/app.apk", go.last())
        val speak = AppLinks.openSourceDownloadUrls(
            "https://github.com/15482105zl-wq/DustSpeak", asset,
        )
        assertTrue(speak.first().endsWith("@mirror/dustspeak.apk"))
        assertEquals(
            listOf("https://github.com/x/app.apk"),
            AppLinks.openSourceDownloadUrls(
                "https://github.com/15482105zl-wq/DustOra", asset,
            ),
        )
    }

    @Test
    fun cleanupOpenSourceApkCacheOnlyDeletesOwnApks() {
        val dir = java.nio.file.Files.createTempDirectory("oscache")
            .toFile()
        try {
            java.io.File(dir, "opensource-DustGo-1.apk").writeText("a")
            java.io.File(dir, "opensource-DustOra-2.apk").writeText("b")
            java.io.File(dir, "keep.apk").writeText("c")
            java.io.File(dir, "opensource-note.txt").writeText("d")
            assertEquals(2, AppLinks.cleanupOpenSourceApkCache(dir))
            assertTrue(java.io.File(dir, "keep.apk").exists())
            assertTrue(java.io.File(dir, "opensource-note.txt").exists())
            assertEquals(0, AppLinks.cleanupOpenSourceApkCache(dir))
            // 弹窗打开后新建的下载文件不能被同一次清理删掉。
            val fresh = java.io.File(dir, "opensource-DustGo-new.apk")
            fresh.writeText("n")
            val openedAt = fresh.lastModified()
            assertEquals(
                0,
                AppLinks.cleanupOpenSourceApkCache(
                    dir,
                    beforeMillis = openedAt,
                ),
            )
            assertTrue(fresh.exists())
            assertEquals(
                1,
                AppLinks.cleanupOpenSourceApkCache(
                    dir,
                    beforeMillis = openedAt + 1,
                ),
            )
        } finally {
            dir.deleteRecursively()
        }
    }
}
