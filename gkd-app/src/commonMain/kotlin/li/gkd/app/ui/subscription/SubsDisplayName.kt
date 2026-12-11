package li.gkd.app.ui.subscription

import androidx.compose.runtime.Composable
import li.gkd.app.resources.*
import li.gkd.app.subscription.RawSubscription
import org.jetbrains.compose.resources.stringResource

/** 订阅显示名：内置 667 固定叫“订阅规则 667”，其余用订阅文件里的名字。跳广告页列表、首页 hero、详情页、应用列表页四处共用。 */
@Composable
fun subsDisplayName(subsItemId: Long, raw: RawSubscription?): String =
    if (subsItemId == 667L) {
        stringResource(Res.string.subs_rule_667)
    } else {
        raw?.name
            ?: stringResource(Res.string.subscription_id_description, subsItemId.toString())
    }
