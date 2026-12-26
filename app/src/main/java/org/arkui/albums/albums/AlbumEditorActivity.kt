/*
 * SPDX-FileCopyrightText: 2026 The ArkUI Project
 * SPDX-License-Identifier: Apache-2.0
 * Modified for ArkUI: renamed package and application identity.
 */

package org.arkui.albums.albums

import android.app.Application
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.ImageDecoder
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewModelScope
import com.google.android.material.button.MaterialButton
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.slider.Slider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.arkui.albums.R
import java.io.IOException
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

internal data class EditSettings(
    val rotation: Int = 0,
    val mirrored: Boolean = false,
    val ratio: Float? = null,
    val brightness: Float = 0f,
    val contrast: Float = 1f,
    val saturation: Float = 1f,
) {
    fun colorFilter(): ColorMatrixColorFilter {
        val matrix = ColorMatrix().apply { setSaturation(saturation) }
        val offset = (1 - contrast) * 127.5f + brightness * 255
        matrix.postConcat(ColorMatrix(floatArrayOf(
            contrast, 0f, 0f, 0f, offset,
            0f, contrast, 0f, 0f, offset,
            0f, 0f, contrast, 0f, offset,
            0f, 0f, 0f, 1f, 0f,
        )))
        return ColorMatrixColorFilter(matrix)
    }

    fun dimensions(bitmap: Bitmap): Pair<Int, Int> {
        val width = if (rotation % 180 == 0) bitmap.width else bitmap.height
        val height = if (rotation % 180 == 0) bitmap.height else bitmap.width
        val aspect = ratio ?: width.toFloat() / height
        return if (width.toFloat() / height > aspect) {
            max(1, (height * aspect).roundToInt()) to height
        } else width to max(1, (width / aspect).roundToInt())
    }

    fun draw(canvas: Canvas, bitmap: Bitmap, bounds: RectF) {
        val rotatedWidth = if (rotation % 180 == 0) bitmap.width else bitmap.height
        val rotatedHeight = if (rotation % 180 == 0) bitmap.height else bitmap.width
        val scale = max(bounds.width() / rotatedWidth, bounds.height() / rotatedHeight)
        val checkpoint = canvas.save()
        canvas.clipRect(bounds)
        canvas.translate(bounds.centerX(), bounds.centerY())
        // Mirror in display coordinates, regardless of the current rotation.
        canvas.scale(if (mirrored) -scale else scale, scale)
        canvas.rotate(rotation.toFloat())
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
            colorFilter = this@EditSettings.colorFilter()
        }
        canvas.drawBitmap(bitmap, -bitmap.width / 2f, -bitmap.height / 2f, paint)
        canvas.restoreToCount(checkpoint)
    }
}

internal data class EditorState(
    val bitmap: Bitmap? = null,
    val settings: EditSettings = EditSettings(),
    val busy: Boolean = false,
    val error: Boolean = false,
    val saved: Uri? = null,
)

class AlbumEditorModel(application: Application) : AndroidViewModel(application) {
    private val mutableState = MutableStateFlow(EditorState())
    internal val state = mutableState.asStateFlow()
    private var source: Uri? = null

    internal fun load(uri: Uri) {
        if (source == uri && (state.value.busy || state.value.bitmap != null)) return
        source = uri
        mutableState.value = EditorState(busy = true)
        viewModelScope.launch {
            try {
                val bitmap = withContext(Dispatchers.IO) {
                    ImageDecoder.decodeBitmap(ImageDecoder.createSource(getApplication<Application>().contentResolver, uri)) {
                            decoder, info, _ ->
                        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                        // Bound memory use; the copy's maximum dimensions are disclosed in the UI.
                        decoder.setTargetSampleSize(max(1, ceil(max(info.size.width, info.size.height) / 4096.0).toInt()))
                    }
                }
                mutableState.value = EditorState(bitmap = bitmap)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                mutableState.value = EditorState(error = true)
            }
        }
    }

    internal fun edit(update: (EditSettings) -> EditSettings) {
        if (!state.value.busy) mutableState.value = state.value.copy(settings = update(state.value.settings))
    }

