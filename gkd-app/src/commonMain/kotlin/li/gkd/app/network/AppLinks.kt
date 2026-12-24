package li.gkd.app.network

object AppLinks {
    const val Home = "https://gkd.li"
    const val OfficialSite = "https://dustan.lovable.app"
    const val Repository = "https://github.com/15482105zl-wq/DustSkip"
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
    const val DocConfig = "https://registry.npmmirror.com/@gkd-kit/docs/latest/files/_config.json"
    const val ErudaScript = "https://registry.npmmirror.com/eruda/latest/files"
    const val ServerScript =
        "https://registry.npmmirror.com/@gkd-kit/config/latest/files/dist/server.js"
    const val PlayStore = "https://play.google.com/store/apps/details?id=li.songe.gkd"
    const val SnapshotHelp = "https://gkd.li?r=15"

    fun revision(commitId: String, tagName: String?) =
        "$Repository/" + if (tagName != null) "tree/$tagName" else "commit/$commitId"

    fun localServer(host: String, port: Int) = "http://$host:$port"
}
