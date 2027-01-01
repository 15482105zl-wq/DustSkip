package li.gkd.app.network

import io.ktor.client.request.get
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import io.ktor.client.statement.bodyAsText
import io.ktor.http.isSuccess

object AppLinks {
    const val Home = "https://gkd.li"
    const val OfficialSite = "https://dustan.lovable.app"
    // 问题反馈：设置页直跳互助专区。
    const val Feedback = "https://dustan.lovable.app/vip?forum=1"
    const val Repository = "https://github.com/15482105zl-wq/DustSkip"
    // 我们的开源应用（设置页弹窗）：下载走各仓库 Releases。
    const val DustOraRepository = "https://github.com/15482105zl-wq/DustOra"
    const val DustGoRepository = "https://github.com/15482105zl-wq/DustGo"
    const val DustSpeakRepository = "https://github.com/15482105zl-wq/DustSpeak"
    const val Issues = "https://github.com/15482105zl-wq/DustSkip/issues"
    const val Github = "https://github.com"
    const val PrivilegeRepository = "$Github/priv-kit/priv-kit"
    const val WebView2Download = "https://developer.microsoft.com/microsoft-edge/webview2/"
    const val StableUpdate = "https://cdn.jsdelivr.net/gh/15482105zl-wq/DustSkip@main/update/index.json"

    // 更新清单多地址：各 CDN 边缘缓存刷新有先后，全部查一遍取版本号最高的，
    // 免得某一台边缘还是旧清单就查不出新版
    val StableUpdateUrls =
        listOf(
            StableUpdate,
            "https://fastly.jsdelivr.net/gh/15482105zl-wq/DustSkip@main/update/index.json",
            "https://gcore.jsdelivr.net/gh/15482105zl-wq/DustSkip@main/update/index.json",
            "https://cdn.jsdelivr.net/gh/15482105zl-wq/gkd@main/update/index.json",
        )
    // 测试清单：只有测试构建（versionName 带 -testN）才读，
    // 正式版构建绝不读。清单与测试包都在 island 分支，
    // 不进正式 index、不发 Release。
    val TestUpdateUrls =
        listOf(
            "https://cdn.jsdelivr.net/gh/15482105zl-wq/DustSkip@island/update/test-index.json",
            "https://fastly.jsdelivr.net/gh/15482105zl-wq/DustSkip@island/update/test-index.json",
            "https://gcore.jsdelivr.net/gh/15482105zl-wq/DustSkip@island/update/test-index.json",
            "https://raw.githubusercontent.com/15482105zl-wq/DustSkip/island/update/test-index.json",
        )

    const val DocConfig = "https://registry.npmmirror.com/@gkd-kit/docs/latest/files/_config.json"
    const val ErudaScript = "https://registry.npmmirror.com/eruda/latest/files"
    const val ServerScript =
        "https://registry.npmmirror.com/@gkd-kit/config/latest/files/dist/server.js"
    const val PlayStore = "https://play.google.com/store/apps/details?id=li.songe.gkd"
    const val SnapshotHelp = "https://gkd.li?r=15"

    /**
     * jsDelivr 同一路径的三个镜像域名依次排好：清单给的地址排第一，
     * 其余两个同路径补上，下载失败逐个换。非 jsDelivr 地址原样返回。
     */
    fun jsDelivrVariants(url: String): List<String> {
        val hosts = listOf("cdn.jsdelivr.net", "fastly.jsdelivr.net", "gcore.jsdelivr.net")
        val host = hosts.firstOrNull { url.startsWith("https://$it/") } ?: return listOf(url)
        val path = url.removePrefix("https://$host")
        return (listOf(host) + hosts.filter { it != host }).map { "https://$it$path" }
    }

    /**
     * 开源弹窗下载直连：查仓库最新 Release 的 APK 直链，
     * 不跳发布页。查不到返回 null。
     */
    /** 最新 Release 的安装包直链、大小与版本号（大小供下载进度/校验）。 */
    data class ApkAsset(
        val url: String,
        val size: Long,
        val sha256: String? = null,
        val version: String = "",
    )

