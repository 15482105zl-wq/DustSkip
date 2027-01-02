# DustSkip

跳广告、通知朗读、Dust 岛、来电免打扰、运营商静默，五项功能互相独立，用哪个开哪个。安卓应用，要求安卓 8.0 以上。

## 功能

- **跳广告**：自动跳过开屏广告，内置 667 订阅规则，也可添加其他订阅。支持自动化（需要 Shizuku）和无障碍两种模式。
- **通知朗读**：收到通知自动朗读发送人和内容，只念勾选的应用。需要通知读取权限。
- **Dust 岛**（可选，默认关闭）：通知、来电、听歌、充电时在屏幕顶部弹出小岛，点岛打开对应应用。需要悬浮窗和通知读取权限。
- **来电免打扰**（可选，默认关闭）：开启后屏蔽来电打扰，移动数据一般照常使用，到期或手动关闭自动恢复。需要 Shizuku。开启期间外拨电话、短信和紧急电话可能受影响；卸载或清除数据前请先关闭还原。
- **运营商静默**（可选，默认关闭）：支持部分品牌的运营商组件静默：vivo、OPPO、一加、realme、魅族，以及联通 SystemHelper；另支持小米两个厂商数据组件。部分机型未实机验证，华为、荣耀专属组件暂不支持。需要 Shizuku 和 Android 13 以上，也可自选添加要静默的组件。

## 下载安装

到 Releases 下载正式版安装包：https://github.com/15482105zl-wq/DustSkip/releases

装好后可在应用内检查更新。

## 权限说明

| 功能 | 需要的权限 |
| --- | --- |
| 跳广告 | 无障碍服务，或特权服务（Shizuku） |
| 通知朗读 | 通知读取 |
| Dust 岛 | 悬浮窗、通知读取 |
| 来电免打扰 | Shizuku |
| 运营商静默 | Shizuku（Android 13 以上） |

## 备份与日志

入口在应用内「设置 → 关于」：可导出或恢复整应用备份（系统权限不在备份里，换机后需重新开启），也可导出日志排查问题。日志包含应用名单、设置和权限状态等信息，请只发给你信任的人。

## 反馈

遇到问题请到 Issues 反馈，带上手机型号、系统版本、应用版本和报错原文。

## 开源

DustSkip 以 GPL-3.0 发布，不提供任何担保，协议全文见 LICENSE，第三方来源与署名见 NOTICE.md。

- GKD（GPL-3.0-only）：跳广告功能的基础，已修改 https://github.com/gkd-kit/gkd
- Voice Notify（Apache-2.0）：通知朗读功能的基础，已修改 https://github.com/pilot51/voicenotify
- GhostMode（Apache-2.0）：来电免打扰的实现参考，已修改 https://github.com/Foxlape/GhostMode
- DustSpeak（Apache-2.0）：通知朗读的移植来源 https://github.com/15482105zl-wq/DustSpeak
- 运营商静默、Dust 岛为 DustSkip 自有功能

更新记录见 CHANGELOG.md 和 Releases。
