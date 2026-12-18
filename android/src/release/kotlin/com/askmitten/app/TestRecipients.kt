package com.askmitten.app

import android.content.Context
import android.view.accessibility.AccessibilityNodeInfo

// The check itself is in src/debug; a release build holds only this, so nothing on the phone can turn it on.
object TestRecipients {
    fun on(ctx: Context) = false
    fun shareSheet(ctx: Context, pkg: String?) = false
    fun chatOpen(pkg: String?, nodes: List<AccessibilityNodeInfo>, box: Boolean) = false
    fun chatRefusal(ctx: Context, pkg: String, sms: Boolean, title: String, numbers: List<String>): String? = null
    fun refusal(ctx: Context, pkg: String? = null, sms: Boolean = false, title: String? = null, nodes: List<AccessibilityNodeInfo> = emptyList()): String? = null
}