    /**
     * 开源弹窗国内镜像地址：DustGo、DustSpeak 的 mirror 分支
     * 挂着最新正式包单文件，走 jsDelivr 国内边缘优先下；
     * 镜像落后时大小/哈希对不上，下载器自动换下一个地址。
     * DustOra 包 87MB 超 jsDelivr 单文件上限、镜像是分块的，
     * 没有单文件镜像，只走 GitHub 直链。
     */
    fun openSourceMirrorUrls(repository: String): List<String> {
        val repo = repository.removePrefix("https://github.com/")
        val file = when (repo) {
            "15482105zl-wq/DustGo" -> "dustgo.apk"
            "15482105zl-wq/DustSpeak" -> "dustspeak.apk"
            else -> return emptyList()
        }
        return jsDelivrVariants(
            "https://cdn.jsdelivr.net/gh/$repo@mirror/$file",
        )
    }

    /** 开源弹窗下载地址顺序：国内镜像优先，GitHub 直链兜底。 */
    fun openSourceDownloadUrls(repository: String, asset: ApkAsset): List<String> =
        (openSourceMirrorUrls(repository) + asset.url).distinct()

    suspend fun latestApkAsset(repository: String, abis: List<String>): ApkAsset? {
        val repo = repository.removePrefix("https://github.com/")
        val viaApi = runCatching {
            val response = NetworkClients.client
                .get("https://api.github.com/repos/$repo/releases/latest")
            if (!response.status.isSuccess()) return@runCatching null
            val assets = parseReleaseApkAssets(response.bodyAsText())
            val picked = pickApkAsset(
                assets.map { it.url }, repo.substringAfterLast('/'), abis,
            ) ?: return@runCatching null
            assets.first { it.url == picked }
        }.getOrNull()
        if (viaApi != null) return viaApi
        // API 限流（未登录 60 次/小时/IP）时走网页兜底：
        // /releases/latest 跳到最新标签页，再读 expanded_assets
        // 里的直链，不退发布页让用户自己选。大小/哈希未知，
        // 下载后签名校验兜底。
        return runCatching {
            val latest = NetworkClients.client
                .get("https://github.com/$repo/releases/latest")
            val finalUrl = latest.call.request.url.toString()
            val tag = finalUrl.substringAfterLast("/tag/", "")
                .substringBefore('?').substringBefore('#')
            if (tag.isEmpty()) return@runCatching null
            val assetsPage = NetworkClients.client.get(
                "https://github.com/$repo/releases/expanded_assets/$tag",
            )
            if (!assetsPage.status.isSuccess()) return@runCatching null
            val urls = parseExpandedAssetApkUrls(assetsPage.bodyAsText())
            val picked = pickApkAsset(
                urls, repo.substringAfterLast('/'), abis,
            ) ?: return@runCatching null
            ApkAsset(picked, 0L, null, tag.removePrefix("v"))
        }.getOrNull()
    }

