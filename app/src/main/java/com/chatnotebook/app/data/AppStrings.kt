package com.chatnotebook.app.data

import android.content.Context
import androidx.annotation.StringRes

/** 面向 ViewModel 与数据层的本地化文本提供者，避免在非 Compose 代码中持有 Context。 */
interface AppStrings {
    fun get(@StringRes id: Int, vararg args: Any): String
}

/** 基于应用 Context 的资源实现，随系统语言返回对应译文。 */
class AndroidAppStrings(private val context: Context) : AppStrings {
    /** 无占位参数时直接返回原文，避免把格式模板（如 `%1$s: %2$s`）当作待格式化文本而抛异常。 */
    override fun get(@StringRes id: Int, vararg args: Any): String =
        if (args.isEmpty()) context.resources.getText(id).toString()
        else context.getString(id, *args)
}
