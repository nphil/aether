package net.nateshome.thermal.captures

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import net.nateshome.thermal.AppBranding
import net.nateshome.thermal.data.TempUnit
import net.nateshome.thermal.nativebridge.NativeThermalBridge
import java.io.ByteArrayOutputStream
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class CaptureItem(
    val file: File,
    val name: String,
    val timestampMs: Long,
    val sizeBytes: Long,
    val hasRadiometricData: Boolean
)

data class ReanalysisStats(
    val minC: Float,
    val maxC: Float,
    val avgC: Float,
    val centerC: Float,
    val spotC: Float,
    val savedEmissivity: Float
)

data class ReanalysisResult(
    val bitmap: Bitmap?,
    val stats: ReanalysisStats?
)

class RadiometricGallery(private val context: Context) {

    private val capturesDir: File by lazy {
        File(context.filesDir, "captures").apply { mkdirs() }
    }

    suspend fun listCaptures(): List<CaptureItem> = withContext(Dispatchers.IO) {
        capturesDir.listFiles { f -> f.isFile && f.extension.equals("jpg", ignoreCase = true) }
            ?.sortedByDescending { it.lastModified() }
            ?.map { f ->
                CaptureItem(
                    file = f,
                    name = f.name,
                    timestampMs = f.lastModified(),
                    sizeBytes = f.length(),
                    hasRadiometricData = checkContainsRadiometricMarker(f)
                )
            } ?: emptyList()
    }

    private fun checkContainsRadiometricMarker(file: File): Boolean = runCatching {
        val bytes = file.readBytes()
        val marker = "AETHERIR".toByteArray(Charsets.US_ASCII)
        outer@ for (i in 0..(bytes.size - marker.size)) {
            for (j in marker.indices) {
                if (bytes[i + j] != marker[j]) continue@outer
            }
            return@runCatching true
        }
        false
    }.getOrDefault(false)

    suspend fun captureCurrentFrame(): Result<CaptureItem> = withContext(Dispatchers.IO) {
        if (!NativeThermalBridge.isLoaded) {
            return@withContext Result.failure(IllegalStateException("Native engine not loaded"))
        }
        val argb = NativeThermalBridge.nativeRenderSnapshotRgba()
            ?: return@withContext Result.failure(IllegalStateException("No valid thermal frame available yet"))

        val bmp = Bitmap.createBitmap(
            argb,
            NativeThermalBridge.HR_WIDTH,
            NativeThermalBridge.HR_HEIGHT,
            Bitmap.Config.ARGB_8888
        )
        val baos = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.JPEG, 94, baos)
        bmp.recycle()

        val jpegBytes = baos.toByteArray()
        val radiometricBytes = NativeThermalBridge.nativeEmbedRadiometricJpeg(jpegBytes) ?: jpegBytes

        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val outFile = File(capturesDir, "${AppBranding.slug}_$stamp.jpg")
        outFile.writeBytes(radiometricBytes)

