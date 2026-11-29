// SPDX-FileCopyrightText: 2026 RawLens contributors
// SPDX-License-Identifier: GPL-3.0-or-later
package com.matthew.rawlens

import android.app.Activity
import android.app.Dialog
import android.content.Intent
import android.content.res.ColorStateList
import android.provider.OpenableColumns
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewTreeObserver
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlin.math.roundToInt

internal const val PHOTO_LUT_BATCH_REQUEST = 0x504d

/**
 * LUT as a two-level drawer in the viewfinder: series first, then the LUTs of one series on a
 * horizontal slider that applies on release. Selection still goes through the existing
 * [PhotoLutSelection] / render entry; only the index, the series metadata and the UI are new.
 */
internal fun MainActivity.showLutDrawer() {
    if (isVideoMode) return
    val store = photoLutSeries
    val library = photoLuts.library
    lutPanel("LUT 系列") { column, dialog ->
        for (name in store.series()) {
            val ids = store.idsIn(name, library)
            val current = ids.firstOrNull { it == photoLuts.selected }?.let { library.title(it) }
            column.addView(lutSeriesRow(name, ids.size, current) {
                dialog.dismiss()
                showLutSeries(name)
            })
        }
        val ungrouped = store.idsIn(null, library)
        val currentUngrouped = ungrouped.firstOrNull { it == photoLuts.selected }?.let { library.title(it) }
        column.addView(lutSeriesRow(PhotoLutSeriesStore.UNGROUPED, ungrouped.size, currentUngrouped) {
            dialog.dismiss()
            showLutSeries(null)
        })
        column.addView(lutAction("新建系列…") { dialog.dismiss(); askNewLutSeries() })
        column.addView(lutAction("批量导入 .cube…") { dialog.dismiss(); askLutImportTarget() })
        column.addView(lutAction("关闭 LUT") {
            if (applyPhotoLut(EncodedVideoLutLibrary.OFF)) {
                dialog.dismiss()
                setStatus("LUT 关")
            }
        })
    }
}

/** Second level: every LUT of the series as a vertical, scrollable pick list. */
internal fun MainActivity.showLutSeries(series: String?) {
    val store = photoLutSeries
    val library = photoLuts.library
    val ids = store.idsIn(series, library)
    val title = series ?: PhotoLutSeriesStore.UNGROUPED
    lutPanel("$title · ${ids.size} 个") { column, dialog ->
        val name = TextView(this).apply {
            text = jpegOutputSettings().photoLut?.title ?: "不使用 LUT"
            textSize = 16f
            setTextColor(getColor(R.color.accent))
            gravity = Gravity.CENTER
            setPadding(dp(4), dp(4), dp(4), dp(8))
        }
        column.addView(name)

        val labels = LinkedHashMap<String, String>()
        labels[EncodedVideoLutLibrary.OFF] = "不使用 LUT"
        for (id in ids) labels[id] = library.title(id)
        val rows = LinkedHashMap<String, TextView>()
        fun restyle(selected: String) {
            rows.forEach { (id, row) ->
                val on = id == selected
                val base = labels[id] ?: id
                row.text = if (on) "✓ $base" else base
                row.setTextColor(getColor(if (on) R.color.accent else R.color.text_primary))
                row.background = lutRowBackground(on)
            }
        }
        fun pick(id: String) {
            if (id == photoLuts.selected) return
            if (!applyPhotoLut(id)) return
            name.text = jpegOutputSettings().photoLut?.title ?: "不使用 LUT"
            restyle(id)
            setStatus(if (id == EncodedVideoLutLibrary.OFF) "LUT 关" else "LUT · ${library.title(id)}")
        }
        for ((id, base) in labels) {
            val row = TextView(this).apply {
                text = base
                textSize = 14f
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(48)
                setPadding(dp(12), dp(6), dp(12), dp(6))
                isClickable = true
                isFocusable = true
                setOnClickListener { pick(id) }
            }
            rows[id] = row
            column.addView(row, LinearLayout.LayoutParams(-1, -2))
        }
        restyle(photoLuts.selected)

        var intensity = (jpegOutputSettings().lutIntensity * 100f).roundToInt()
        val intensityLabel = TextView(this).apply {
            text = "强度 $intensity%"
            textSize = 13f
            setTextColor(getColor(R.color.text_primary))
            setPadding(dp(4), dp(12), dp(4), 0)
        }
        column.addView(intensityLabel)
        column.addView(SettingsSlider(this).apply {
            max = 100
            progress = intensity
            setOnSettingsSliderChangeListener(object : SettingsSlider.OnSettingsSliderChangeListener {
                override fun onProgressChanged(bar: SettingsSlider, progress: Int, fromUser: Boolean) {
                    intensity = progress
                    intensityLabel.text = "强度 $intensity%"
                    if (fromUser) controller.previewAgxLive(
                        jpegOutputSettings().copy(lutIntensity = intensity / 100f).resolvedForPlatform()
                    )
                }

                override fun onStartTrackingTouch(bar: SettingsSlider) = Unit

                override fun onStopTrackingTouch(bar: SettingsSlider) {
                    commitLutIntensity(intensity)
                }
            })
        }, LinearLayout.LayoutParams(-1, dp(40)))

        val look = jpegOutputSettings().photoLut
        if (look != null) {
            column.addView(lutAction("调整当前 LUT（系统滑杆）…") {
                dialog.dismiss()
                showPhotoLutAdjustments(photoLuts.selected, look)
            })
        }
        column.addView(lutAction("回到上一级") { dialog.dismiss(); showLutDrawer() })
        column.addView(lutAction("管理 LUT（归类 / 改名）") { dialog.dismiss(); showLutManage(series) })
        column.addView(lutAction("批量导入到本系列…") {
            pendingLutSeries = series ?: PhotoLutSeriesStore.UNGROUPED
            launchLutBatchPicker()
        })
        if (series != null) {
            column.addView(lutAction("删除系列（保留文件）") {
                store.delete(series)
                dialog.dismiss()
                setStatus("已删除系列 $series · LUT 留在未分组")
                updateLookChips()
                showLutDrawer()
            })
        }
    }
}

