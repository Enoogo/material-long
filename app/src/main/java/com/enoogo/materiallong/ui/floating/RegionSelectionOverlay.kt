package com.enoogo.materiallong.ui.floating

import android.content.Context
import android.graphics.Canvas
import com.enoogo.materiallong.ui.common.localized
import android.graphics.Color
import androidx.compose.ui.graphics.toArgb
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.TableLayout
import android.widget.TableRow
import android.widget.TextView
import android.widget.Toast
import com.enoogo.materiallong.platform.CaptureRegionStore
import com.enoogo.materiallong.platform.EdgeSnap
import com.enoogo.materiallong.platform.RegionSnapSettings
import com.enoogo.materiallong.platform.RegionSnapSettings.Edge
import kotlin.math.abs

/** A pass-through outline plus independent, non-modal controls on the accessibility overlay. */
class RegionSelectionOverlay(
    private val context: Context,
    private val windowManager: WindowManager,
    private val windowType: Int,
    private val onClosed: () -> Unit
) {
    private val density = context.resources.displayMetrics.density
    private val dark = context.resources.configuration.uiMode and
        android.content.res.Configuration.UI_MODE_NIGHT_MASK == android.content.res.Configuration.UI_MODE_NIGHT_YES
    private val palette = if (android.os.Build.VERSION.SDK_INT >= 31) {
        if (dark) androidx.compose.material3.dynamicDarkColorScheme(context)
        else androidx.compose.material3.dynamicLightColorScheme(context)
    } else if (dark) androidx.compose.material3.darkColorScheme() else androidx.compose.material3.lightColorScheme()
    private val primary = palette.primary.toArgb()
    private val ink = palette.onSurface.toArgb()
    private var outline: RegionBorderView? = null
    private val handles = mutableMapOf<Edge, View>()
    private lateinit var panelParams: WindowManager.LayoutParams
    private var collapsed = false
    private val snapValues: MutableMap<Edge, EdgeSnap> = mutableMapOf()
    private val snapSwitches = mutableMapOf<Edge, Switch>()
    private val thresholdInputs = mutableMapOf<Edge, EditText>()
    private lateinit var panel: LinearLayout
    private var settingsSection: LinearLayout? = null
    private var settingsVisible = false
    private var stagedFullHeight = false
    private lateinit var leftInput: EditText
    private lateinit var topInput: EditText
    private lateinit var rightInput: EditText
    private lateinit var bottomInput: EditText
    private var syncing = false
    private var syncingThresholds = false

    val isVisible: Boolean get() = outline != null

    private fun windowParams() = WindowManager.LayoutParams().apply {
        type = windowType
        format = PixelFormat.TRANSLUCENT
        flags = WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED or
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
        gravity = Gravity.TOP or Gravity.LEFT
        width = WindowManager.LayoutParams.MATCH_PARENT
        height = WindowManager.LayoutParams.MATCH_PARENT
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            // Do not let the window be inset by the status/navigation bars: (0,0) must be
            // the physical top-left of the panel so region coordinates match the capture.
            setFitInsetsTypes(0)
            setFitInsetsSides(0)
        }
        softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN or
                WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN
    }

    fun show() {
        if (isVisible) return
        snapValues.clear()
        snapValues.putAll(RegionSnapSettings.load(context))
        stagedFullHeight = CaptureRegionStore.isFullHeightMode(context)
        val frame = CaptureRegionStore.fullFrame(context)
        val region = CaptureRegionStore.load(context)

        val border = RegionBorderView(context, Rect(region), frame) { snapValues[it] }
        outline = border
        border.onRegionChanged = { updated ->
            pushToInputs(updated)
            updateHandles(border)
        }
        collapsed = false
        settingsVisible = false
        panel = buildPanel(frame, border)
        panelParams = windowParams().apply {
            width = WindowManager.LayoutParams.WRAP_CONTENT
            height = WindowManager.LayoutParams.WRAP_CONTENT
            flags = flags or WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH
            x = (frame.width() - dp(240)) / 2
            y = frame.height() / 4
        }
        panel.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> clampPanel() }
        // The first tap makes this window focusable. Wait for the window manager
        // to grant focus before asking the keyboard to show for that same tap.
        panel.viewTreeObserver.addOnWindowFocusChangeListener { focused ->
            if (focused) panel.post {
                val input = panel.findFocus() as? EditText ?: return@post
                context.getSystemService(InputMethodManager::class.java)
                    ?.showSoftInput(input, InputMethodManager.SHOW_IMPLICIT)
            }
        }
        try {
            windowManager.addView(border, windowParams().apply {
                flags = flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
            })
            for (edge in Edge.entries) {
                val handle = createHandle(edge, border)
                handles[edge] = handle
                windowManager.addView(handle, handleParams(edge, border))
            }
            windowManager.addView(panel, panelParams)
        } catch (e: RuntimeException) {
            android.util.Log.w("RegionSelection", "Could not attach editor", e)
            hide()
        }
    }

    fun hide() {
        val border = outline ?: return
        outline = null
        for (view in handles.values + listOf(panel, border)) {
            runCatching { windowManager.removeView(view) }
        }
        handles.clear()
        onClosed()
    }

    private fun handleParams(edge: Edge, border: RegionBorderView) = windowParams().apply {
        val r = border.region
        val vertical = edge == Edge.LEFT || edge == Edge.RIGHT
        width = dp(if (vertical) 26 else 48)
        height = dp(if (vertical) 48 else 26)
        x = (when (edge) {
            Edge.LEFT -> r.left
            Edge.RIGHT -> r.right
            else -> r.centerX()
        } - width / 2).coerceIn(0, (border.frame.width() - width).coerceAtLeast(0))
        y = (when (edge) {
            Edge.TOP -> r.top
            Edge.BOTTOM -> r.bottom
            else -> r.centerY()
        } - height / 2).coerceIn(0, (border.frame.height() - height).coerceAtLeast(0))
    }

    private fun updateHandles(border: RegionBorderView) {
        if (outline !== border) return
        handles.forEach { (edge, view) -> windowManager.updateViewLayout(view, handleParams(edge, border)) }
    }

    private fun createHandle(edge: Edge, border: RegionBorderView): View {
        val vertical = edge == Edge.LEFT || edge == Edge.RIGHT
        return FrameLayout(context).apply {
            contentDescription = edge.title()
            addView(View(context).apply {
                background = GradientDrawable().apply {
                    cornerRadius = dp(6).toFloat()
                    setColor(primary)
                    setStroke(dp(1), Color.WHITE)
                }
            }, FrameLayout.LayoutParams(dp(if (vertical) 9 else 36), dp(if (vertical) 36 else 9), Gravity.CENTER))
            var down = 0f
            var origin = 0
            setOnTouchListener { _, event ->
                val finger = if (vertical) event.rawX else event.rawY
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        down = finger
                        origin = when (edge) {
                            Edge.LEFT -> border.region.left
                            Edge.RIGHT -> border.region.right
                            Edge.TOP -> border.region.top
                            Edge.BOTTOM -> border.region.bottom
                        }
                    }
                    MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP ->
                        border.moveEdge(edge, origin + (finger - down).toInt())
                }
                true
            }
        }
    }

    // Only take keyboard focus for an explicit text edit. An outside tap belongs
    // to the underlying app even while the editor's keyboard is open.
    private fun editingText(active: Boolean) {
        if (!isVisible || !panel.isAttachedToWindow) return
        val flag = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        val updated = if (active) panelParams.flags and flag.inv() else panelParams.flags or flag
        if (updated == panelParams.flags) return
        if (!active) {
            context.getSystemService(InputMethodManager::class.java)
                ?.hideSoftInputFromWindow(panel.windowToken, 0)
            panel.requestFocus()
        }
        panelParams.flags = updated
        windowManager.updateViewLayout(panel, panelParams)
    }

    private fun buildPanel(frame: Rect, border: RegionBorderView): LinearLayout {
        val panel = object : LinearLayout(context) {
            override fun dispatchTouchEvent(event: MotionEvent): Boolean {
                if (event.actionMasked == MotionEvent.ACTION_OUTSIDE) editingText(false)
                return super.dispatchTouchEvent(event)
            }
        }.apply {
            isFocusableInTouchMode = true
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(8), dp(14), dp(10))
            background = GradientDrawable().apply {
                cornerRadius = 28 * density
                setColor(palette.surfaceContainerHigh.toArgb())
                setStroke(dp(1), palette.outlineVariant.toArgb())
            }
        }

        // Header is the drag handle; the gear stays a working child button.
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val title = TextView(context).apply {
            text = localized("截图范围", "Capture area")
            textSize = 15f
            setTextColor(ink)
        }
        header.addView(title, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        val gear = android.widget.ImageButton(context).apply {
            setImageResource(com.enoogo.materiallong.R.drawable.ic_settings)
            imageTintList = android.content.res.ColorStateList.valueOf(primary)
            contentDescription = localized("截图设置", "Capture settings")
            setBackgroundColor(Color.TRANSPARENT)
            setOnClickListener { toggleSettings() }
        }
        header.addView(gear, LinearLayout.LayoutParams(dp(48), dp(48)))
        val fold = android.widget.ImageButton(context).apply {
            setImageResource(com.enoogo.materiallong.R.drawable.ic_chevron_down)
            imageTintList = android.content.res.ColorStateList.valueOf(primary)
            setBackgroundColor(Color.TRANSPARENT)
            rotation = 180f
            contentDescription = localized("收起", "Collapse")
            setOnClickListener {
                editingText(false)
                collapsed = !collapsed
                rotation = if (collapsed) 0f else 180f
                contentDescription = if (collapsed) localized("展开", "Expand") else localized("收起", "Collapse")
                val visibility = if (collapsed) View.GONE else View.VISIBLE
                gear.visibility = visibility
                for (i in 1 until panel.childCount) panel.getChildAt(i).visibility = visibility
                handles.values.forEach { it.visibility = visibility }
                title.layoutParams = LinearLayout.LayoutParams(if (collapsed) dp(100) else 0,
                    LinearLayout.LayoutParams.WRAP_CONTENT, if (collapsed) 0f else 1f)
            }
        }
        header.addView(fold, LinearLayout.LayoutParams(dp(48), dp(48)))
        makeDraggable(header)
        panel.addView(header)

        val topRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        topRow.addView(label(localized("左 / 上", "L / T")))
        leftInput = numberInput(border.region.left)
        topInput = numberInput(border.region.top)
        topRow.addView(leftInput, inputParams())
        topRow.addView(spacer(6))
        topRow.addView(topInput, inputParams())
        panel.addView(topRow)

        val bottomRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(4), 0, 0)
        }
        bottomRow.addView(label(localized("右 / 下", "R / B")))
        rightInput = numberInput(border.region.right)
        bottomInput = numberInput(border.region.bottom)
        bottomRow.addView(rightInput, inputParams())
        bottomRow.addView(spacer(6))
        bottomRow.addView(bottomInput, inputParams())
        panel.addView(bottomRow)

        val actions = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            setPadding(0, dp(6), 0, 0)
        }
        actions.addView(actionButton(localized("重置", "Reset")) {
            border.region.set(CaptureRegionStore.defaultFrame(context))
            border.invalidate()
            border.onRegionChanged?.invoke(border.region)
        })
        actions.addView(spacer(6))
        actions.addView(actionButton(localized("取消", "Cancel")) { hide() })
        actions.addView(spacer(6))
        actions.addView(actionButton(localized("完成", "Done")) {
            CaptureRegionStore.save(context, border.region)
            RegionSnapSettings.save(context, snapValues)
            CaptureRegionStore.setFullHeightMode(context, stagedFullHeight)
            Toast.makeText(context, localized("截图范围已保存", "Capture area saved"), Toast.LENGTH_SHORT).show()
            hide()
        })
        panel.addView(actions)

        listOf(leftInput, topInput, rightInput, bottomInput).forEach { input ->
            input.addTextChangedListener(simpleWatcher { if (!syncing) applyInputs(frame, border) })
        }
        return panel
    }

    private fun buildSettings(): LinearLayout {
        val section = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(8), 0, 0)
        }

        val table = TableLayout(context)
        val captionRow = TableRow(context)
        captionRow.addView(tableLabel(""), cellParams(48, 24))
        captionRow.addView(columnCaption(localized("吸附", "Snap")), cellParams(100, 24))
        captionRow.addView(columnCaption(localized("阈值", "Threshold")), cellParams(100, 24))
        table.addView(captionRow)

        val linkRow = TableRow(context)
        linkRow.addView(tableLabel(localized("联动", "Link")), cellParams(48, 40))
        val snapLink = linkCheckBox(localized("联动所有吸附开关", "Link all snap switches"))
        val thresholdLink = linkCheckBox(localized("联动所有阈值", "Link all snap thresholds"))
        snapLink.setOnCheckedChangeListener { _, checked ->
            if (checked) {
                val enabled = snapSwitches.values.firstOrNull()?.isChecked ?: false
                snapSwitches.values.forEach { it.isChecked = enabled }
            }
        }
        thresholdLink.setOnCheckedChangeListener { _, checked ->
            if (checked) {
                val value = thresholdInputs.values.firstOrNull()?.text?.toString() ?: ""
                syncingThresholds = true
                thresholdInputs.values.forEach { it.setText(value) }
                syncingThresholds = false
            }
        }
        linkRow.addView(centerInCell(snapLink), cellParams(100, 40))
        linkRow.addView(centerInCell(thresholdLink), cellParams(100, 40))
        table.addView(linkRow)

        Edge.entries.forEach { edge ->
            val row = TableRow(context)
            row.addView(tableLabel(edge.title()), cellParams(48, 44))
            val toggle = Switch(context).apply {
                text = ""
                gravity = Gravity.CENTER
                isChecked = snapValues[edge]?.enabled ?: false
                setOnCheckedChangeListener { _, checked ->
                    snapValues[edge] = (snapValues[edge] ?: EdgeSnap()).copy(enabled = checked)
                    if (snapLink.isChecked) {
                        Edge.entries.forEach { other ->
                            snapValues[other] = (snapValues[other] ?: EdgeSnap()).copy(enabled = checked)
                            snapSwitches[other]?.isChecked = checked
                        }
                    }
                }
            }
            snapSwitches[edge] = toggle
            row.addView(toggle, cellParams(100, 44))
            val threshold = EditText(context).apply {
                enableKeyboard(this)
                setTextColor(ink)
                setText((snapValues[edge]?.threshold ?: RegionSnapSettings.DEFAULT_THRESHOLD).toString())
                inputType = InputType.TYPE_CLASS_NUMBER
                textSize = 14f
                gravity = Gravity.CENTER
                includeFontPadding = false
                setPadding(dp(4), 0, dp(4), 0)
                background = fieldBackground()
                addTextChangedListener(simpleWatcher {
                    if (syncingThresholds) return@simpleWatcher
                    val value = text.toString().toIntOrNull() ?: return@simpleWatcher
                    snapValues[edge] = (snapValues[edge] ?: EdgeSnap()).copy(threshold = value)
                    // Editing a threshold implies intent to use it: turn this edge's snap on
                    // so the next drag previews the value immediately.
                    if (snapValues[edge]?.enabled != true) {
                        snapValues[edge] = snapValues[edge]!!.copy(enabled = true)
                        snapSwitches[edge]?.isChecked = true
                    }
                    if (thresholdLink.isChecked) {
                        syncingThresholds = true
                        Edge.entries.forEach { other ->
                            snapValues[other] = (snapValues[other] ?: EdgeSnap()).copy(threshold = value)
                            val input = thresholdInputs[other]
                            if (input != null && input !== this) input.setText(value.toString())
                        }
                        syncingThresholds = false
                    }
                })
            }
            thresholdInputs[edge] = threshold
            row.addView(threshold, cellParams(100, 40))
            table.addView(row)
        }
        section.addView(table)

        val fullHeightRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(6), 0, 0)
        }
        fullHeightRow.addView(TextView(context).apply {
            text = localized("首末屏补全", "Include top and bottom")
            textSize = 12f
            setTextColor(ink)
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        val fullHeightSwitch = Switch(context).apply {
            text = ""
            isChecked = stagedFullHeight
            setOnCheckedChangeListener { _, checked -> stagedFullHeight = checked }
        }
        fullHeightRow.addView(fullHeightSwitch, LinearLayout.LayoutParams(dp(72), dp(40)))
        section.addView(fullHeightRow)
        return section
    }

    /**
     * Rebuilds the settings block instead of flipping visibility: hiding and re-showing a
     * TableLayout inside a WRAP_CONTENT window can leave it measured at zero height on the
     * second pass. A fresh view is cheap here and always lays out correctly.
     */
    private fun toggleSettings() {
        settingsVisible = !settingsVisible
        settingsSection?.let { panel.removeView(it) }
        settingsSection = null
        snapSwitches.clear()
        thresholdInputs.clear()
        if (settingsVisible) {
            val section = buildSettings()
            settingsSection = section
            panel.addView(section, (panel.childCount - 1).coerceAtLeast(0))
        }
        panel.requestLayout()
        panel.post { clampPanel() }
    }

    private fun makeDraggable(handle: View) {
        var startX = 0f
        var startY = 0f
        var baseX = 0
        var baseY = 0
        handle.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startX = event.rawX
                    startY = event.rawY
                    baseX = panelParams.x
                    baseY = panelParams.y
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    clampPanel(baseX + (event.rawX - startX).toInt(), baseY + (event.rawY - startY).toInt())
                    true
                }
                else -> false
            }
        }
    }

    private fun clampPanel(x: Int = panelParams.x, y: Int = panelParams.y) {
        val frame = outline?.frame ?: return
        val left = x.coerceIn(0, (frame.width() - panel.width).coerceAtLeast(0))
        val top = y.coerceIn(0, (frame.height() - panel.height).coerceAtLeast(0))
        if (panelParams.x == left && panelParams.y == top) return
        panelParams.x = left
        panelParams.y = top
        windowManager.updateViewLayout(panel, panelParams)
    }

    private fun enableKeyboard(input: EditText) {
        input.setOnTouchListener { _, event ->
            if (event.actionMasked == MotionEvent.ACTION_DOWN) editingText(true)
            false
        }
    }

    private fun applyInputs(frame: Rect, border: RegionBorderView) {
        val left = leftInput.text.toString().toIntOrNull() ?: return
        val top = topInput.text.toString().toIntOrNull() ?: return
        val right = rightInput.text.toString().toIntOrNull() ?: return
        val bottom = bottomInput.text.toString().toIntOrNull() ?: return
        val updated = CaptureRegionStore.clamp(Rect(left, top, right, bottom), frame)
        border.region.set(updated)
        border.invalidate()
        updateHandles(border)
    }

    private fun pushToInputs(region: Rect) {
        syncing = true
        leftInput.setText(region.left.toString())
        topInput.setText(region.top.toString())
        rightInput.setText(region.right.toString())
        bottomInput.setText(region.bottom.toString())
        syncing = false
    }

    private fun numberInput(value: Int): EditText = EditText(context).apply {
        enableKeyboard(this)
        setTextColor(ink)
        setText(value.toString())
        inputType = InputType.TYPE_CLASS_NUMBER
        textSize = 13f
        gravity = Gravity.CENTER
        setSelectAllOnFocus(true)
        setPadding(dp(4), dp(4), dp(4), dp(4))
        background = fieldBackground()
    }

    private fun fieldBackground() = GradientDrawable().apply {
        cornerRadius = 8 * density
        setColor(palette.surface.toArgb())
        setStroke(dp(1), palette.outline.toArgb())
    }

    private fun actionButton(text: String, onClick: () -> Unit) = Button(context).apply {
        this.text = text
        isAllCaps = false
        textSize = 12f
        minHeight = dp(48)
        minWidth = dp(64)
        minimumWidth = dp(64)
        val confirm = text == localized("完成", "Done")
        setTextColor(if (confirm) palette.onPrimary.toArgb() else primary)
        background = GradientDrawable().apply {
            cornerRadius = 28 * density
            setColor(if (confirm) primary else palette.surfaceContainerHigh.toArgb())
        }
        setPadding(dp(10), dp(6), dp(10), dp(6))
        setOnClickListener { onClick() }
    }

    private fun label(text: String) = TextView(context).apply {
        this.text = text
        textSize = 12f
        setTextColor(ink)
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, 0, dp(6), 0)
    }

    private fun tableLabel(text: String) = TextView(context).apply {
        this.text = text
        textSize = 12f
        setTextColor(ink)
        gravity = Gravity.CENTER_VERTICAL
    }

    private fun cellParams(width: Int, height: Int) =
        TableRow.LayoutParams(dp(width), dp(height))

    private fun columnCaption(text: String) = TextView(context).apply {
        this.text = text
        textSize = 11f
        setTextColor(palette.onSurfaceVariant.toArgb())
        gravity = Gravity.CENTER
    }

    /** Text-free checkbox: centring the drawable keeps its midpoint on the Switch axis. */
    private fun linkCheckBox(description: String) = CheckBox(context).apply {
        text = ""
        contentDescription = description
        setPadding(0, 0, 0, 0)
    }

    /** CompoundButton ignores gravity for its box; centre the whole box inside the cell. */
    private fun centerInCell(view: View) = FrameLayout(context).apply {
        addView(view, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.CENTER
        ))
    }

    private fun inputParams() = LinearLayout.LayoutParams(dp(64), LinearLayout.LayoutParams.WRAP_CONTENT)

    private fun spacer(widthDp: Int) = View(context).apply {
        layoutParams = LinearLayout.LayoutParams(dp(widthDp), 1)
    }

    private fun simpleWatcher(onChanged: () -> Unit) = object : TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
        override fun afterTextChanged(s: Editable?) = onChanged()
    }

    private fun dp(value: Int) = (value * density).toInt()

    private fun Edge.title() = when (this) {
        Edge.TOP -> localized("上", "Top")
        Edge.BOTTOM -> localized("下", "Bottom")
        Edge.LEFT -> localized("左", "Left")
        Edge.RIGHT -> localized("右", "Right")
    }

    private class RegionBorderView(
        context: Context,
        val region: Rect,
        val frame: Rect,
        private val snapFor: (Edge) -> EdgeSnap?
    ) : View(context) {
        private val density = context.resources.displayMetrics.density
        private val paint = Paint().apply {
            color = Color.rgb(101, 90, 232)
            style = Paint.Style.STROKE
            strokeWidth = 2f * density
            isAntiAlias = false
        }
        private val rectF = RectF()
        var onRegionChanged: ((Rect) -> Unit)? = null

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            rectF.set(
                region.left + 0.5f,
                region.top + 0.5f,
                region.right - 0.5f,
                region.bottom - 0.5f
            )
            canvas.drawRect(rectF, paint)
        }

        fun moveEdge(edge: Edge, position: Int) {
            val minSize = CaptureRegionStore.MIN_SIZE_PX
            when (edge) {
                Edge.LEFT -> {
                    var value = position.coerceIn(frame.left, region.right - minSize)
                    val snap = snapFor(Edge.LEFT)
                    if (snap?.enabled == true && abs(value - frame.left) < snap.threshold) value = frame.left
                    region.left = value
                }
                Edge.RIGHT -> {
                    var value = position.coerceIn(region.left + minSize, frame.right)
                    val snap = snapFor(Edge.RIGHT)
                    if (snap?.enabled == true && abs(frame.right - value) < snap.threshold) value = frame.right
                    region.right = value
                }
                Edge.TOP -> {
                    var value = position.coerceIn(frame.top, region.bottom - minSize)
                    val snap = snapFor(Edge.TOP)
                    if (snap?.enabled == true && abs(value - frame.top) < snap.threshold) value = frame.top
                    region.top = value
                }
                Edge.BOTTOM -> {
                    var value = position.coerceIn(region.top + minSize, frame.bottom)
                    val snap = snapFor(Edge.BOTTOM)
                    if (snap?.enabled == true && abs(frame.bottom - value) < snap.threshold) value = frame.bottom
                    region.bottom = value
                }
            }
            invalidate()
            onRegionChanged?.invoke(region)
        }
    }
}
