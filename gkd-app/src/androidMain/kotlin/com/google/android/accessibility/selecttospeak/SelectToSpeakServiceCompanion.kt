package com.google.android.accessibility.selecttospeak

import android.accessibilityservice.AccessibilityService
import android.annotation.SuppressLint
import android.content.Intent
import android.view.accessibility.AccessibilityEvent
import li.gkd.app.appScope
import li.gkd.app.priv.PairingCodeReader
import li.gkd.app.service.CompanionServiceController

@SuppressLint("AccessibilityPolicy")
class SelectToSpeakServiceCompanion : AccessibilityService() {
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // 自动化模式下主无障碍服务是关着的，配对码就靠伴生服务读：
        // 它在自动化模式下活着，读到的码同样填进配对通知。
        runCatching { PairingCodeReader.onEvent(this, appScope, event) }
    }

    override fun onInterrupt() {}

    override fun onServiceConnected() {
        super.onServiceConnected()
        CompanionServiceController.onConnected(this)
    }

    override fun onUnbind(intent: Intent?): Boolean {
        CompanionServiceController.onDisconnected(this)
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        CompanionServiceController.onDisconnected(this)
        super.onDestroy()
    }
}