/** Row background for the selected / unselected list entries. */
private fun MainActivity.lutRowBackground(selected: Boolean): GradientDrawable = GradientDrawable().apply {
    cornerRadius = dp(10).toFloat()
    setColor(getColor(if (selected) R.color.accent_soft else R.color.surface_container))
    setStroke(dp(1), getColor(if (selected) R.color.accent else R.color.outline))
}

/** Picks and applies one LUT through the render entry the settings page already uses. */
internal fun MainActivity.applyPhotoLut(id: String): Boolean {
    if (id == EncodedVideoLutLibrary.OFF) {
        if (!applyPhotoOutputSettings(jpegOutputSettings().copy(photoLut = null))) {
            setStatus("保存中，稍后再试")
            return false
        }
        photoLuts.commit(EncodedVideoLutLibrary.OFF, null)
        updateLookChips()
        return true
    }
    val cube = runCatching { photoLuts.library.load(id) }.onFailure {
        setStatus("LUT 读取失败：${it.message.orEmpty()}")
    }.getOrNull() ?: return false
    val look = photoLuts.look(id, cube)
    if (!applyPhotoOutputSettings(jpegOutputSettings().copy(photoLut = look))) {
        setStatus("保存中，稍后再试")
        return false
    }
    photoLuts.commit(id, look)
    updateLookChips()
    return true
}

private fun MainActivity.commitLutIntensity(percent: Int) {
    val value = (percent / 100f).coerceIn(0f, 1f)
    if (!applyPhotoOutputSettings(jpegOutputSettings().copy(lutIntensity = value))) {
        setStatus("保存中，稍后再试")
        controller.previewAgxLive(jpegOutputSettings().resolvedForPlatform())
        return
    }
    photoLuts.intensity = value
    updateLookChips()
}

