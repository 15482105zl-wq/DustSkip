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
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay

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
     * 取舍：慢于宽限的边缘若恰好有更新的清单，这次可能先按旧清单判，
     * 下次检查或手动再查能拿到；全失败才抛最后一个错误。
     */
    suspend fun fetchLatest(urls: List<String>): Pair<String, NewVersion> = coroutineScope {
        val deferreds =
            urls.map { url ->
                async {
                    try {
                        url to fetch(url) as Any
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        url to e as Any
                    }
                }
            }
        var firstSuccessAt = 0L
        try {
            while (true) {
                val done = deferreds.filter { it.isCompleted }
                val successes =
                    done.mapNotNull { deferred ->
                        val (url, result) = deferred.await()
                        (result as? NewVersion)?.let { url to it }
                    }
                if (successes.isNotEmpty()) {
                    if (firstSuccessAt == 0L) firstSuccessAt = System.currentTimeMillis()
                    val graceOver =
                        System.currentTimeMillis() - firstSuccessAt >= FETCH_GRACE_MILLIS
                    if (done.size == deferreds.size || graceOver) {
                        return@coroutineScope successes.maxBy { it.second.versionCode }
                    }
                } else if (done.size == deferreds.size) {
                    val errors = done.map { it.await().second }
                    throw errors.last() as Exception
                }
                delay(50)
            }
            @Suppress("UNREACHABLE_CODE") throw IllegalStateException("unreachable")
        } finally {
            deferreds.forEach { it.cancel() }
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