    internal fun save() {
        val current = state.value
        val original = current.bitmap ?: return
        if (current.busy) return
        mutableState.value = current.copy(busy = true, error = false)
        viewModelScope.launch {
            try {
                val savedUri = withContext(Dispatchers.IO) {
                    val resolver = getApplication<Application>().contentResolver
                    val (width, height) = current.settings.dimensions(original)
                    val output = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                    var pending: Uri? = null
                    try {
                        val canvas = Canvas(output)
                        val transparent = original.hasAlpha()
                        if (!transparent) canvas.drawColor(Color.WHITE)
                        current.settings.draw(canvas, original, RectF(0f, 0f, width.toFloat(), height.toFloat()))
                        val extension = if (transparent) "png" else "jpg"
                        val values = ContentValues().apply {
                            put(MediaStore.MediaColumns.DISPLAY_NAME, "Edited_${System.currentTimeMillis()}.$extension")
                            put(MediaStore.MediaColumns.MIME_TYPE, if (transparent) "image/png" else "image/jpeg")
                            put(MediaStore.MediaColumns.RELATIVE_PATH, "Pictures/Edited/")
                            put(MediaStore.MediaColumns.IS_PENDING, 1)
                        }
                        val uri = resolver.insert(MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values)
                            ?: throw IOException("Cannot create edited copy")
                        pending = uri
                        resolver.openOutputStream(uri)?.use { stream ->
                            check(output.compress(if (transparent) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG, 95, stream))
                        } ?: throw IOException("Cannot write edited copy")
                        check(resolver.update(uri, ContentValues().apply {
                            put(MediaStore.MediaColumns.IS_PENDING, 0)
                        }, null, null) == 1)
                        uri
                    } catch (error: Exception) {
                        pending?.let { runCatching { resolver.delete(it, null, null) } }
                        throw error
                    } finally {
                        output.recycle()
                    }
                }
                mutableState.value = current.copy(saved = savedUri)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                mutableState.value = current.copy(error = true)
            }
        }
    }
}