/** Multi-select over every LUT in the library; moves in one go, renames / deletes the series. */
private fun MainActivity.showLutManage(series: String?) {
    val store = photoLutSeries
    val library = photoLuts.library
    val ids = library.entries().map { it.name }
    val checked = HashSet<String>()
    lutPanel("管理 LUT") { column, dialog ->
        if (ids.isEmpty()) column.addView(lutNote("还没有导入 LUT。"))
        for (id in ids) {
            val group = store.seriesOf(id) ?: PhotoLutSeriesStore.UNGROUPED
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(48)
                setBackgroundColor(0)
                isFocusable = true
                isClickable = true
                setOnClickListener {
                    if (id in checked) checked.remove(id) else checked.add(id)
                    refreshLutRow(this, id in checked)
                }
                refreshLutRow(this, false)
            }
            row.addView(TextView(this).apply {
                text = "${library.title(id)}\n$group"
                textSize = 13f
                setTextColor(getColor(R.color.text_primary))
                setPadding(0, dp(4), dp(8), dp(4))
            }, LinearLayout.LayoutParams(0, -2, 1f))
            column.addView(row)
        }
        column.addView(lutAction("移入系列…") {
            if (checked.isEmpty()) { setStatus("先选择要移动的 LUT"); return@lutAction }
            dialog.dismiss()
            askLutMoveTarget(checked.toList(), series)
        })
        if (series != null) {
            column.addView(lutAction("重命名系列「$series」…") {
                dialog.dismiss()
                askLutSeriesRename(series)
            })
        }
        column.addView(lutAction("删除所选 LUT（文件）…") {
            if (checked.isEmpty()) {
                setStatus("先选择要删除的 LUT")
                return@lutAction
            }
            dialog.dismiss()
            confirmDeleteLuts(checked.toList(), series)
        })
        column.addView(lutAction("新建系列…") { dialog.dismiss(); askNewLutSeries() })
        column.addView(lutAction("返回") { dialog.dismiss(); showLutSeries(series) })
    }
}

/** Display name for an import failure: the picker's document URI is not readable on its own. */
private fun MainActivity.lutFileName(uri: android.net.Uri): String = runCatching {
    contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
        if (cursor.moveToFirst()) cursor.getString(0) else null
    }
}.getOrNull() ?: uri.lastPathSegment.orEmpty()

/** Batch import: SAf multi-select, then one series for the whole batch. */
private fun MainActivity.askLutImportTarget() {
    val store = photoLutSeries
    val options = listOf(PhotoLutSeriesStore.UNGROUPED) + store.series()
    RawLensDialogBuilder(this).setTitle("导入到哪个系列")
        .setItems(options.toTypedArray()) { dialog, which ->
            pendingLutSeries = options[which]
            dialog.dismiss()
            launchLutBatchPicker()
        }
        .setNeutralButton("新建系列…") { _, _ ->
            askNewLutSeries { name -> pendingLutSeries = name; launchLutBatchPicker() }
        }
        .setNegativeButton("取消", null)
        .show()
}

private fun MainActivity.launchLutBatchPicker() {
    @Suppress("DEPRECATION")
    startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
        type = "*/*"
        addCategory(Intent.CATEGORY_OPENABLE)
        putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }, PHOTO_LUT_BATCH_REQUEST)
}

internal fun MainActivity.handlePhotoLutBatchResult(resultCode: Int, data: Intent?) {
    if (resultCode != Activity.RESULT_OK) return
    val uris = data?.clipData?.let { clip -> (0 until clip.itemCount).map { clip.getItemAt(it).uri } }
        ?: listOfNotNull(data?.data)
    if (uris.isEmpty()) return
    val series = pendingLutSeries
    pendingLutSeries = null
    val library = photoLuts.library
    Thread({
        val imported = mutableListOf<String>()
        val failures = mutableListOf<String>()
        for (uri in uris) {
            runCatching { library.import(uri, selectForVideo = false) }
                .onSuccess { (id, _) -> imported += id }
                .onFailure { failures += "${lutFileName(uri)}: ${it.message.orEmpty()}" }
        }
        if (imported.isNotEmpty() && series != null && series != PhotoLutSeriesStore.UNGROUPED) {
            photoLutSeries.move(imported, series)
        }
        runOnUiThread {
            if (isFinishing || isDestroyed) return@runOnUiThread
            updateLookChips()
            setStatus("LUT 导入 ${imported.size} 个" + if (failures.isEmpty()) "" else " · 失败 ${failures.size}")
            if (failures.isNotEmpty()) {
                RawLensDialogBuilder(this).setTitle("部分 LUT 导入失败")
                    .setMessage(failures.joinToString("\n"))
                    .setPositiveButton("确定", null).show()
            }
            when {
                series == null -> Unit
                series == PhotoLutSeriesStore.UNGROUPED -> showLutSeries(null)
                else -> showLutSeries(series)
            }
        }
    }, "PhotoLutBatchImport").start()
}

