package li.gkd.app.network

object AppLinks {
    const val Home = "https://gkd.li"
    const val OfficialSite = "https://dustan.lovable.app"
    const val Repository = "https://github.com/15482105zl-wq/gkd"
    const val Issues = "https://github.com/15482105zl-wq/gkd/issues"
    const val Github = "https://github.com"
    const val PrivilegeRepository = "$Github/priv-kit/priv-kit"
    const val WebView2Download = "https://developer.microsoft.com/microsoft-edge/webview2/"
    const val StableUpdate = "https://cdn.jsdelivr.net/gh/15482105zl-wq/gkd@main/update/index.json"
    const val BetaUpdate =
        "https://cdn.jsdelivr.net/gh/15482105zl-wq/gkd@main/update/index.json"
    const val DocConfig = "https://registry.npmmirror.com/@gkd-kit/docs/latest/files/_config.json"
    const val ErudaScript = "https://registry.npmmirror.com/eruda/latest/files"
    const val ServerScript =
        "https://registry.npmmirror.com/@gkd-kit/config/latest/files/dist/server.js"
    const val PlayStore = "https://play.google.com/store/apps/details?id=li.songe.gkd"
    const val WorkModeHelp = "https://gkd.li?r=2"
    const val SubscriptionHelp = "https://gkd.li?r=5"
    const val BackgroundRunningHelp = "https://gkd.li?r=6"
    const val GoogleServicesHelp = "https://gkd.li?r=13"
    const val SnapshotHelp = "https://gkd.li?r=15"

    fun revision(commitId: String, tagName: String?) =
        "$Repository/" + if (tagName != null) "tree/$tagName" else "commit/$commitId"

    fun localServer(host: String, port: Int) = "http://$host:$port"
}
