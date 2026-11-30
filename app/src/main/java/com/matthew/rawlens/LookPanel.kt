// SPDX-FileCopyrightText: 2026 RawLens contributors
// SPDX-License-Identifier: GPL-3.0-or-later
package com.matthew.rawlens

import android.app.Dialog
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Viewfinder LOOK chip and its panel: exposure, tone, colour, the two Fujifilm-style
 * deepenings, the LUT in use and the JPEG output knobs, all over the existing preference
 * keys, so the panel and Settings → Photo can never disagree.
 *
 * A change previews while the finger is down ([RawCameraController.previewAgxLive]) and
 * commits on release, exactly like the settings page. Every commit writes the preference
 * keys the camera reads at the next shutter, so a saved JPEG carries what was framed.
 */
internal fun MainActivity.wireLookChips() {
    findViewById<View>(R.id.lookChip).setOnClickListener { chip ->
        chip.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        showLookPanel()
    }
    findViewById<View>(R.id.lutChip).setOnClickListener { chip ->
        chip.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        showLutDrawer()
    }
}

/** Photo mode only, and the chip shows whether anything away from neutral is active. */
internal fun MainActivity.updateLookChips() {
    val look = findViewById<TextView>(R.id.lookChip) ?: return
    val lut = findViewById<TextView>(R.id.lutChip) ?: return
    val shown = !isVideoMode
    findViewById<View>(R.id.lookChipRow)?.visibility = if (shown) View.VISIBLE else View.GONE
    (look as? RotatingContent)?.contentRotation = controlRotationDegrees
    (lut as? RotatingContent)?.contentRotation = controlRotationDegrees
    val settings = jpegOutputSettings()
    val active = settings.fujiColourChrome > 0f || settings.fujiColourFxBlue > 0f ||
        settings.shadowLift > 0f || settings.highlightRecovery > 0f ||
        settings.toneMapper != PhotoToneMapper.SIGMOID ||
        settings.photoLut != null || settings.displayP3
    look.text = "LOOK"
    look.isSelected = active
    look.setBackgroundResource(if (active) R.drawable.control_chip_active else R.drawable.control_chip)
    look.setTextColor(getColor(if (active) R.color.accent_dark else R.color.text_primary))
    val title = settings.photoLut?.title
    lut.text = if (title == null) "LUT" else "LUT · ${shortLutTitle(title)}"
    lut.isSelected = title != null
    lut.setBackgroundResource(if (title != null) R.drawable.control_chip_active else R.drawable.control_chip)
    lut.setTextColor(getColor(if (title != null) R.color.accent_dark else R.color.text_primary))
}

private fun shortLutTitle(title: String): String =
    if (title.length <= 10) title else title.take(9) + "…"

/** The panel's own persistence: every key the camera reads, written only after a commit lands. */
private fun MainActivity.persistLookSettings(settings: JpegOutputSettings) {
    lensPreferences().edit().apply {
        putBoolean(MainActivity.KEY_JPEG_ADAPTIVE_EXPOSURE, settings.adaptiveExposureAuto)
        putFloat(MainActivity.KEY_JPEG_ADAPTIVE_PROGRAM, settings.adaptiveExposureProgramStrength)
        putString(PhotoToneMapper.PREFERENCE_KEY, settings.toneMapper.name)
        putFloat(CameraToneBalance.KEY_SHADOW_LIFT, settings.shadowLift)
        putFloat(CameraToneBalance.KEY_HIGHLIGHT_RECOVERY, settings.highlightRecovery)
        putFloat(MainActivity.KEY_JPEG_HIGHLIGHT_HEADROOM, settings.highlightHeadroom)
        putFloat(MainActivity.KEY_JPEG_HIGHLIGHT_SHOULDER, settings.highlightShoulder)
        putBoolean(MainActivity.KEY_JPEG_DISPLAY_P3, settings.displayP3)
        putFloat(LookGradeShader.KEY_COLOUR_CHROME, settings.fujiColourChrome)
        putFloat(LookGradeShader.KEY_COLOUR_FX_BLUE, settings.fujiColourFxBlue)
        putFloat(WhiteBalanceShift.KEY_RED_CYAN, settings.wbShiftRedCyan)
        putFloat(WhiteBalanceShift.KEY_BLUE_YELLOW, settings.wbShiftBlueYellow)
        putBoolean(LookGradeShader.KEY_LUT_LINEAR, settings.photoLutLinear)
        putInt(MainActivity.KEY_JPEG_QUALITY, settings.jpegQuality)
        putBoolean(MainActivity.KEY_JPEG_ULTRA_HDR, settings.ultraHdr)
        settings.toneLook.save(this)
    }.apply()
    photoLuts.intensity = settings.lutIntensity
}

