package li.gkd.app.network.inspection

import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.Application
import io.ktor.server.application.createApplicationPlugin
import io.ktor.server.application.install
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.request.httpMethod
import io.ktor.server.request.path
import io.ktor.server.request.receive
import io.ktor.server.request.receiveText
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import io.ktor.server.routing.routing
import kotlinx.serialization.json.Json
import li.gkd.app.model.ActionResult
import li.gkd.app.model.GkdAction
import li.gkd.app.resources.*
import li.gkd.app.subscription.RawSubscriptionParser
import li.gkd.app.subscription.SubscriptionRepository
import li.gkd.db.SubsItem
import li.gkd.db.SubscriptionIds
import org.jetbrains.compose.resources.getString

private val httpSubsItem =
    SubsItem(
        id = SubscriptionIds.LOCAL_HTTP,
        order = -1,
        enableUpdate = false,
    )

fun Application.configureInspectionServer(
    serverInfo: () -> ServerInfo,
    execSelector: suspend (GkdAction) -> ActionResult,
    scriptUrl: String,
    jsonFormat: Json,
) {
    install(getKtorCorsPlugin())
    install(getRpcPlugin(jsonFormat))
    install(ContentNegotiation) { json(jsonFormat) }
    routing {
        get("/") {
            call.respondText(ContentType.Text.Html) {
                "<script type='module' src='$scriptUrl'></script>"
            }
        }
        route("/api") {
            registerSubscriptionRoutes(jsonFormat)
            post("/getServerInfo") { call.respond(serverInfo()) }
            post("/updateSubscription") {
                val source = call.receiveText()
                val subscription =
                    RawSubscriptionParser.parse(source, json5 = false)
                        .copy(
                            id = SubscriptionIds.LOCAL_HTTP,
                            name = getString(Res.string.subscription_memory),
                            version = 0,
                            author = "@gkd-kit/inspect",
                        )
                SubscriptionRepository.saveWithItem(subscription, httpSubsItem)
                call.respond(rpcSuccess)
            }
            post("/execSelector") {
                val gkdAction = call.receive<GkdAction>()
                call.respond(execSelector(gkdAction))
            }
        }
    }
}

private fun getKtorCorsPlugin() =
    createApplicationPlugin(name = "KtorCorsPlugin") {
        onCall { call ->
            val path = call.request.path()
            if (path != "/" && !path.startsWith("/api/")) return@onCall
            mapOf(
                    HttpHeaders.AccessControlAllowOrigin to "*",
                    HttpHeaders.AccessControlAllowMethods to "*",
                    HttpHeaders.AccessControlAllowHeaders to "*",
                    HttpHeaders.AccessControlExposeHeaders to "*",
                    "Access-Control-Allow-Private-Network" to "true",
                )
                .forEach { (k, v) ->
                    if (!call.response.headers.contains(k)) {
                        call.response.header(k, v)
                    }
                }
            if (call.request.httpMethod == HttpMethod.Options) {
                call.respond(rpcSuccess)
            }
        }
    }
