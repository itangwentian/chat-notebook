package com.chatnotebook.app.data

import android.content.Context
import androidx.annotation.StringRes

/** 面向 ViewModel 与数据层的本地化文本提供者，避免在非 Compose 代码中持有 Context。 */
interface AppStrings {
    fun get(@StringRes id: Int, vararg args: Any): String
}

/** 基于应用 Context 的资源实现，随系统语言返回对应译文。 */
class AndroidAppStrings(private val context: Context) : AppStrings {
    override fun get(@StringRes id: Int, vararg args: Any): String = context.getString(id, *args)
}
