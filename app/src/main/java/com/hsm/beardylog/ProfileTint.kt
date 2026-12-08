package com.hsm.beardylog

import android.graphics.Bitmap
import android.graphics.Color

/** 프로필 사진에서 카드에 은은하게 섞을 대표색을 뽑는다. */
internal object ProfileTint {
    /** 카드 바탕에 섞는 비율. 글자 대비가 무너지지 않을 만큼만 */
    const val MIX = 0.3f

    /** 채도 높은 픽셀에 가중치를 줘 평균한다(배경의 회색·흰색에 묻히지 않게). 거의 무채색 사진이면 null. */
    fun dominantColor(photo: Bitmap): Int? {
        val small = Bitmap.createScaledBitmap(photo.copy(Bitmap.Config.ARGB_8888, false), 16, 16, true)
        val hsv = FloatArray(3)
        var r = 0f; var g = 0f; var b = 0f; var total = 0f
        for (y in 0 until small.height) for (x in 0 until small.width) {
            val c = small.getPixel(x, y)
            Color.colorToHSV(c, hsv)
            val w = hsv[1] * hsv[1] * hsv[2] // 채도·밝기가 있는 색 위주로
            r += Color.red(c) * w; g += Color.green(c) * w; b += Color.blue(c) * w; total += w
        }
        if (total < 0.5f) return null
        return Color.rgb((r / total).toInt(), (g / total).toInt(), (b / total).toInt())
    }
}
