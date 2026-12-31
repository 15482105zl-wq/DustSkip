package li.gkd.app.network

import io.ktor.client.call.body
import io.ktor.client.plugins.expectSuccess
import io.ktor.client.plugins.onDownload
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.HttpHeaders
import io.ktor.util.cio.writeChannel
import io.ktor.utils.io.copyAndClose
import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

object UpdateClient {
    suspend fun fetch(url: String): NewVersion =
        NetworkClients.client
            .get(url) {
                expectSuccess = true
                // 防 CDN 边缘缓存：带时间戳参数并声明不走缓存
                url { parameters.append("t", System.currentTimeMillis().toString()) }
                header(HttpHeaders.CacheControl, "no-cache")
            }
            .body()

    /**
     * 多个清单地址并行查。第一份成功后只再等 800ms 宽限，
     * 宽限内回来的取版本号最高的一份，然后取消还没回来的，
     * 不再等最慢的一路（旧写法一路挂到超时整次检查就挂那么久）。
     * 取舍：慢于宽限的边缘若恰好有更新的清单，这次先按已回来的
     * 判；没等齐时 partialFailure 为真，调用方不能据此报已是
     * 最新、也不能记为检查成功锁一天，下次切回前台会再查。
     * 全失败才抛最后一个错误。
     */
    /** fetchLatest 结果：partialFailure 表示有地址失败或宽限内
     *  没等齐，成功的那份不能证明已是最新。 */
    data class FetchLatestResult(
        val url: String,
        val version: NewVersion,
        val partialFailure: Boolean,
    )

    suspend fun fetchLatest(urls: List<String>): Pair<String, NewVersion> =
        fetchLatestDetailed(urls).let { it.url to it.version }

    suspend fun fetchLatestDetailed(urls: List<String>): FetchLatestResult =
        coroutineScope {
            val results = Channel<Pair<String, Any>>(urls.size)
            val jobs = urls.map { url ->
                launch {
                    try {
                        results.send(url to fetch(url))
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        results.send(url to e)
                    }
                }
            }
            try {
                val successes = mutableListOf<Pair<String, NewVersion>>()
                var lastError: Exception? = null
                var received = 0
                fun collect(result: Pair<String, Any>) {
                    received++
                    when (val value = result.second) {
                        is NewVersion -> successes += result.first to value
                        is Exception -> lastError = value
                    }
                }
                // Wait for the first success (or every failure).
                while (received < urls.size && successes.isEmpty()) {
                    collect(results.receive())
                }
                if (successes.isEmpty()) {
                    throw lastError
                        ?: IllegalStateException("no update url")
                }
                // Grace window for a newer manifest from a slower
                // edge, then take the highest version seen.
                withTimeoutOrNull(FETCH_GRACE_MILLIS) {
                    while (received < urls.size) {
                        collect(results.receive())
                    }
                }
                // 测试清单 versionCode 与正式相同、靠 testCode 分新旧，
                // 两者一起比，免得慢边缘的旧测试清单被选中。
                val best = successes.maxWith(
                    compareBy({ it.second.versionCode }, { it.second.testCode })
                )
                FetchLatestResult(
                    url = best.first,
                    version = best.second,
                    partialFailure =
                        UpdateCheckPolicy.isIncomplete(
                            received = received,
                            total = urls.size,
                            hasFailure = lastError != null,
                        ),
                )
            } finally {
                jobs.forEach { it.cancel() }
            }
        }

    suspend fun download(url: String, file: File, size: Long, progress: (Float) -> Unit) {
        NetworkClients.client
            .prepareGet(url) {
                expectSuccess = true
                onDownload { received, _ -> if (size > 0) progress(received.toFloat() / size) }
            }
            .execute { response ->
                response.bodyAsChannel().copyAndClose(file.writeChannel())
            }
        // 备用地址边缘缓存可能还是上一版包，大小对不上就当失败换下一个地址
        if (size > 0 && file.length() != size) {
            file.delete()
            throw IllegalStateException("download size mismatch")
        }
    }

    /**
     * 按顺序逐个地址下载，任一成功且完整性校验通过即返回；全失败抛最后一个错误。
     * 校验：大小（download 内）+ 安装包结构（能按 ZIP 打开且含 AndroidManifest.xml）
     * + 清单带 sha256 时再验哈希。校验不过当这个地址失败，换下一个。
     */
    suspend fun downloadAny(
        urls: List<String>,
        file: File,
        size: Long,
        sha256: String? = null,
        progress: (Float) -> Unit,
    ) {
        var lastError: Exception? = null
        for (url in urls.distinct()) {
            try {
                progress(0f)
                download(url, file, size, progress)
                verifyApk(file, sha256)
                return
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                lastError = e
                file.delete()
            }
        }
        throw lastError ?: IllegalStateException("no download url")
    }

    private fun verifyApk(file: File, sha256: String?) {
        val hasManifest =
            try {
                ZipFile(file).use { zip -> zip.getEntry("AndroidManifest.xml") != null }
            } catch (e: Exception) {
                false
            }
        if (!hasManifest) {
            file.delete()
            throw IllegalStateException("downloaded file is not a valid apk")
        }
        val expected = sha256?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        val actual = digest.digest().toHexString()
        if (actual != expected) {
            file.delete()
            throw IllegalStateException("download sha256 mismatch")
        }
    }

    private const val FETCH_GRACE_MILLIS = 800L
}
