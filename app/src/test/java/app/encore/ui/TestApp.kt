package app.encore.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import app.encore.EncoreApp
import java.io.ByteArrayOutputStream

/** Loads Robolectric's native graphics on the main thread before any app thread can touch it. */
class TestApp : EncoreApp() {
    override fun onCreate() {
        val b = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888)
        Canvas(b).drawCircle(2f, 2f, 2f, Paint(Paint.ANTI_ALIAS_FLAG))
        val bytes = ByteArrayOutputStream().also { b.compress(Bitmap.CompressFormat.JPEG, 80, it) }.toByteArray()
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        java.nio.ByteBuffer.allocateDirect(16).asShortBuffer(); java.nio.ByteBuffer.allocateDirect(16).asFloatBuffer()
        super.onCreate()
    }
}
