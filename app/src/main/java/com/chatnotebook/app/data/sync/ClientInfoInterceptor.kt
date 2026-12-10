package com.chatnotebook.app.data.sync

import com.chatnotebook.app.data.LocalizationLanguage
import com.chatnotebook.app.data.LocalizedFormats
import java.util.Locale
import okhttp3.Interceptor
import okhttp3.Response

/** 为云同步请求附加 App 版本号、设备型号与界面语言，供服务端维测与本地化响应。 */
internal class ClientInfoInterceptor(
    private val versionName: String,
    private val deviceModel: String,
    private val locale: () -> Locale = Locale::getDefault,
) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val builder = request.newBuilder()
        var changed = false
        if (versionName.isNotBlank() && request.header(HEADER_VERSION) == null) {
            builder.header(HEADER_VERSION, versionName)
            changed = true
        }
        if (deviceModel.isNotBlank() && request.header(HEADER_MODEL) == null) {
            builder.header(HEADER_MODEL, deviceModel)
            changed = true
        }
        if (request.header(HEADER_LANGUAGE) == null) {
            builder.header(HEADER_LANGUAGE, acceptLanguage(locale()))
            changed = true
        }
        return chain.proceed(if (changed) builder.build() else request)
    }

    private companion object {
        const val HEADER_VERSION = "X-App-Version"
        const val HEADER_MODEL = "X-Device-Model"
        const val HEADER_LANGUAGE = "Accept-Language"

        /** 只发送受支持的语言；其他语言回退英文，与服务端消息目录一致。 */
        fun acceptLanguage(locale: Locale): String = when (LocalizedFormats.languageOf(locale)) {
            LocalizationLanguage.Chinese -> "zh-CN"
            LocalizationLanguage.Japanese -> "ja-JP"
            LocalizationLanguage.English -> "en-US"
        }
    }
}