internal fun MainActivity.showLookPanel() {
    if (isVideoMode) return
    var current = jpegOutputSettings()
    val dialog = Dialog(this)
    val root = FrameLayout(this)
    val column = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
    }
    // Fixed header above a scrolling body: the close button never scrolls away.
    val panel = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setBackgroundResource(R.drawable.quick_panel)
        setPadding(dp(14), dp(4), dp(14), dp(4))
    }
    val scroller = ScrollView(this).apply {
        isFillViewport = false
        addView(column)
    }

    fun commit(next: JpegOutputSettings): Boolean {
        val resolved = next.resolvedForPlatform()
        if (!applyPhotoOutputSettings(resolved)) {
            setStatus("保存中，稍后再试")
            return false
        }
        persistLookSettings(resolved)
        current = resolved
        updateLookChips()
        return true
    }

    fun preview(next: JpegOutputSettings) = controller.previewAgxLive(next.resolvedForPlatform())

    fun section(title: String) {
        column.addView(TextView(this).apply {
            text = title
            textSize = 17f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(getColor(R.color.text_primary))
            setPadding(dp(4), dp(14), dp(4), dp(4))
        })
    }

    fun note(message: String) {
        column.addView(TextView(this).apply {
            text = message
            textSize = 11f
            setTextColor(getColor(R.color.text_secondary))
            setPadding(dp(4), dp(2), dp(4), dp(2))
        })
    }

    fun slider(
        title: String,
        maximum: Int,
        initial: Int,
        format: (Int) -> String,
        next: (JpegOutputSettings, Int) -> JpegOutputSettings,
    ) {
        var selected = initial.coerceIn(0, maximum)
        val label = TextView(this).apply {
            text = "$title ${format(selected)}"
            textSize = 13f
            setTextColor(getColor(R.color.text_primary))
            setPadding(dp(4), dp(6), dp(4), 0)
        }
        column.addView(label)
        column.addView(SettingsSlider(this).apply {
            max = maximum
            progress = selected
            setOnSettingsSliderChangeListener(object : SettingsSlider.OnSettingsSliderChangeListener {
                override fun onProgressChanged(bar: SettingsSlider, progress: Int, fromUser: Boolean) {
                    selected = progress
                    label.text = "$title ${format(selected)}"
                    if (fromUser) preview(next(current, selected))
                }

                override fun onStartTrackingTouch(bar: SettingsSlider) = Unit

                override fun onStopTrackingTouch(bar: SettingsSlider) {
                    if (!commit(next(current, selected))) {
                        selected = initial.coerceIn(0, maximum)
                        bar.progress = selected
                        label.text = "$title ${format(selected)}"
                        preview(current)
                    }
                }
            })
        }, LinearLayout.LayoutParams(-1, dp(40)))
    }

    fun toggle(title: String, checked: Boolean, next: (JpegOutputSettings, Boolean) -> JpegOutputSettings) {
        column.addView(SettingsSwitch(this).apply {
            text = title
            textSize = 13f
            isChecked = checked
            setOnCheckedChangeListener { button, enabled ->
                if (!commit(next(current, enabled))) button.isChecked = !enabled
            }
        })
    }

    fun chipBackground(active: Boolean) = GradientDrawable().apply {
        cornerRadius = dp(12).toFloat()
        setColor(getColor(if (active) R.color.accent_soft else R.color.surface_container))
        setStroke(dp(1), getColor(if (active) R.color.accent else R.color.outline))
    }

    /** A discrete look choice as one button; the group redraws its own highlight. */
    fun <T> choice(title: String, values: List<T>, selected: T, label: (T) -> String,
                   next: (JpegOutputSettings, T) -> JpegOutputSettings) {
        val buttons = mutableListOf<Pair<T, TextView>>()
        fun refresh(chosen: T) = buttons.forEach { (value, button) ->
            val active = value == chosen
            button.isSelected = active
            button.setTextColor(getColor(if (active) R.color.accent_dark else R.color.text_primary))
            button.background = chipBackground(active)
        }
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        for (value in values) {
            val button = TextView(this)
            button.apply {
                text = label(value)
                textSize = 12f
                gravity = Gravity.CENTER
                minimumHeight = dp(36)
                minWidth = dp(40)
                setPadding(dp(8), dp(4), dp(8), dp(4))
                isFocusable = true
                isClickable = true
                setOnClickListener {
                    if (button.isSelected) return@setOnClickListener
                    if (commit(next(current, value))) refresh(value)
                }
            }
            buttons += value to button
            row.addView(button, LinearLayout.LayoutParams(-2, dp(38)).apply { marginEnd = dp(6) })
        }
        refresh(selected)
        column.addView(TextView(this).apply {
            text = title
            textSize = 13f
            setTextColor(getColor(R.color.text_primary))
            setPadding(dp(4), dp(8), dp(4), dp(2))
        })
        column.addView(row)
    }

    fun actionButton(label: String, onClick: () -> Unit) = TextView(this).apply {
        text = label
        textSize = 13f
        gravity = Gravity.CENTER
        minimumHeight = dp(44)
        isFocusable = true
        setTextColor(getColor(R.color.accent))
        background = RippleDrawable(
            ColorStateList.valueOf(getColor(R.color.accent_soft)),
            GradientDrawable().apply {
                cornerRadius = dp(12).toFloat()
                setColor(getColor(R.color.surface_container))
            },
            null,
        )
        setOnClickListener { onClick() }
    }

    val header = LinearLayout(this)
    header.orientation = LinearLayout.HORIZONTAL
    header.gravity = Gravity.CENTER_VERTICAL
    header.addView(TextView(this).apply {
        text = "LOOK"
        textSize = 18f
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        setTextColor(getColor(R.color.text_primary))
        setPadding(dp(4), dp(6), dp(4), dp(6))
    }, LinearLayout.LayoutParams(0, -2, 1f))
    header.addView(actionButton("关闭") { dialog.dismiss() }, LinearLayout.LayoutParams(dp(76), dp(40)))
    panel.addView(header)
    panel.addView(scroller, LinearLayout.LayoutParams(-1, 0, 1f))

    section("曝光")
    val evRange = controller.manualControlRange(ManualControl.EXPOSURE_COMPENSATION)
    val evStep = controller.exposureCompensationStops(1) - controller.exposureCompensationStops(0)
    val evLabel = TextView(this).apply {
        textSize = 13f
        setTextColor(getColor(R.color.text_primary))
        gravity = Gravity.CENTER
        text = formatEvStops(controller.exposureCompensationStops(evRange?.current ?: 0L))
    }
    var evIndex = evRange?.current ?: 0L
    fun stepEv(direction: Int) {
        if (evStep <= 0f) return
        val limit = (2f / evStep).roundToInt()
        evIndex = (evIndex + direction).coerceIn(-limit.toLong(), limit.toLong())
        controller.setManualControl(ManualControl.EXPOSURE_COMPENSATION, evIndex)
        evLabel.text = formatEvStops(controller.exposureCompensationStops(evIndex))
    }
    column.addView(LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        addView(actionButton("−") { stepEv(-1) }, LinearLayout.LayoutParams(dp(56), dp(44)))
        addView(evLabel, LinearLayout.LayoutParams(0, dp(44), 1f))
        addView(actionButton("+") { stepEv(1) }, LinearLayout.LayoutParams(dp(56), dp(44)))
    })
    toggle("自适应曝光", current.adaptiveExposureAuto) { settings, on ->
        settings.copy(adaptiveExposureAuto = on)
    }
    slider("强度", 100, (current.adaptiveExposureProgramStrength * 100f).roundToInt(),
        { "${it}%" }) { settings, value ->
        settings.copy(adaptiveExposureProgramStrength = value / 100f)
    }

    section("影调")
    val mapperLabel = TextView(this).apply {
        textSize = 13f
        setTextColor(getColor(R.color.text_primary))
        text = "色调映射 ${current.toneMapper.label}"
        setPadding(dp(4), dp(6), dp(4), dp(2))
    }
    column.addView(mapperLabel)
    column.addView(actionButton("切换色调映射") {
        val selectable = PhotoToneMapper.selectable
        val next = selectable[(selectable.indexOf(current.toneMapper) + 1) % selectable.size]
        if (commit(current.copy(toneMapper = next))) mapperLabel.text = "色调映射 ${next.label}"
    }, LinearLayout.LayoutParams(-1, dp(44)))
    slider("阴影提亮", 40, (current.shadowLift * 100f).roundToInt(), { "${it}%" }) { settings, value ->
        settings.copy(shadowLift = value / 100f)
    }
    slider("高光恢复", 100, (current.highlightRecovery * 100f).roundToInt(), { "${it}%" }) { settings, value ->
        settings.copy(highlightRecovery = value / 100f)
    }
    slider("高光余量", 100, ((current.highlightHeadroom - 0.5f) * 100f).roundToInt(), { "${50 + it}%" }) { settings, value ->
        settings.copy(highlightHeadroom = 0.5f + value / 100f)
    }
    slider("高光肩部", 100, (current.highlightShoulder * 100f).roundToInt(), { "${it}%" }) { settings, value ->
        settings.copy(highlightShoulder = value / 100f)
    }

    section("色调")
    slider("对比度", 350, ((current.toneLook.sigmoidContrast - 0.5f) * 100f).roundToInt(),
        { "${50 + it}%" }) { settings, value ->
        settings.copy(toneLook = settings.toneLook.copy(sigmoidContrast = 0.5f + value / 100f))
    }
    slider("色彩浓度", 200, (current.toneLook.sigmoidColorfulness * 100f).roundToInt(),
        { "${it}%" }) { settings, value ->
        settings.copy(toneLook = settings.toneLook.copy(sigmoidColorfulness = value / 100f))
    }
    slider("色相保持", 100, (current.toneLook.sigmoidHue * 100f).roundToInt(), { "${it}%" }) { settings, value ->
        settings.copy(toneLook = settings.toneLook.copy(sigmoidHue = value / 100f))
    }
    slider("偏移", 200, (current.toneLook.sigmoidSkew * 100f + 100f).roundToInt(),
        { "${it - 100}" }) { settings, value ->
        settings.copy(toneLook = settings.toneLook.copy(sigmoidSkew = (value - 100) / 100f))
    }
    toggle("Display P3", current.displayP3) { settings, on -> settings.copy(displayP3 = on) }

    section("白平衡偏移")
    note("四向色盘：左右为红—青，上下为蓝—黄；拖动即时预览，松手保存。")
    val pad = WhiteBalanceShiftPad(this)
    pad.redCyan = current.wbShiftRedCyan
    pad.blueYellow = current.wbShiftBlueYellow
    val padValue = TextView(this).apply {
        text = wbShiftLabel(pad.redCyan, pad.blueYellow)
        textSize = 13f
        setTextColor(getColor(R.color.text_primary))
        gravity = Gravity.CENTER
        setPadding(dp(4), dp(4), dp(4), dp(2))
    }
    pad.onChanged = { r, b ->
        padValue.text = wbShiftLabel(r, b)
        preview(current.copy(wbShiftRedCyan = r, wbShiftBlueYellow = b))
    }
    pad.onSettled = {
        val next = current.copy(wbShiftRedCyan = pad.redCyan, wbShiftBlueYellow = pad.blueYellow)
        if (!commit(next)) {
            pad.redCyan = current.wbShiftRedCyan
            pad.blueYellow = current.wbShiftBlueYellow
            padValue.text = wbShiftLabel(pad.redCyan, pad.blueYellow)
            preview(current)
        }
    }
    column.addView(pad, LinearLayout.LayoutParams(dp(250), dp(250)).apply {
        gravity = Gravity.CENTER_HORIZONTAL
        topMargin = dp(4)
    })
    column.addView(padValue)
    val tintPref = lensPreferences().getFloat(ManualWhiteBalance.KEY_TINT, 0f)
    val tintLabel = TextView(this).apply {
        text = "白平衡微调（绿—品红） ${(tintPref * 100f).roundToInt()}"
        textSize = 13f
        setTextColor(getColor(R.color.text_primary))
        setPadding(dp(4), dp(10), dp(4), 0)
    }
    column.addView(tintLabel)
    column.addView(SettingsSlider(this).apply {
        max = 200
        progress = (tintPref * 100f).roundToInt() + 100
        setOnSettingsSliderChangeListener(object : SettingsSlider.OnSettingsSliderChangeListener {
            override fun onProgressChanged(bar: SettingsSlider, progress: Int, fromUser: Boolean) {
                tintLabel.text = "白平衡微调（绿—品红） ${progress - 100}"
                if (fromUser) controller.setManualWbTint((progress - 100) / 100f)
            }

            override fun onStartTrackingTouch(bar: SettingsSlider) = Unit

            override fun onStopTrackingTouch(bar: SettingsSlider) {
                lensPreferences().edit()
                    .putFloat(ManualWhiteBalance.KEY_TINT, ((bar.progress - 100) / 100f).coerceIn(-1f, 1f))
                    .apply()
                updateLookChips()
            }
        })
    }, LinearLayout.LayoutParams(-1, dp(40)))
    column.addView(actionButton("重置白平衡偏移") {
        pad.redCyan = 0f
        pad.blueYellow = 0f
        padValue.text = wbShiftLabel(0f, 0f)
        tintLabel.text = "白平衡微调（绿—品红） 0"
        controller.setManualWbTint(0f)
        lensPreferences().edit().putFloat(ManualWhiteBalance.KEY_TINT, 0f).apply()
        if (!commit(current.copy(wbShiftRedCyan = 0f, wbShiftBlueYellow = 0f))) {
            pad.redCyan = current.wbShiftRedCyan
            pad.blueYellow = current.wbShiftBlueYellow
            padValue.text = wbShiftLabel(pad.redCyan, pad.blueYellow)
            preview(current)
        }
    }, LinearLayout.LayoutParams(-1, dp(44)))

    section("富士")
    note("色彩加深：按色相与亮度加层次，暗部与中间调加深、高光保持，不做全局饱和度提升。")
    val fujiStops = listOf(0f, 0.5f, 1f, 1.5f, 2f, 2.5f, 3f)
    choice("色彩效果（暖，含绿）", fujiStops, current.fujiColourChrome,
        { if (it == 0f) "关" else formatStops(it) }) { settings, value ->
        settings.copy(fujiColourChrome = value)
    }
    choice("色彩FX蓝（冷）", fujiStops, current.fujiColourFxBlue,
        { if (it == 0f) "关" else formatStops(it) }) { settings, value ->
        settings.copy(fujiColourFxBlue = value)
    }

    section("风格")
    val lutTitle = TextView(this).apply {
        textSize = 13f
        setTextColor(getColor(R.color.text_primary))
        text = "LUT ${current.photoLut?.title ?: "关"}"
        setPadding(dp(4), dp(6), dp(4), dp(2))
    }
    column.addView(lutTitle)
    column.addView(LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        addView(actionButton("上一张") { cyclePhotoLut(-1) },
            LinearLayout.LayoutParams(0, dp(44), 1f).apply { marginEnd = dp(8) })
        addView(actionButton("下一张") { cyclePhotoLut(1) }, LinearLayout.LayoutParams(0, dp(44), 1f))
    })
    column.addView(actionButton("LUT 系列（分组挑选）…") {
        dialog.dismiss()
        showLutDrawer()
    }, LinearLayout.LayoutParams(-1, dp(44)))
    column.addView(actionButton("照片 LUT（系统列表 / 导入 / 调整）…") {
        dialog.dismiss()
        showPhotoLutSettings()
    }, LinearLayout.LayoutParams(-1, dp(44)).apply { topMargin = dp(6) })
    toggle("LUT 在线性阶段套用（色调映射前）", current.photoLutLinear) { settings, on ->
        settings.copy(photoLutLinear = on)
    }
    note("关（默认）：按显示 sRGB 输入，适合常规显示 LUT；开：把 LUT 放到色调映射前，适合给 log/线性做的 LUT，效果通常更接近后期。")
    slider("LUT 强度", 100, (current.lutIntensity * 100f).roundToInt(), { "${it}%" }) { settings, value ->
        settings.copy(lutIntensity = value / 100f)
    }

    section("画质")
    slider("JPEG 质量", 100, current.jpegQuality - 1, { "${it + 1}" }) { settings, value ->
        settings.copy(jpegQuality = value + 1)
    }
    toggle("Ultra HDR", current.ultraHdr) { settings, on -> settings.copy(ultraHdr = on) }
    column.addView(actionButton("更多照片设置（系统页面）…") {
        dialog.dismiss()
        showSettings(1)
    }, LinearLayout.LayoutParams(-1, dp(44)).apply { topMargin = dp(8) })

    root.addView(panel, FrameLayout.LayoutParams(-1, -1, Gravity.CENTER))
    dialog.setContentView(root)
    root.viewTreeObserver.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
        override fun onPreDraw(): Boolean {
            val quarterTurn = kotlin.math.abs(controlRotationDegrees.toInt() % 180) == 90
            val availableWidth = if (quarterTurn) root.height else root.width
            val availableHeight = if (quarterTurn) root.width else root.height
            val width = minOf(dp(420), availableWidth - dp(24)).coerceAtLeast(1)
            val height = minOf(dp(560), availableHeight - dp(24)).coerceAtLeast(1)
            panel.rotation = controlRotationDegrees
            if (panel.layoutParams.width != width || panel.layoutParams.height != height) {
                panel.layoutParams = FrameLayout.LayoutParams(width, height, Gravity.CENTER)
                return false
            }
            return true
        }
    })
    dialog.setOnDismissListener { preview(current); updateLookChips() }
    dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
    dialog.show()
    dialog.window?.setLayout(-1, -1)
    ForkLocalization.apply(dialog.window?.decorView)
}

/** One step through the LUTs of the current series (or the whole library). */
internal fun MainActivity.cyclePhotoLut(direction: Int) {
    val order = photoLutSeries.orderedIds(photoLuts)
    if (order.isEmpty()) {
        setStatus("没有导入 LUT")
        return
    }
    val index = order.indexOf(photoLuts.selected)
    val next = order[if (index < 0) 0 else Math.floorMod(index + direction, order.size)]
    if (applyPhotoLut(next)) setStatus("LUT · ${photoLuts.library.title(next)}")
}

private fun formatEvStops(stops: Float?): String =
    if (stops == null) "0.0 EV" else String.format(Locale.US, "%+.1f EV", stops)

/** Fuji-style steps: each axis reads -9..+9 at the rim. */
private fun wbShiftLabel(redCyan: Float, blueYellow: Float): String {
    fun axis(name: String, value: Float) =
        String.format(Locale.US, "%s %+d", name, Math.round(value * 9f))
    return "${axis("R/C", redCyan)} · ${axis("B/Y", blueYellow)}"
}

private fun formatStops(value: Float): String =
    if (value % 1f == 0f) value.toInt().toString() else String.format(Locale.US, "%.1f", value)
