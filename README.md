# DustSkip

跳广告 + 通知朗读 + 来电免打扰 | 安卓应用

DustSkip 是一款安卓应用，做三件事：自动跳过开屏广告、把通知朗读出来，还有可选的来电免打扰。

- **跳广告**：基于无障碍服务，识别并点击广告上的跳过按钮，内置 667 订阅规则，开箱即用，也支持添加其他订阅。
- **通知朗读**：收到通知时自动朗读内容，支持音量键静音、摇动静音，可选通知音量。
- **来电免打扰**（可选，默认关闭）：开启后别人打你的电话会听到关机或无法接通，具体由运营商决定，你照常用移动数据上网、用微信。可以选择只拦卡 1、卡 2 或两张卡，支持定时自动关闭，也有紧急还原。需要先安装并启动 Shizuku。开启期间，被拦截的卡收不到短信，也不能拨出电话。

## 下载

正式版请到 [Releases](https://github.com/15482105zl-wq/DustSkip/releases) 下载安装包（APK），不用登录就能下。

官网：https://dustan.lovable.app

## 开源

DustSkip 以 GPL-3.0 发布，不提供任何担保，可按 GPL-3.0 再发布，源码在本仓库，协议全文见 [LICENSE](LICENSE)，第三方来源与署名见 [NOTICE.md](NOTICE.md)。

- [GKD](https://github.com/gkd-kit/gkd)（gkd-kit，GPL-3.0-only）：跳广告功能的基础，已修改
- [Voice Notify](https://github.com/pilot51/voicenotify)（Mark Injerd，Apache-2.0）：通知朗读功能的基础，已修改
- [GhostMode](https://github.com/Foxlape/GhostMode)（Foxlape，Apache-2.0）：来电免打扰的实现参考并移植了它的部分代码，已修改
