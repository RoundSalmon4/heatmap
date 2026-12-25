package com.roundsalmon4.heatmap.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.provider.OpenableColumns
import androidx.exifinterface.media.ExifInterface
import com.roundsalmon4.heatmap.logging.AppLog
import com.roundsalmon4.heatmap.model.CUSTOM_PLAN_GRID_CELL_PX
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import kotlin.math.roundToInt

sealed interface FloorPlanImportResult {
    data class Success(
        val bitmap: Bitmap,
        val fileName: String,
        val displayName: String,
        val pageCount: Int,
        val sourceKind: String
    ) : FloorPlanImportResult

    data class Failure(val message: String) : FloorPlanImportResult
}

class FloorPlanImporter(
    context: Context,
    private val store: SurveyStore
) {
    private val appContext = context.applicationContext

    suspend fun importFloorPlan(uri: Uri): FloorPlanImportResult = withContext(Dispatchers.IO) {
        val startedNs = System.nanoTime()
        val name = queryDisplayName(uri)
        val mime = try {
            appContext.contentResolver.getType(uri).orEmpty()
        } catch (t: Throwable) {
            AppLog.w("FloorPlanImporter", "Could not read MIME type", t)
            ""
        }
        val isPdf = mime == "application/pdf" || name.endsWith(".pdf", ignoreCase = true)
        AppLog.i("FloorPlanImporter", "Import started name=$name mime=$mime isPdf=$isPdf")

        try {
            val bitmap: Bitmap?
            val pageCount: Int
            val kind: String
            if (isPdf) {
                val rendered = renderPdfFirstPage(uri)
                bitmap = rendered?.first
                pageCount = rendered?.second ?: 0
                kind = "PDF"
            } else {
                bitmap = decodeImage(uri)
                pageCount = 1
                kind = "image"
            }
            if (bitmap == null) {
                AppLog.w("FloorPlanImporter", "Import produced no bitmap for name=$name")
                return@withContext FloorPlanImportResult.Failure(
                    "I could not read that file as an image or PDF floor plan."
                )
            }

            val fileName = "floorplan_${System.currentTimeMillis()}.png"
            val target = store.floorPlanFile(fileName)
            val bytes = FileOutputStream(target).use { out ->
                val ok = bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
                if (!ok) throw IllegalStateException("PNG compression returned false")
                target.length()
            }
            val elapsedMs = (System.nanoTime() - startedNs) / 1_000_000L
            AppLog.i(
                "FloorPlanImporter",
                "Import done kind=$kind name=$name file=$fileName size=${bitmap.width}x${bitmap.height} pages=$pageCount bytes=$bytes elapsedMs=$elapsedMs"
            )
            FloorPlanImportResult.Success(
                bitmap = bitmap,
                fileName = fileName,
                displayName = name.ifBlank { "Floor plan" },
                pageCount = pageCount,
                sourceKind = kind
            )
        } catch (t: Throwable) {
            AppLog.e("FloorPlanImporter", "Import failed for name=$name", t)
            FloorPlanImportResult.Failure(
                "Floor plan import failed: ${t.message ?: "unknown error"}"
            )
        }
    }

    fun prepareDemoFloorPlan(): Bitmap? {
        val assetName = "demo_floorplan.png"
        val target = store.floorPlanFile(assetName)
        return try {
            if (!target.isFile) {
                appContext.assets.open(assetName).use { input ->
                    FileOutputStream(target).use { output -> input.copyTo(output) }
                }
                AppLog.i("FloorPlanImporter", "Copied demo floor plan to ${target.absolutePath}")
            }
            val bitmap = BitmapFactory.decodeFile(target.absolutePath)
            if (bitmap == null) {
                AppLog.e("FloorPlanImporter", "Demo floor plan decode returned null")
            } else {
                AppLog.i(
                    "FloorPlanImporter",
                    "Loaded demo floor plan size=${bitmap.width}x${bitmap.height} file=${target.name}"
                )
            }
            bitmap
        } catch (t: Throwable) {
            AppLog.e("FloorPlanImporter", "Could not prepare demo floor plan", t)
            null
        }
    }

    fun prepareCustomFloorPlan(
        fileName: String = CUSTOM_PLAN_FILE_NAME,
        widthPx: Int = CUSTOM_PLAN_WIDTH,
        heightPx: Int = CUSTOM_PLAN_HEIGHT
    ): Bitmap? {
        val target = store.floorPlanFile(fileName)
        return try {
            if (!target.isFile) {
                val bitmap = buildCustomPlanBitmap(widthPx, heightPx)
                FileOutputStream(target).use { out ->
                    if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) {
                        throw IllegalStateException("Could not write custom floor plan")
                    }
                }
                AppLog.i(
                    "FloorPlanImporter",
                    "Created blank custom floor plan size=${bitmap.width}x${bitmap.height} file=${target.name}"
                )
            } else {
                AppLog.i("FloorPlanImporter", "Using existing custom floor plan file=${target.name}")
            }
            val decoded = BitmapFactory.decodeFile(target.absolutePath)
            if (decoded == null) {
                AppLog.e("FloorPlanImporter", "Custom floor plan decode returned null")
            } else {
                AppLog.i(
                    "FloorPlanImporter",
                    "Loaded custom floor plan size=${decoded.width}x${decoded.height} file=${target.name}"
                )
            }
            decoded
        } catch (t: Throwable) {
            AppLog.e("FloorPlanImporter", "Could not prepare custom floor plan", t)
            null
        }
    }

    fun rebuildCustomFloorPlan(fileName: String, widthPx: Int, heightPx: Int): Bitmap? {
        val target = store.floorPlanFile(fileName)
        return try {
            val bitmap = buildCustomPlanBitmap(widthPx, heightPx)
            FileOutputStream(target).use { out ->
                if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) {
                    throw IllegalStateException("Could not write enlarged custom floor plan")
                }
            }
            AppLog.i(
                "FloorPlanImporter",
                "Rebuilt custom floor plan size=${bitmap.width}x${bitmap.height} file=${target.name}"
            )
            bitmap
        } catch (t: Throwable) {
            AppLog.e("FloorPlanImporter", "Could not rebuild custom floor plan", t)
            null
        }
    }

    private fun buildCustomPlanBitmap(
        width: Int = CUSTOM_PLAN_WIDTH,
        height: Int = CUSTOM_PLAN_HEIGHT
    ): Bitmap {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.rgb(247, 244, 238))
        val minorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(232, 226, 216)
            strokeWidth = 1.5f
        }
        val majorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(216, 209, 198)
            strokeWidth = 3f
        }
        var x = 0
        while (x <= width) {
            val paint = if (x % (CUSTOM_PLAN_GRID_CELL_PX * 5) == 0) majorPaint else minorPaint
            canvas.drawLine(x.toFloat(), 0f, x.toFloat(), height.toFloat(), paint)
            x += CUSTOM_PLAN_GRID_CELL_PX
        }
        var y = 0
        while (y <= height) {
            val paint = if (y % (CUSTOM_PLAN_GRID_CELL_PX * 5) == 0) majorPaint else minorPaint
            canvas.drawLine(0f, y.toFloat(), width.toFloat(), y.toFloat(), paint)
            y += CUSTOM_PLAN_GRID_CELL_PX
        }
        return bitmap
    }

    fun loadBitmap(fileName: String): Bitmap? {
        val file = store.floorPlanFile(fileName)
        if (!file.isFile) {
            AppLog.w("FloorPlanImporter", "Floor plan file missing: $fileName")
            return null
        }
        val bitmap = BitmapFactory.decodeFile(file.absolutePath)
        if (bitmap == null) {
            AppLog.e("FloorPlanImporter", "Could not decode floor plan file: $fileName")
        } else {
            AppLog.i(
                "FloorPlanImporter",
                "Loaded floor plan file=$fileName size=${bitmap.width}x${bitmap.height}"
            )
        }
        return bitmap
    }

    private fun queryDisplayName(uri: Uri): String {
        var name = ""
        try {
            appContext.contentResolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME),
                null,
                null,
                null
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (index >= 0) name = cursor.getString(index).orEmpty()
                }
            }
        } catch (t: Throwable) {
            AppLog.w("FloorPlanImporter", "Could not query display name", t)
        }
        return name
    }

    private fun decodeImage(uri: Uri): Bitmap? {
        val resolver = appContext.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)?.use { input ->
            BitmapFactory.decodeStream(input, null, bounds)
        }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            AppLog.w("FloorPlanImporter", "Image bounds invalid width=${bounds.outWidth} height=${bounds.outHeight}")
            return null
        }

        var sampleSize = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sampleSize > MAX_IMAGE_SIDE) {
            sampleSize *= 2
        }
        val options = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val decoded = resolver.openInputStream(uri)?.use { input ->
            BitmapFactory.decodeStream(input, null, options)
        } ?: return null

        val orientation = try {
            resolver.openInputStream(uri)?.use { input ->
                ExifInterface(input).getAttributeInt(
                    ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL
                )
            } ?: ExifInterface.ORIENTATION_NORMAL
        } catch (t: Throwable) {
            AppLog.w("FloorPlanImporter", "Could not read EXIF orientation", t)
            ExifInterface.ORIENTATION_NORMAL
        }
        val oriented = applyOrientation(decoded, orientation)
        val maxSide = maxOf(oriented.width, oriented.height)
        val result = if (maxSide > MAX_IMAGE_SIDE) {
            val scale = MAX_IMAGE_SIDE.toFloat() / maxSide
            Bitmap.createScaledBitmap(
                oriented,
                (oriented.width * scale).roundToInt().coerceAtLeast(1),
                (oriented.height * scale).roundToInt().coerceAtLeast(1),
                true
            )
        } else {
            oriented
        }
        AppLog.i(
            "FloorPlanImporter",
            "Image decoded source=${bounds.outWidth}x${bounds.outHeight} sample=$sampleSize orientation=$orientation result=${result.width}x${result.height}"
        )
        return result
    }

    private fun applyOrientation(bitmap: Bitmap, orientation: Int): Bitmap {
        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> {
                matrix.postRotate(90f)
                matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_TRANSVERSE -> {
                matrix.postRotate(270f)
                matrix.postScale(-1f, 1f)
            }
            else -> return bitmap
        }
        return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
    }

    private fun renderPdfFirstPage(uri: Uri): Pair<Bitmap, Int>? {
        val descriptor = appContext.contentResolver.openFileDescriptor(uri, "r") ?: return null
        var renderer: PdfRenderer? = null
        var page: PdfRenderer.Page? = null
        try {
            val pdfRenderer = PdfRenderer(descriptor)
            renderer = pdfRenderer
            val pageCount = pdfRenderer.pageCount
            AppLog.i("FloorPlanImporter", "PDF opened pages=$pageCount")
            if (pageCount <= 0) return null
            val pdfPage = pdfRenderer.openPage(0)
            page = pdfPage
            val sourceWidth = pdfPage.width.coerceAtLeast(1)
            val sourceHeight = pdfPage.height.coerceAtLeast(1)
            val scale = MAX_PDF_SIDE.toFloat() / maxOf(sourceWidth, sourceHeight)
            val width = (sourceWidth * scale).roundToInt().coerceAtLeast(1)
            val height = (sourceHeight * scale).roundToInt().coerceAtLeast(1)
            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            bitmap.eraseColor(Color.WHITE)
            pdfPage.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            AppLog.i(
                "FloorPlanImporter",
                "PDF page rendered source=${sourceWidth}x$sourceHeight result=${width}x$height pageCount=$pageCount"
            )
            return bitmap to pageCount
        } catch (t: Throwable) {
            AppLog.e("FloorPlanImporter", "PDF render failed", t)
            return null
        } finally {
            try {
                page?.close()
            } catch (t: Throwable) {
                AppLog.w("FloorPlanImporter", "PDF page close failed", t)
            }
            try {
                renderer?.close()
            } catch (t: Throwable) {
                AppLog.w("FloorPlanImporter", "PDF renderer close failed", t)
            }
            try {
                descriptor.close()
            } catch (t: Throwable) {
                AppLog.w("FloorPlanImporter", "PDF descriptor close failed", t)
            }
        }
    }

    companion object {
        const val CUSTOM_PLAN_FILE_NAME = "custom_floorplan.png"
        private const val CUSTOM_PLAN_WIDTH = 1600
        private const val CUSTOM_PLAN_HEIGHT = 1000
        private const val MAX_IMAGE_SIDE = 2400
        private const val MAX_PDF_SIDE = 2000
    }
}
