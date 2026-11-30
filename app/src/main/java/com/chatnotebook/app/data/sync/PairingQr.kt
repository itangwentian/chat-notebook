package com.chatnotebook.app.data.sync

import android.graphics.Bitmap
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter

/** 把一段文本渲染成二维码；目前只用于展示云端恢复码。 */
internal object PairingQr {
    fun displayText(text: String): Bitmap {
        val qr = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 480, 480)
        val pixels = IntArray(qr.width * qr.height) { i -> if (qr[i % qr.width, i / qr.width]) 0xff000000.toInt() else -1 }
        return Bitmap.createBitmap(pixels, qr.width, qr.height, Bitmap.Config.ARGB_8888)
    }
}