        Result.success(
            CaptureItem(
                file = outFile,
                name = outFile.name,
                timestampMs = outFile.lastModified(),
                sizeBytes = outFile.length(),
                hasRadiometricData = radiometricBytes !== jpegBytes
            )
        )
    }

    suspend fun reanalyzeCapture(
        file: File,
        paletteId: Int,
        autoSpan: Boolean,
        minC: Float,
        maxC: Float,
        emissivity: Float,
        spotX: Float,
        spotY: Float
    ): ReanalysisResult = withContext(Dispatchers.IO) {
        if (!file.exists()) return@withContext ReanalysisResult(null, null)
        val raw = file.readBytes()
        if (!NativeThermalBridge.isLoaded) {
            return@withContext ReanalysisResult(BitmapFactory.decodeByteArray(raw, 0, raw.size), null)
        }
        val outStats = FloatArray(6)
        val argb = NativeThermalBridge.nativeReanalyzeRadiometricJpeg(
            fileBytes = raw,
            paletteId = paletteId,
            autoSpan = autoSpan,
            minC = minC,
            maxC = maxC,
            emissivity = emissivity,
            spotCoords = floatArrayOf(spotX.coerceIn(0f, 1f), spotY.coerceIn(0f, 1f)),
            outStats = outStats
        )
        if (argb == null) {
            return@withContext ReanalysisResult(BitmapFactory.decodeByteArray(raw, 0, raw.size), null)
        }
        val bmp = Bitmap.createBitmap(
            argb,
            NativeThermalBridge.HR_WIDTH,
            NativeThermalBridge.HR_HEIGHT,
            Bitmap.Config.ARGB_8888
        )
        val stats = ReanalysisStats(
            minC = outStats[0],
            maxC = outStats[1],
            avgC = outStats[2],
            centerC = outStats[3],
            spotC = outStats[4],
            savedEmissivity = outStats[5]
        )
        ReanalysisResult(bmp, stats)
    }

    suspend fun deleteCapture(file: File): Boolean = withContext(Dispatchers.IO) {
        file.delete()
    }

    fun buildShareJpegIntent(file: File): Intent {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        return Intent(Intent.ACTION_SEND).apply {
            type = "image/jpeg"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, "${AppBranding.displayName} Radiometric Capture")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    suspend fun exportAndBuildPdfShareIntent(
        item: CaptureItem,
        renderedBitmap: Bitmap,
        stats: ReanalysisStats?,
        unit: TempUnit,
        emissivity: Float,
        notes: String
    ): Intent = withContext(Dispatchers.IO) {
        val pdfDir = File(context.cacheDir, "reports").apply { mkdirs() }
        val pdfFile = File(pdfDir, item.file.nameWithoutExtension + "_report.pdf")

        val doc = PdfDocument()
        val pageInfo = PdfDocument.PageInfo.Builder(595, 842, 1).create() // A4 72dpi
        val page = doc.startPage(pageInfo)
        val canvas: Canvas = page.canvas

        val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.rgb(20, 24, 32)
            textSize = 20f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        }
        val subPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.rgb(88, 96, 110)
            textSize = 11f
        }
        val bodyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.rgb(24, 28, 36)
            textSize = 12f
        }
        val rulePaint = Paint().apply {
            color = android.graphics.Color.rgb(215, 220, 228)
            strokeWidth = 1f
        }

        val timestampStr = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date(item.timestampMs))
        canvas.drawText("${AppBranding.displayName} — Radiometric Inspection Report", 40f, 52f, titlePaint)
        canvas.drawText("${item.name}  •  Captured $timestampStr", 40f, 72f, subPaint)
        canvas.drawLine(40f, 84f, 555f, 84f, rulePaint)

        val imgRect = Rect(40, 102, 555, 102 + (515 * 3 / 4))
        canvas.drawBitmap(renderedBitmap, null, imgRect, Paint(Paint.FILTER_BITMAP_FLAG))

        var y = imgRect.bottom + 32f
        canvas.drawText("Radiometric Measurements", 40f, y, titlePaint.apply { textSize = 15f })
        y += 22f
        if (stats != null) {
            val rows = listOf(
                "Minimum Temp" to unit.format(stats.minC),
                "Maximum Temp" to unit.format(stats.maxC),
                "Scene Average" to unit.format(stats.avgC),
                "Center Crosshair" to unit.format(stats.centerC),
                "Active Spot Probe" to unit.format(stats.spotC),
                "Emissivity (ε)" to "%.2f".format(emissivity)
            )
            for ((k, v) in rows) {
                canvas.drawText(k, 40f, y, subPaint.apply { textSize = 12f })
                canvas.drawText(v, 240f, y, bodyPaint)
                y += 20f
                canvas.drawLine(40f, y - 6f, 555f, y - 6f, rulePaint)
                y += 8f
            }
        } else {
            canvas.drawText("Standard visual JPEG (no embedded radiometric block).", 40f, y, bodyPaint)
            y += 24f
        }

        if (notes.isNotBlank()) {
            y += 14f
            canvas.drawText("Inspector Notes", 40f, y, titlePaint.apply { textSize = 14f })
            y += 20f
            for (line in notes.lineSequence().take(6)) {
                canvas.drawText(line.take(86), 40f, y, bodyPaint)
                y += 18f
            }
        }

        doc.finishPage(page)
        pdfFile.outputStream().use { doc.writeTo(it) }
        doc.close()

        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", pdfFile)
        Intent(Intent.ACTION_SEND).apply {
            type = "application/pdf"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, "${AppBranding.displayName} Report — ${item.name}")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }
}
