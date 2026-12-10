package com.chatnotebook.app.data

import androidx.annotation.StringRes

/**
 * 数据层抛出的面向用户的错误：只携带字符串资源与参数，由界面层按当前语言解析。
 * 继承 [IllegalArgumentException] 以保持原有参数校验异常的捕获语义。
 */
class UserMessageException(
    @StringRes val messageRes: Int,
    vararg val messageArgs: Any,
) : IllegalArgumentException()
