package com.mojrucek.app.ui.recipes

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import android.util.Base64
import android.media.ExifInterface
import com.mojrucek.app.domain.suggest.PhotoMath
import java.io.ByteArrayOutputStream

/** Shrinks a picked photo to what is sent: longest side 1200 px, JPEG, at most 1.5 MB, turned upright. Returns null when it cannot be read. */
object PhotoShrinker {
    fun toJpeg(resolver: ContentResolver, uri: Uri): ByteArray? {
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) } ?: return null
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            val opts = BitmapFactory.Options().apply { inSampleSize = PhotoMath.sampleSize(bounds.outWidth, bounds.outHeight) }
            var bitmap = resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) } ?: return null
            val orientation = resolver.openInputStream(uri)?.use {
                ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
            } ?: 1
            val (w, h) = PhotoMath.scaledSize(bitmap.width, bitmap.height)
            val matrix = Matrix().apply {
                if (w != bitmap.width) postScale(w.toFloat() / bitmap.width, h.toFloat() / bitmap.height)
                if (PhotoMath.isMirrored(orientation)) postScale(-1f, 1f)
                postRotate(PhotoMath.rotationDegrees(orientation).toFloat())
            }
            bitmap = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
            for (q in PhotoMath.QUALITIES) {
                val out = ByteArrayOutputStream()
                bitmap.compress(Bitmap.CompressFormat.JPEG, q, out)
                if (out.size() <= PhotoMath.MAX_BYTES) return out.toByteArray()
            }
            null
        } catch (e: Exception) {
            null
        } catch (e: OutOfMemoryError) {
            null
        }
    }

    fun base64(bytes: ByteArray): String = Base64.encodeToString(bytes, Base64.NO_WRAP)
}
