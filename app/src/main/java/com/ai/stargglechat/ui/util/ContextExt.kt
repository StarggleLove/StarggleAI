package com.ai.stargglechat.ui.util

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper

// 辅助扩展函数：从 Context 中获取 Activity
fun Context.findActivity(): Activity? {
    var context = this
    while (context is ContextWrapper) {
        if (context is Activity) return context
        context = context.baseContext
    }
    return null
}
