package com.horchestra.data

import android.content.Context
import android.graphics.Bitmap
import com.googlecode.tesseract.android.TessBaseAPI
import java.io.File

/**
 * Offline Russian OCR runtime. The traineddata file is bundled into the APK
 * by the Gradle download task and copied once into app-private storage.
 */
object LocalOcrEngine {
    private const val LANGUAGE = "rus"

    fun recognize(context: Context, bitmap: Bitmap): String? =
        withRussianEngine(context) { api ->
            api.setImage(bitmap)
            api.getUTF8Text()?.trim()?.takeIf(String::isNotBlank)
        }

    fun <T> withRussianEngine(context: Context, block: (TessBaseAPI) -> T): T {
        val dataRoot = File(context.filesDir, "tesseract")
        val tessdata = File(dataRoot, "tessdata")
        val model = File(tessdata, "$LANGUAGE.traineddata")
        if (!model.exists() || model.length() < 1_000_000L) {
            tessdata.mkdirs()
            context.assets.open("tessdata/$LANGUAGE.traineddata").use { input ->
                model.outputStream().use { output -> input.copyTo(output) }
            }
        }

        val api = TessBaseAPI()
        check(api.init(dataRoot.absolutePath, LANGUAGE)) {
            "Не удалось инициализировать локальную русскую OCR-модель"
        }
        return try {
            block(api)
        } finally {
            api.recycle()
        }
    }
}
