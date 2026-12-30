package li.gkd.app.network

import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText

object AppLinks {
    const val Home = "https://gkd.li"
    const val OfficialSite = "https://dustan.lovable.app"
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
    suspend fun latestApkDownloadUrl(repository: String): String? =
        runCatching {
            val repo = repository.removePrefix("https://github.com/")
            val text = NetworkClients.client
                .get("https://api.github.com/repos/$repo/releases/latest") {
                    expectSuccess = true
                }.bodyAsText()
            Regex(""""browser_download_url"\s*:\s*"([^"]+\.apk)"""")
                .find(text)?.groupValues?.get(1)
        }.getOrNull()

    fun revision(commitId: String, tagName: String?) =
        "$Repository/" + if (tagName != null) "tree/$tagName" else "commit/$commitId"

    fun localServer(host: String, port: Int) = "http://$host:$port"
}