    /** expanded_assets 页面里的 APK 直链（相对路径补全）。 */
    fun parseExpandedAssetApkUrls(html: String): List<String> =
        Regex("""href="([^"]+\.apk)"""")
            .findAll(html)
            .map { match ->
                val href = match.groupValues[1]
                if (href.startsWith("http")) href
                else "https://github.com$href"
            }
            .distinct()
            .toList()

    /**
     * 按 JSON 解析最新 Release 的 APK 资产：字段顺序、
     * 多余字段、转义都不影响，不靠正则猜结构。digest
     * 形如 sha256:<hex>，没有就留空（签名校验兜底）。
     */
    fun parseReleaseApkAssets(text: String): List<ApkAsset> =
        runCatching {
            val root = Json.parseToJsonElement(text) as? JsonObject
                ?: return@runCatching emptyList()
            val version = (root["tag_name"] as? JsonPrimitive)
                ?.contentOrNull?.trim()?.removePrefix("v") ?: ""
            val assets = root["assets"] as? JsonArray
                ?: return@runCatching emptyList()
            assets.mapNotNull { element ->
                val obj = element as? JsonObject
                    ?: return@mapNotNull null
                val url = (obj["browser_download_url"] as? JsonPrimitive)
                    ?.contentOrNull
                    ?.takeIf { it.lowercase().endsWith(".apk") }
                    ?: return@mapNotNull null
                val size = (obj["size"] as? JsonPrimitive)
                    ?.longOrNull ?: 0L
                val sha = (obj["digest"] as? JsonPrimitive)
                    ?.contentOrNull
                    ?.removePrefix("sha256:")
                    ?.lowercase()
                    ?.takeIf { it.isNotEmpty() && it.all { c ->
                        c in '0'..'9' || c in 'a'..'f'
                    } }
                ApkAsset(url, size, sha, version)
            }
        }.getOrDefault(emptyList())

    /**
     * 清理开源弹窗下载留在缓存里的安装包：只删本弹窗
     * 命名（opensource-*.apk）的普通文件，别的文件不动。
     * [beforeMillis] 之前的才删：弹窗打开后新建的下载文件
     * 不能被同一次打开的清理误删（清理是异步跑的，用户可能
     * 已经点了下载）。返回删掉的个数。
     */
    fun cleanupOpenSourceApkCache(
        dir: java.io.File,
        beforeMillis: Long = Long.MAX_VALUE,
    ): Int =
        runCatching {
            dir.listFiles().orEmpty().count { file ->
                file.isFile &&
                    file.lastModified() < beforeMillis &&
                    file.name.startsWith("opensource-") &&
                    file.name.lowercase().endsWith(".apk") &&
                    file.delete()
            }
        }.getOrDefault(0)

    /**
     * 一次 Release 可能挂多个 apk（分架构/debug/未签名），不能取
     * 第一个：排除 debug/unsigned，优先文件名带仓库名、arm64
     * 或无架构标记（通用包）的。
     */
    fun pickApkAsset(
        urls: List<String>,
        repoName: String,
        abis: List<String>,
    ): String? {
        // abis 是本机支持的架构、按系统偏好排序（如 arm64-v8a 在
        // armeabi-v7a 前、x86_64 在 x86 前）。旧写法拿 os.arch 猜
        // 一个架构再粗打分：x86_64 机上 x86 与 x86_64 同分取第一个、
        // arm32 机上 armeabi 包输给无标记包，确定性选错。
        fun abiTag(name: String): String? = when {
            name.contains("arm64") || name.contains("aarch64") ->
                "arm64-v8a"
            name.contains("x86_64") || name.contains("x86-64") ||
                name.contains("amd64") -> "x86_64"
            name.contains("armeabi") || name.contains("arm-v7") ||
                name.contains("arm32") -> "armeabi-v7a"
            name.contains("x86") || name.contains("i686") -> "x86"
            else -> null
        }
        // 只认架构表里真有的：64 位-only 手机（表里只有 arm64-v8a）
        // 装不上 32 位包，不能因为同族就放宽算兼容。
        fun compatible(tag: String?): Boolean = tag == null || tag in abis
        val usable = urls.filter { url ->
            val name = url.substringAfterLast('/').lowercase()
            !name.contains("debug") && !name.contains("unsigned") &&
                compatible(abiTag(name))
        }
        if (usable.isEmpty()) return null
        fun score(url: String): Int {
            val name = url.substringAfterLast('/').lowercase()
            var value = if (name.contains(repoName.lowercase())) 4 else 0
            val tag = abiTag(name)
            value += when {
                // 本机偏好架构精确命中，越靠前分越高。
                tag != null -> 100 - abis.indexOf(tag) * 10
                name.contains("universal") -> 40
                // 无架构标记的通用包（咱们四款多是这种）。
                else -> 30
            }
            return value
        }
        // 同分按文件名定序，结果确定、不看接口返回顺序。
        return usable.sortedWith(
            compareByDescending<String>(::score)
                .thenBy { it.substringAfterLast('/').lowercase() },
        ).first()
    }

    fun revision(commitId: String, tagName: String?) =
        "$Repository/" + if (tagName != null) "tree/$tagName" else "commit/$commitId"

    fun localServer(host: String, port: Int) = "http://$host:$port"
}
