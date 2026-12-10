package com.hsm.beardylog.data

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

/** 갤러리 원본은 수천만 화소라 그대로 두면 앨범 뷰어와 Drive 백업 양쪽에서 OOM을 낸다.
 *  저장 시점과 백업 시점에서 같은 기준으로 한 번씩 줄인다. */
internal object PhotoScaler {
    const val MAX_DIMENSION = 2048
    private const val JPEG_QUALITY = 90

    /** 긴 변이 [maxDimension]px 이하가 되도록 줄인 JPEG 바이트.
     *  이미 충분히 작으면 [bytes]를 그대로(동일 참조로) 돌려주고, 디코드에 실패하면 null. */
    fun scaledJpeg(bytes: ByteArray, maxDimension: Int = MAX_DIMENSION): ByteArray? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        if (bounds.outWidth <= maxDimension && bounds.outHeight <= maxDimension) return bytes

        val decoded = BitmapFactory.decodeByteArray(
            bytes, 0, bytes.size,
            BitmapFactory.Options().apply {
                inSampleSize = sampleSizeFor(bounds.outWidth, bounds.outHeight, maxDimension)
            }
        ) ?: return null
        // 다시 압축한 JPEG에는 EXIF가 없어서, 회전 정보를 픽셀에 미리 적용해 둔다.
        val bitmap = exifOriented(decoded, bytes)
        return ByteArrayOutputStream().use { out ->
            bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)
            bitmap.recycle()
            out.toByteArray()
        }
    }

    /** [bytes]의 EXIF 방향대로 [source]를 돌린 비트맵. 돌릴 필요가 없으면 [source] 그대로. */
    fun exifOriented(source: Bitmap, bytes: ByteArray): Bitmap {
        val orientation = ByteArrayInputStream(bytes).use {
            ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
        }
        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.setScale(-1f, 1f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.setRotate(180f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.setScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> { matrix.setRotate(90f); matrix.postScale(-1f, 1f) }
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.setRotate(90f)
            ExifInterface.ORIENTATION_TRANSVERSE -> { matrix.setRotate(-90f); matrix.postScale(-1f, 1f) }
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.setRotate(-90f)
            else -> return source
        }
        return Bitmap.createBitmap(source, 0, 0, source.width, source.height, matrix, true).also {
            if (it !== source) source.recycle()
        }
    }

    /** 긴 변이 [maxDimension] 이하가 되는 가장 작은 2의 거듭제곱. BitmapFactory의 inSampleSize 규약. */
    fun sampleSizeFor(width: Int, height: Int, maxDimension: Int): Int {
        var sampleSize = 1
        while (width / sampleSize > maxDimension || height / sampleSize > maxDimension) {
            sampleSize *= 2
        }
        return sampleSize
    }
}
