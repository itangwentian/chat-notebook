package com.chatnotebook.app.data.sync

import okhttp3.Interceptor
import okhttp3.Response

/** 为云同步请求附加 App 版本号与设备型号，供服务端维测统计。 */
internal class ClientInfoInterceptor(
    private val versionName: String,
    private val deviceModel: String,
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
        return chain.proceed(if (changed) builder.build() else request)
    }

    private companion object {
        const val HEADER_VERSION = "X-App-Version"
        const val HEADER_MODEL = "X-Device-Model"
    }
}