package com.lanchat.util

import android.graphics.Bitmap
import android.graphics.Color
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel

/**
 * 把「本机地址」编码成二维码，让对端用系统相机/微信扫一下就能拿到地址。
 *
 * 为什么用二维码而不是自动发现（mDNS/广播）：校园网和公共热点常开 AP 隔离，
 * 但 AP 隔离只影响**数据互通**，不影响扫码。扫码解决的是「把地址传过去」这一半问题，
 * 且不依赖任何网络发现机制，成本最低、现场最直观（design.md P0-1 的务实落地）。
 *
 * 只生成、不扫描：扫描需要相机权限与 CameraX，收益不抵成本（对方用任意扫码工具即可）。
 */
object QrCode {

    /** 二维码边长上限：太大没意义，还会拖慢生成。 */
    private const val MAX_SIZE = 512

    /**
     * 生成二维码位图。内容为纯文本 `ip:port`，对端扫码后粘贴到输入框即可。
     * 失败返回 null（不抛异常：二维码只是辅助手段，不能阻塞主流程）。
     */
    fun encode(text: String, sizePx: Int = MAX_SIZE): Bitmap? = runCatching {
        val hints = mapOf(
            EncodeHintType.CHARACTER_SET to "UTF-8",
            // 用 M 级纠错：屏幕反光/拍摄角度下仍可识别，且不显著增大模块数。
            EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M,
            // ZXing 的 MARGIN 提示在大尺寸输出下不可靠，白边统一在下面手动补。
            EncodeHintType.MARGIN to 0,
        )
        // 内容区留出白边：规范要求静区至少 4 个模块，否则相机难以定位。
        val quietZone = (sizePx * 0.09f).toInt()
        val codeSize = sizePx - quietZone * 2
        val matrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, codeSize, codeSize, hints)
        val width = matrix.width
        val height = matrix.height
        val pixels = IntArray(width * height)
        for (y in 0 until height) {
            val offset = y * width
            for (x in 0 until width) {
                pixels[offset + x] = if (matrix.get(x, y)) Color.BLACK else Color.WHITE
            }
        }
        val code = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply {
            setPixels(pixels, 0, width, 0, 0, width, height)
        }
        // 把码贴到白底中央，形成均匀静区。
        Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.WHITE)
            android.graphics.Canvas(this).drawBitmap(code, quietZone.toFloat(), quietZone.toFloat(), null)
        }
    }.getOrNull()
}