private fun MainActivity.askNewLutSeries(afterCreate: (String) -> Unit = { showLutDrawer() }) {
    val input = EditText(this).apply {
        hint = "系列名称"
        setSingleLine()
    }
    RawLensDialogBuilder(this).setTitle("新建 LUT 系列")
        .setView(input)
        .setPositiveButton("创建") { _, _ ->
            val name = input.text.toString()
            if (photoLutSeries.create(name)) {
                setStatus("已新建系列 $name")
                afterCreate(name.trim())
            } else {
                setStatus("系列名为空或已存在")
            }
        }
        .setNegativeButton("取消", null)
        .show()
}

private fun MainActivity.askLutSeriesRename(series: String) {
    val input = EditText(this).apply {
        setText(series)
        setSelection(series.length)
        setSingleLine()
    }
    RawLensDialogBuilder(this).setTitle("重命名系列")
        .setView(input)
        .setPositiveButton("保存") { _, _ ->
            val name = input.text.toString()
            if (photoLutSeries.rename(series, name)) {
                setStatus("系列已改为 $name")
                updateLookChips()
                showLutSeries(name)
            } else {
                setStatus("系列名为空或已存在")
            }
        }
        .setNegativeButton("取消", null)
        .show()
}

/** Removes the files for real (the same library backs photo and video), then cleans grouping. */
private fun MainActivity.confirmDeleteLuts(ids: List<String>, from: String?) {
    val library = photoLuts.library
    RawLensDialogBuilder(this).setTitle("删除 ${ids.size} 个 LUT？")
        .setMessage(
            ids.joinToString("\n") { library.title(it) } +
                "\n\n文件会从共享 LUT 库删除（照片与视频都不再可用），系列分组同时清理。"
        )
        .setPositiveButton("删除") { _, _ ->
            val removed = mutableListOf<String>()
            val failed = mutableListOf<String>()
            for (id in ids) {
                runCatching { library.remove(id) }
                    .onSuccess { removed += id }
                    .onFailure { failed += library.title(id) }
            }
            if (removed.isNotEmpty()) {
                photoLutSeries.detach(removed)
                if (photoLuts.selected in removed) {
                    photoLuts.commit(EncodedVideoLutLibrary.OFF, null)
                    applyPhotoOutputSettings(jpegOutputSettings().copy(photoLut = null))
                }
            }
            setStatus(
                "已删除 ${removed.size} 个 LUT" + if (failed.isEmpty()) "" else " · 失败 ${failed.size}"
            )
            updateLookChips()
            showLutManage(from)
        }
        .setNegativeButton("取消", null)
        .show()
}

private fun MainActivity.askLutMoveTarget(ids: List<String>, from: String?) {
    val options = listOf(PhotoLutSeriesStore.UNGROUPED) + photoLutSeries.series()
    RawLensDialogBuilder(this).setTitle("移到哪个系列（${ids.size} 个）")
        .setItems(options.toTypedArray()) { dialog, which ->
            val target = options[which]
            if (target == PhotoLutSeriesStore.UNGROUPED) photoLutSeries.detach(ids)
            else photoLutSeries.move(ids, target)
            dialog.dismiss()
            updateLookChips()
            setStatus("已移到 $target")
            showLutManage(from)
        }
        .setNegativeButton("取消", null)
        .show()
}

private fun MainActivity.refreshLutRow(row: LinearLayout, checked: Boolean) {
    val shape = GradientDrawable().apply {
        cornerRadius = dp(10).toFloat()
        setColor(getColor(if (checked) R.color.accent_soft else R.color.surface_container))
        setStroke(dp(1), getColor(if (checked) R.color.accent else R.color.outline))
    }
    row.background = RippleDrawable(ColorStateList.valueOf(getColor(R.color.accent_soft)), shape, null)
    row.isSelected = checked
}

