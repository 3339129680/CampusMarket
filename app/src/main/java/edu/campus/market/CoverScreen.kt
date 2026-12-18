package edu.campus.market

import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.SeekBar
import android.widget.TextView
import kotlin.math.roundToInt

/** 两处入口共用选图和取景。仅在确认后交给各自的保存流程。 */
abstract class CoverScreen : Screen() {
    internal class PhotoDraft(val owner: String) {
        var avatar: Bitmap? = null
        var cover: Bitmap? = null
        var confirmed: CoverSelection? = null
        var editing: CoverSelection? = null
        var loading: Uri? = null
    }

    internal val draft by lazy {
        (lastNonConfigurationInstance as? PhotoDraft)?.takeIf { it.owner == session.user }
            ?: PhotoDraft(session.user)
    }
    private var editor: Dialog? = null

    protected abstract fun coverReading(busy: Boolean)
    protected abstract fun applyCover(bitmap: Bitmap)

    override fun onRetainNonConfigurationInstance(): Any = draft

    override fun onPostCreate(state: Bundle?) {
        super.onPostCreate(state)
        if (lastNonConfigurationInstance !is PhotoDraft) return
        draft.editing?.let { showCrop(it) } ?: draft.loading?.let { readCover(it) }
    }

    protected fun chooseCover() {
        if (draft.loading != null || editor != null) return
        val current = (v<ImageView>(R.id.cover).drawable as? BitmapDrawable)?.bitmap
        if (current == null) return openAlbum()
        AlertDialog.Builder(this).setTitle("主页背景")
            .setItems(arrayOf("调整背景位置", "从相册选择")) { _, index ->
                if (index == 0) {
                    val previous = draft.confirmed?.takeIf { draft.cover === current }
                    showCrop(if (previous == null) CoverSelection(current)
                        else CoverSelection(previous.source, previous.crop.copy()))
                } else openAlbum()
            }
            .setNegativeButton("取消", null).show()
    }

    @Suppress("DEPRECATION")
    protected fun openAlbum(requestCode: Int = 22) {
        try {
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE).setType("image/*"), requestCode)
        } catch (_: android.content.ActivityNotFoundException) {
            toast("未找到相册应用")
        }
    }

    @Deprecated("Activity result")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 22 && resultCode == Activity.RESULT_OK) data?.data?.let { readCover(it) }
    }

    private fun readCover(uri: Uri) {
        val token = session.token
        draft.loading = uri
        coverReading(true)
        submit(object : Job<Bitmap>() {
            override fun run() = readProfilePhoto(uri, 2048)

            override fun done(value: Bitmap) {
                draft.loading = null
                coverReading(false)
                if (session.token == token && !isDestroyed) showCrop(CoverSelection(value))
            }

            override fun failed(message: String) {
                draft.loading = null
                coverReading(false)
                toast("无法读取图片，请重新选择")
            }
        })
    }

    private fun showCrop(selection: CoverSelection) {
        val token = session.token
        val dialog = Dialog(this)
        editor = dialog
        draft.editing = selection
        dialog.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
        dialog.setContentView(R.layout.cover_editor)
        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        val preview = dialog.findViewById<CoverImage>(R.id.cropPreview)
        val slider = dialog.findViewById<SeekBar>(R.id.coverZoom)
        val percent = dialog.findViewById<TextView>(R.id.zoomLabel)
        val hint = dialog.findViewById<TextView>(R.id.cropHint)
        if (selection.crop.width >= selection.source.width - 1 &&
            selection.crop.height >= selection.source.height - 1) {
            hint.text = "用双指或滑杆放大图片，再拖动调整位置"
        }
        fun refresh() {
            val value = (selection.crop.zoom * 100).roundToInt()
            slider.progress = value
            percent.text = "$value%"
            preview.invalidate()
        }
        preview.edit(selection, ::refresh)
        slider.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar, value: Int, fromUser: Boolean) {
                if (!fromUser) return
                selection.crop.adjust(value / 100f)
                refresh()
            }
            override fun onStartTrackingTouch(bar: SeekBar) {}
            override fun onStopTrackingTouch(bar: SeekBar) {}
        })
        refresh()
        dialog.findViewById<View>(R.id.resetCrop).setOnClickListener {
            selection.crop.reset()
            refresh()
        }
        dialog.findViewById<View>(R.id.cancelCrop).setOnClickListener { dialog.cancel() }
        dialog.setOnCancelListener { draft.editing = null }
        dialog.setOnDismissListener { if (editor === dialog) editor = null }
        dialog.findViewById<TextView>(R.id.applyCrop).apply {
            text = if (this@CoverScreen is EditProfile) "完成" else "设为背景"
            setOnClickListener {
                dialog.dismiss()
                draft.editing = null
                if (token != session.token || draft.owner != session.user) return@setOnClickListener
                val bitmap = selection.render()
                draft.confirmed = selection
                draft.cover = bitmap
                applyCover(bitmap)
            }
        }
        dialog.show()
        val width = minOf(resources.displayMetrics.widthPixels - dp(24), dp(580))
        dialog.window?.setLayout(width, ViewGroup.LayoutParams.WRAP_CONTENT)
    }

    override fun onDestroy() {
        editor?.dismiss()
        editor = null
        super.onDestroy()
    }
}
