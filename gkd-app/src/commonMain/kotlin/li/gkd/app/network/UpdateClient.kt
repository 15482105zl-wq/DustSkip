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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope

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

    /** 多个清单地址并行查，取版本号最高的一份；全失败才抛最后一个错误。 */
    suspend fun fetchLatest(urls: List<String>): Pair<String, NewVersion> = coroutineScope {
        val results =
            urls
                .map { url ->
                    async {
                        try {
                            url to fetch(url)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            url to e
                        }
                    }
                }
                .map { it.await() }
        val successes = results.mapNotNull { (url, result) ->
            (result as? NewVersion)?.let { url to it }
        }
        if (successes.isNotEmpty()) {
            successes.maxBy { it.second.versionCode }
        } else {
            throw results.last().second as Exception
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

    /** 按顺序逐个地址下载，任一成功即返回；全失败抛最后一个错误。 */
    suspend fun downloadAny(
        urls: List<String>,
        file: File,
        size: Long,
        progress: (Float) -> Unit,
    ) {
        var lastError: Exception? = null
        for (url in urls.distinct()) {
            try {
                progress(0f)
                download(url, file, size, progress)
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
}