private fun MainActivity.lutSeriesRow(
    name: String,
    count: Int,
    current: String?,
    onClick: () -> Unit,
): View {
    val row = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        minimumHeight = dp(56)
        isFocusable = true
        isClickable = true
        setPadding(dp(14), dp(8), dp(14), dp(8))
        setOnClickListener { onClick() }
        background = RippleDrawable(
            ColorStateList.valueOf(getColor(R.color.accent_soft)),
            GradientDrawable().apply {
                cornerRadius = dp(12).toFloat()
                setColor(getColor(R.color.surface_container))
            },
            null,
        )
    }
    row.addView(TextView(this).apply {
        text = "$name · $count"
        textSize = 15f
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        setTextColor(getColor(R.color.text_primary))
    })
    if (current != null) row.addView(TextView(this).apply {
        text = "当前 $current"
        textSize = 12f
        setTextColor(getColor(R.color.accent))
        setPadding(0, dp(2), 0, dp(2))
    })
    row.layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(6) }
    return row
}

private fun MainActivity.lutAction(label: String, onClick: () -> Unit): TextView = TextView(this).apply {
    text = label
    textSize = 14f
    gravity = Gravity.CENTER
    minimumHeight = dp(46)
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
    layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) }
}

private fun MainActivity.lutNote(message: String): TextView = TextView(this).apply {
    text = message
    textSize = 12f
    setTextColor(getColor(R.color.text_secondary))
    setPadding(dp(4), dp(6), dp(4), dp(6))
}

/** Semi-transparent panel, rotated with the camera activity; content scrolls. */
private fun MainActivity.lutPanel(title: String, build: (LinearLayout, Dialog) -> Unit): Dialog {
    val dialog = Dialog(this)
    val root = FrameLayout(this)
    val column = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
    }
    val panel = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setBackgroundResource(R.drawable.quick_panel)
        setPadding(dp(14), dp(8), dp(14), dp(8))
    }
    val scroller = ScrollView(this).apply {
        isFillViewport = false
        addView(column)
    }
    val header = LinearLayout(this)
    header.orientation = LinearLayout.HORIZONTAL
    header.gravity = Gravity.CENTER_VERTICAL
    header.addView(TextView(this).apply {
        text = title
        textSize = 18f
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        setTextColor(getColor(R.color.text_primary))
        setPadding(dp(4), dp(4), dp(4), dp(8))
    }, LinearLayout.LayoutParams(0, -2, 1f))
    header.addView(TextView(this).apply {
        text = "关闭"
        textSize = 14f
        gravity = Gravity.CENTER
        minimumHeight = dp(44)
        minWidth = dp(64)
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
        setOnClickListener { dialog.dismiss() }
    }, LinearLayout.LayoutParams(-2, dp(44)))
    panel.addView(header)
    panel.addView(scroller, LinearLayout.LayoutParams(-1, 0, 1f))
    build(column, dialog)
    root.addView(panel, FrameLayout.LayoutParams(-1, -1, Gravity.CENTER))
    dialog.setContentView(root)
    root.viewTreeObserver.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
        override fun onPreDraw(): Boolean {
            val quarterTurn = kotlin.math.abs(controlRotationDegrees.toInt() % 180) == 90
            val availableWidth = if (quarterTurn) root.height else root.width
            val availableHeight = if (quarterTurn) root.width else root.height
            val width = minOf(dp(400), availableWidth - dp(24)).coerceAtLeast(1)
            val height = minOf(dp(600), availableHeight - dp(24)).coerceAtLeast(1)
            panel.rotation = controlRotationDegrees
            if (panel.layoutParams.width != width || panel.layoutParams.height != height) {
                panel.layoutParams = FrameLayout.LayoutParams(width, height, Gravity.CENTER)
                return false
            }
            return true
        }
    })
    dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
    dialog.show()
    dialog.window?.setLayout(-1, -1)
    ForkLocalization.apply(dialog.window?.decorView)
    return dialog
}