/** Non-destructive editor. Only a new MediaStore entry is ever written. */
class AlbumEditorActivity : AppCompatActivity(R.layout.activity_album_editor) {
    private val model by viewModels<AlbumEditorModel>()
    private lateinit var preview: EditPreview
    private lateinit var slider: Slider
    private var adjustment = 0
    private var mode = 0
    private val ratioIds = intArrayOf(R.id.editorRatioOriginal, R.id.editorRatioSquare,
        R.id.editorRatioLandscape, R.id.editorRatioPortrait, R.id.editorRatioWide, R.id.editorRatioTall)
    private val ratios = arrayOf<Float?>(null, 1f, 4f / 3, 3f / 4, 16f / 9, 9f / 16)
    private val adjustmentIds = intArrayOf(R.id.editorBrightness, R.id.editorContrast, R.id.editorSaturation)
    private val adjustmentTitles = intArrayOf(R.string.albums_brightness, R.string.albums_contrast,
        R.string.albums_saturation)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AlbumTransitions.configurePageReturn(this)
        if (intent.getBooleanExtra(AlbumPrivacyGate.EXTRA_PROTECTED, false)) {
            AlbumPrivacyGate(this)
        }
        enableEdgeToEdge()
        mode = savedInstanceState?.getInt("editor_mode") ?: 0
        adjustment = (savedInstanceState?.getInt("editor_adjustment") ?: 0).coerceIn(0, 2)
        val root = findViewById<View>(R.id.editorRoot)
        preview = EditPreview(this)
        findViewById<FrameLayout>(R.id.editorPreviewContainer).addView(preview,
            0, FrameLayout.LayoutParams(-1, -1))
        val save = findViewById<MaterialButton>(R.id.editorSave)
        val status = findViewById<TextView>(R.id.editorStatus)
        val reset = findViewById<MaterialButton>(R.id.editorReset)
        val modeGroup = findViewById<MaterialButtonToggleGroup>(R.id.editorMode)
        val ratioGroup = findViewById<MaterialButtonToggleGroup>(R.id.editorRatios)
        val adjustmentGroup = findViewById<MaterialButtonToggleGroup>(R.id.editorAdjustments)
        slider = findViewById(R.id.editorSlider)
        modeGroup.check(if (mode == 0) R.id.editorCropMode else R.id.editorAdjustMode)
        adjustmentGroup.check(adjustmentIds[adjustment])
        findViewById<View>(R.id.editorClose).setOnClickListener { finishAfterTransition() }
        save.setOnClickListener { model.save() }
        reset.setOnClickListener { model.edit { EditSettings() } }
        findViewById<View>(R.id.editorRotate).setOnClickListener {
            model.edit { it.copy(rotation = (it.rotation + 90) % 360) }
        }
        findViewById<View>(R.id.editorMirror).setOnClickListener {
            model.edit { it.copy(mirrored = !it.mirrored) }
        }
        modeGroup.addOnButtonCheckedListener { _, id, checked ->
            if (checked) {
                mode = if (id == R.id.editorCropMode) 0 else 1
                showMode()
            }
        }
        ratioGroup.addOnButtonCheckedListener { _, id, checked ->
            if (checked) {
                val index = ratioIds.indexOf(id)
                if (index >= 0 && model.state.value.settings.ratio != ratios[index]) {
                    model.edit { it.copy(ratio = ratios[index]) }
                }
            }
        }
        adjustmentGroup.addOnButtonCheckedListener { _, id, checked ->
            if (checked) {
                adjustment = adjustmentIds.indexOf(id).coerceAtLeast(0)
                bindAdjustment(model.state.value.settings)
            }
        }
        slider.addOnChangeListener { _, value, fromUser ->
            if (fromUser) model.edit {
                when (adjustment) {
                    0 -> it.copy(brightness = value)
                    1 -> it.copy(contrast = value)
                    else -> it.copy(saturation = value)
                }
            }
        }
        showMode()
        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            root.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                model.state.collect { state ->
                    preview.state = state
                    preview.invalidate()
                    save.isEnabled = !state.busy && state.bitmap != null
                    findViewById<View>(R.id.editorLoading).visibility = if (state.busy) View.VISIBLE else View.GONE
                    reset.isEnabled = !state.busy && state.bitmap != null
                    setControlsEnabled(findViewById(R.id.editorControls), !state.busy && state.bitmap != null)
                    ratioGroup.check(ratioIds[ratios.indexOf(state.settings.ratio).coerceAtLeast(0)])
                    findViewById<MaterialButton>(R.id.editorMirror).isChecked = state.settings.mirrored
                    bindAdjustment(state.settings)
                    status.setText(when {
                        state.busy -> R.string.albums_processing
                        state.error -> R.string.albums_editor_error
                        else -> R.string.albums_edit_copy_message
                    })
                    state.saved?.let { uri ->
                        setResult(RESULT_OK, Intent().setData(uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
                        Toast.makeText(this@AlbumEditorActivity, R.string.albums_saved_copy, Toast.LENGTH_SHORT).show()
                        finishAfterTransition()
                    }
                }
            }
        }
        intent.data?.let { model.load(it) } ?: finish()
    }

    private fun setControlsEnabled(view: View, enabled: Boolean) {
        view.isEnabled = enabled
        if (view is ViewGroup) {
            for (index in 0 until view.childCount) setControlsEnabled(view.getChildAt(index), enabled)
        }
    }

    private fun showMode() {
        findViewById<View>(R.id.editorCropPanel).visibility = if (mode == 0) View.VISIBLE else View.GONE
        findViewById<View>(R.id.editorAdjustPanel).visibility = if (mode == 1) View.VISIBLE else View.GONE
        preview.showGrid = mode == 0
        preview.invalidate()
    }

    private fun bindAdjustment(settings: EditSettings) {
        val from = if (adjustment == 0) -0.5f else 0f
        val to = if (adjustment == 0) 0.5f else 2f
        val value = when (adjustment) {
            0 -> settings.brightness
            1 -> settings.contrast
            else -> settings.saturation
        }
        if (slider.valueTo != to) slider.valueTo = to
        if (slider.valueFrom != from) slider.valueFrom = from
        if (slider.value != value) slider.value = value
        slider.contentDescription = getString(adjustmentTitles[adjustment])
        findViewById<TextView>(R.id.editorValue).text =
            if (adjustment == 0) "%+d".format((value * 100).roundToInt()) else "%d%%".format((value * 100).roundToInt())
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putInt("editor_mode", mode)
        outState.putInt("editor_adjustment", adjustment)
        super.onSaveInstanceState(outState)
    }

    private class EditPreview(context: Context) : View(context) {
        var state = EditorState()
        var showGrid = true
        private val frame = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x66ffffff
            strokeWidth = resources.displayMetrics.density
            style = Paint.Style.STROKE
        }

        init { contentDescription = context.getString(R.string.albums_edit_preview) }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val bitmap = state.bitmap ?: return
            val (outputWidth, outputHeight) = state.settings.dimensions(bitmap)
            val scale = min(width.toFloat() / outputWidth, height.toFloat() / outputHeight)
            val w = outputWidth * scale
            val h = outputHeight * scale
            val bounds = RectF((width - w) / 2, (height - h) / 2, (width + w) / 2, (height + h) / 2)
            val checkpoint = canvas.save()
            val outline = Path().apply {
                addRoundRect(bounds, 16 * resources.displayMetrics.density,
                    16 * resources.displayMetrics.density, Path.Direction.CW)
            }
            canvas.clipPath(outline)
            state.settings.draw(canvas, bitmap, bounds)
            if (showGrid && state.settings.ratio != null) {
                for (part in 1..2) {
                    val x = bounds.left + bounds.width() * part / 3
                    val y = bounds.top + bounds.height() * part / 3
                    canvas.drawLine(x, bounds.top, x, bounds.bottom, frame)
                    canvas.drawLine(bounds.left, y, bounds.right, y, frame)
                }
            }
            canvas.restoreToCount(checkpoint)
        }
    }
}
