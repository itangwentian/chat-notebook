package com.chatnotebook.app.data.sync

import java.io.ByteArrayOutputStream
import java.util.zip.GZIPOutputStream
import okhttp3.Interceptor
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.Buffer

/**
 * 对较大的请求体做 gzip 压缩，降低同步上行流量。
 * 服务端在解析请求前解压，摘要仍按未压缩内容计算。
 * 旧服务端不支持压缩请求体，首次被拒绝后退回未压缩并关闭压缩，保证同步可用。
 */
internal class GzipRequestInterceptor : Interceptor {
    @Volatile
    private var enabled = true

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val body = request.body ?: return chain.proceed(request)
        if (!enabled || request.header("Content-Encoding") != null) return chain.proceed(request)

        val raw = Buffer()
        body.writeTo(raw)
        val bytes = raw.readByteArray()
        if (bytes.size < MIN_BYTES) return chain.proceed(request)

        val compressed = ByteArrayOutputStream()
        GZIPOutputStream(compressed).use { it.write(bytes) }
        val payload = compressed.toByteArray()
        // 压缩没有收益时保持原请求，避免白白增加 CPU 开销。
        if (payload.size >= bytes.size) return chain.proceed(request)

        val compressedRequest = request.newBuilder()
            .header("Content-Encoding", "gzip")
            .method(request.method, payload.toRequestBody(body.contentType()))
            .build()
        val response = chain.proceed(compressedRequest)
        if (response.code != 400 && response.code != 415) return response
        // 服务端不认识压缩体：关闭压缩并重发原请求（请求体来自 String/Buffer，可安全重放）。
        response.close()
        enabled = false
        return chain.proceed(request)
    }

    private companion object {
        /** 低于该大小的请求体压缩收益不足以抵消开销。 */
        const val MIN_BYTES = 1024
    }
}