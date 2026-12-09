package li.gkd.app.network

object AppLinks {
    const val Home = "https://dustan.lovable.app"
    const val Repository = "https://github.com/15482105zl-wq/gkd"
    const val Issues = "https://github.com/15482105zl-wq/gkd/issues"
    private const val Inspect = "https://i.gkd.li"
    private const val FileShort = "https://f.gkd.li"
    const val Github = "https://github.com"
    const val GithubUploadReferer = "$Github/15482105zl-wq/gkd/issues"
    const val GithubGraphql = "$Github/_graphql"
    const val GithubUploadPolicies = "$Github/upload/policies/assets"
    const val PrivilegeRepository = "$Github/priv-kit/priv-kit"
    const val WebView2Download = "https://developer.microsoft.com/microsoft-edge/webview2/"
    const val StableUpdate = "https://cdn.jsdelivr.net/gh/15482105zl-wq/gkd@main/update/index.json"
    const val BetaUpdate =
        "https://cdn.jsdelivr.net/gh/15482105zl-wq/gkd@main/update/index.json"
    const val DocConfig = "https://registry.npmmirror.com/@gkd-kit/docs/latest/files/_config.json"
    const val ErudaScript = "https://registry.npmmirror.com/eruda/latest/files"
    const val ServerScript =
        "https://registry.npmmirror.com/@gkd-kit/config/latest/files/dist/server.js"
    const val PlayStore = "https://github.com/15482105zl-wq/gkd"
    const val CookieHelp = "https://dustan.lovable.app"
    const val WorkModeHelp = "https://dustan.lovable.app"
    const val SubscriptionHelp = "https://dustan.lovable.app"
    const val BackgroundRunningHelp = "https://dustan.lovable.app"
    const val Donate = "https://dustan.lovable.app"
    const val PrivacyPolicy = "https://dustan.lovable.app"
    const val TermsOfService = "https://dustan.lovable.app"
    const val GoogleServicesHelp = "https://dustan.lovable.app"
    const val SnapshotHelp = "https://dustan.lovable.app"

    fun log(id: Int) = "$Inspect/log/$id"

    fun snapshot(id: Int) = "$Inspect/i/$id"

    fun file(id: Int) = "$FileShort/$id"

    fun githubAssetUpload(path: String) = Github + path

    fun revision(commitId: String, tagName: String?) =
        "$Repository/" + if (tagName != null) "tree/$tagName" else "commit/$commitId"

    fun localServer(host: String, port: Int) = "http://$host:$port"
}
