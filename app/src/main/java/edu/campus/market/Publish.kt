package edu.campus.market

import android.app.Activity
import android.app.AlertDialog
import android.content.DialogInterface
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import android.text.Editable
import android.text.InputFilter
import android.text.TextWatcher
import android.util.Base64
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID

class Publish : Screen() {
    private val original: Good? by lazy { if (intent.hasExtra("good")) item() else null }
    private val draft: SharedPreferences by lazy {
        getSharedPreferences("draft-" + session.user + (if (original == null) "" else "-edit-" + original!!.id), MODE_PRIVATE)
    }
    private val prefix: String by lazy { "draft-" + session.user.toByteArray().joinToString("") { "%02x".format(it) } }
    private val pictures = ArrayList<String>()
    private val catalogStore by lazy { getSharedPreferences("publish_catalog", MODE_PRIVATE) }
    private var catalog = Api.cachedCatalog
    private var categoryId = ""
    private var catalogRequested = false
    private var catalogLoading = false
    private var catalogFailed = false
    private val values = linkedMapOf<String,List<String>>()
    private var quality = ""
    private var shipping = 1
    private var area = "本校"
    private var requestKey = ""
    private var revision = 0
    private var submitting = false
    private fun draftPictures() = gson.fromJson(draft.getString("pictures", "[]"), Array<String>::class.java).toSet()

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        setContentView(R.layout.publish)
        configureForm()
        v<View>(R.id.back).setOnClickListener(object : View.OnClickListener {
            override fun onClick(view: View?) {
                if (!submitting) finish()
            }
        })
        v<TextView>(R.id.post).setOnClickListener(object : View.OnClickListener {
            override fun onClick(view: View?) {
                submit()
            }
        })
        v<TextView>(R.id.save).setOnClickListener(object : View.OnClickListener {
            override fun onClick(view: View?) {
                if (pictures.isEmpty() && listOf(R.id.listingText, R.id.price).all {
                        v<EditText>(it).text.isBlank()
                    }) {
                    notice(v(R.id.publishStatus), "先添加图片或填写商品信息，再存草稿")
                    return
                }
                saveDraft()
                toast("草稿已保存，下次打开可继续编辑")
                finish()
            }
        })
        v<View>(R.id.album).setOnClickListener(object : View.OnClickListener {
            override fun onClick(view: View?) {
                if (pictures.size >= 6) {
                    toast("最多六张图片")
                    return
                }
                try {
                    val intent = Intent(Intent.ACTION_OPEN_DOCUMENT)
                    intent.addCategory(Intent.CATEGORY_OPENABLE)
                    intent.type = "image/*"
                    intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                    startActivityForResult(intent, 11)
                } catch (e: Exception) {
                    toast("未找到相册应用")
                }
            }
        })
        v<View>(R.id.camera).setOnClickListener(object : View.OnClickListener {
            override fun onClick(view: View?) {
                if (pictures.size >= 6) {
                    toast("最多六张图片")
                    return
                }
                if (checkSelfPermission(android.Manifest.permission.CAMERA) == android.content.pm.PackageManager.PERMISSION_GRANTED) {
                    openCamera()
                } else {
                    requestPermissions(arrayOf(android.Manifest.permission.CAMERA), 12)
                }
            }
        })
        val good = original
        if (good != null) {
            v<TextView>(R.id.heading).text = "编辑闲置"
            v<TextView>(R.id.post).text = "保存"
        }
        revision = good?.revision ?: 0
        // 旧版本的自动草稿仅在“草稿”列表主动打开，避免把未保存的内容带进新发布页。
        val snapshot = state?.getBundle("form") ?: Bundle().apply {
            if ((draft.getBoolean("manual", false) || intent.getBooleanExtra("resumeDraft", false)) &&
                (good == null || draft.getInt("revision", -1) == revision)) {
                for ((key, value) in draft.all) when (value) {
                    is String -> putString(key, value)
                    is Int -> putInt(key, value)
                }
            }
        }
        requestKey = snapshot.getString("requestKey") ?: UUID.randomUUID().toString()
        val title = snapshot.getString("title") ?: good?.title.orEmpty()
        val description = snapshot.getString("description") ?: good?.description.orEmpty()
        val price = snapshot.getString("price") ?: good?.let { money(it.price) }.orEmpty()
        v<EditText>(R.id.listingText).setText(snapshot.getString("content") ?: ListingText(title, description).combined())
        v<EditText>(R.id.price).setText(price)
        categoryId = snapshot.getString("categoryId") ?: good?.categoryId ?: intent.getStringExtra("categoryId").orEmpty()
        if (catalog.isEmpty()) {
            catalog = runCatching {
                gson.fromJson(catalogStore.getString("tree", "[]"), Array<CategoryNode>::class.java).toList()
            }.getOrDefault(emptyList())
        }
        quality = (snapshot.getString("quality") ?: good?.quality).orEmpty().takeIf {it in qualities}.orEmpty()
        shipping = snapshot.getInt("shipping", good?.shipping ?: 1)
        area = snapshot.getString("area") ?: good?.area ?: "本校"
        values.putAll(attributes(snapshot.getString("attributes") ?: good?.attributesJson))
        for((key, inherited) in listOf("work" to good?.work, "role" to good?.role)) {
            (snapshot.getString(key) ?: inherited)?.takeIf {it.isNotBlank()}?.let {values.putIfAbsent(key,listOf(it))}
        }
        val stored = snapshot.getString("pictures")
        if (stored != null) {
            val array = gson.fromJson(stored, Array<String>::class.java)
            pictures.addAll(array.filter {
                if(it.toIntOrNull()!=null) good!=null && it.toInt() in 0 until good.photoCount.coerceAtLeast(1)
                else it.startsWith(prefix) && File(filesDir,it).isFile
            }.take(6-pictures.size.coerceAtMost(6)))
        } else if (good != null) {
            for (i in 0 until good.photoCount.coerceAtLeast(1)) pictures.add(i.toString())
        }
        if (state == null && snapshot.containsKey("title") && (pictures.isNotEmpty() || title.isNotBlank() ||
                description.isNotBlank() || price.isNotBlank())) {
            notice(v(R.id.publishStatus), "已恢复上次的草稿")
        }
        v<TextView>(R.id.allCategories).setOnClickListener { showCategories() }
        bindDelivery()
        renderPhotos()
    }

    private fun configureForm() {
        val width = resources.configuration.screenWidthDp.coerceAtMost(620)
        if (resources.configuration.screenWidthDp > width) {
            v<View>(R.id.publishRoot).layoutParams.width = dp(width)
        }
        val heading = v<TextView>(R.id.heading)
        v<AdaptivePair>(R.id.publishToolbar).flexibleFirstMin =
            dp(50) + heading.paint.measureText(heading.text.toString()).toInt()
        val postcards = v<View>(R.id.postcards)
        val scale = resources.configuration.fontScale
        if (width - 206 < 102 * scale) {
            postcards.visibility = View.GONE
        } else if (width < 380 || scale >= 1.4f) {
            postcards.layoutParams.width = dp(54)
            postcards.layoutParams.height = dp(58)
        }
        for (id in listOf(R.id.shipping, R.id.areaChoice)) {
            val row = v<AdaptivePair>(id)
            val label = row.getChildAt(0) as TextView
            row.flexibleFirstMin = label.compoundPaddingStart + label.paint.measureText(label.text.toString()).toInt() + dp(2)
        }
        val price = v<EditText>(R.id.price)
        price.maxWidth = dp((width - 64) / 2)
        v<View>(R.id.priceRow).setOnClickListener { focusField(price) }
        val content = v<EditText>(R.id.listingText)
        val counter = v<TextView>(R.id.textCount)
        val watcher = object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                val text = content.text.toString().trim()
                val excess = ListingText.fromInput(text).description.length - 800
                counter.text = if (excess > 0) "超出 ${excess} 字" else "${text.codePointCount(0, text.length)} 字"
                counter.setTextColor(getColor(if (excess > 0) R.color.price else R.color.sub))
                if (!submitting) notice(v(R.id.publishStatus), null)
            }
        }
        content.addTextChangedListener(watcher)
        price.addTextChangedListener(watcher)
    }

    private fun focusField(field: EditText) {
        field.requestFocus()
        field.setSelection(field.length())
        field.post {
            getSystemService(android.view.inputmethod.InputMethodManager::class.java)
                .showSoftInput(field, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)
        }
    }

    private fun bindDelivery() {
        val options = arrayOf("校内自提", "包邮")
        val shippingText = v<TextView>(R.id.shippingValue)
        val areaText = v<TextView>(R.id.areaChoiceValue)
        shipping = shipping.coerceIn(options.indices)
        shippingText.text = options[shipping]
        areaText.text = area
        v<View>(R.id.shipping).setOnClickListener {
            AlertDialog.Builder(this).setTitle("交付方式")
                .setSingleChoiceItems(options, shipping) { dialog, choice ->
                    shipping = choice
                    shippingText.text = options[choice]
                    dialog.dismiss()
                }.setNegativeButton("取消", null).show()
        }
        v<View>(R.id.areaChoice).setOnClickListener {
            AlertDialog.Builder(this).setTitle("所在校区")
                .setSingleChoiceItems(areas.toTypedArray(), areas.indexOf(area)) { dialog, choice ->
                    area = areas[choice]
                    areaText.text = area
                    dialog.dismiss()
                }.setNegativeButton("取消", null).show()
        }
    }

    private fun loadCatalog() {
        if(catalogLoading) return
        catalogRequested=true
        catalogLoading=true
        catalogFailed=false
        refreshCategoryNotice()
        submit(object : Job<List<CategoryNode>>() {
            override fun run()=Api.catalog(session.token)
            override fun done(value:List<CategoryNode>) {
                catalogLoading=false
                catalogStore.edit().putString("tree", gson.toJson(value)).apply()
                if (catalog != value) {
                    catalog = value
                    renderCategory()
                } else {
                    refreshCategoryNotice()
                }
            }
            override fun failed(message:String) {
                catalogLoading=false
                catalogFailed=true
                refreshCategoryNotice()
            }
        })
    }

    private fun refreshCategoryNotice() {
        val text=when {
            catalogFailed -> "分类刷新失败，点击重试"
            catalogLoading && catalog.isEmpty() -> "正在加载分类…"
            catalog.isEmpty() -> "暂无可用分类"
            else -> null
        }
        notice(v(R.id.catalogStatus),text,if(catalogFailed) ::loadCatalog else null)
    }

    private fun productTypes() = catalog.filter { it.parent.isNotEmpty() && !it.id.endsWith("-unsorted") }

    private fun chooseType(id: String) {
        if (id == categoryId) return
        notice(v(R.id.publishStatus), null)
        categoryId = id
        renderCategory()
        reveal(v(R.id.categoryFields))
    }

    private fun showCategories() {
        val options = productTypes().groupBy { it.parent }
        val list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), dp(12))
        }
        val dialog = AlertDialog.Builder(this).setTitle("选择商品分类")
            .setView(android.widget.ScrollView(this).apply { addView(list) })
            .setNegativeButton("取消", null).create()
        for (group in catalog.filter { it.parent.isEmpty() }) {
            val types = options[group.id] ?: continue
            addFieldLabel(list, group.name)
            for (type in types) {
                list.addView(TextView(this).apply {
                    isSelected = type.id == categoryId
                    text = if (isSelected) type.name + "  ✓" else type.name
                    textSize = 16f
                    gravity = Gravity.CENTER_VERTICAL
                    minHeight = dp(48)
                    setPadding(dp(12), 0, dp(12), 0)
                    setTextColor(getColor(if (isSelected) R.color.accent else R.color.ink))
                    if (isSelected) setBackgroundResource(R.drawable.nav_active)
                    setOnClickListener {
                        chooseType(type.id)
                        dialog.dismiss()
                    }
                }, LinearLayout.LayoutParams(-1, -2))
            }
        }
        dialog.show()
    }

    private fun renderCategory() {
        val card = v<View>(R.id.categoryCard)
        val appearing = card.visibility == View.GONE && pictures.isNotEmpty()
        card.visibility = if (pictures.isEmpty()) View.GONE else View.VISIBLE
        if (appearing && card.isAttachedToWindow) reveal(card)
        val box = v<LinearLayout>(R.id.categoryFields)
        box.removeAllViews()
        if (pictures.isEmpty()) return
        refreshCategoryNotice()
        val types = productTypes()
        v<View>(R.id.allCategories).visibility = if (types.isEmpty()) View.GONE else View.VISIBLE
        if (types.isEmpty()) return
        val chosen = types.firstOrNull { it.id == categoryId }
        // 已选类型放在最前面，恢复草稿后不需要横向滚动寻找。
        val sorted = types.sortedBy { it.id != categoryId }
        chips(chipScroll(box), sorted.map { it.id to it.name }, setOf(categoryId), ::chooseType)
        if(chosen==null)return
        addFieldLabel(box,"成色")
        val qualityRow=chipScroll(box)
        fun drawQuality() {
            chips(qualityRow, qualities.map { it to it }, setOf(quality)) {
                quality = it
                notice(v(R.id.publishStatus), null)
                drawQuality()
            }
        }
        drawQuality()
        for(field in chosen.fields) {
            addFieldLabel(box,field.label + if(field.multiple)"（可多选）" else "（选填）")
            if(field.options.isEmpty()) {
                box.addView(EditText(this).apply {
                    textSize=15f
                    minHeight = dp(48)
                    setBackgroundResource(R.drawable.field)
                    setPadding(dp(12), dp(8), dp(12), dp(8))
                    setTextColor(getColor(R.color.ink))
                    setHintTextColor(getColor(R.color.sub))
                    setSingleLine(true)
                    hint="填写"+field.label
                    filters=arrayOf(InputFilter.LengthFilter(if(field.key in listOf("work","role"))20 else 40))
                    setText(values[field.key]?.firstOrNull().orEmpty())
                    addTextChangedListener(object:TextWatcher {
                        override fun beforeTextChanged(s:CharSequence?,start:Int,count:Int,after:Int){}
                        override fun onTextChanged(s:CharSequence?,start:Int,before:Int,count:Int){}
                        override fun afterTextChanged(s:Editable?) { values[field.key]=listOf(s.toString()) }
                    })
                })
            } else {
                val row=chipScroll(box)
                fun draw() {
                    val selected=values[field.key].orEmpty().toSet()
                    chips(row,field.options.map {it to it},selected){value ->
                        values[field.key]=when {
                            value in selected -> (selected-value).toList()
                            field.multiple -> (selected+value).toList()
                            else -> listOf(value)
                        }
                        draw()
                    }
                }
                draw()
            }
        }
    }

    private fun addFieldLabel(box:LinearLayout,title:String) {
        box.addView(TextView(this).apply {
            text=title;textSize=14f;setTextColor(getColor(R.color.sub))
            setPadding(0,dp(14),0,dp(6))
        })
    }

    private fun renderPhotos() {
        val box = v<LinearLayout>(R.id.photos)
        val empty = pictures.isEmpty()
        v<View>(R.id.photoPanel).visibility = if (empty) View.VISIBLE else View.GONE
        val strip = v<View>(R.id.photoStrip)
        strip.visibility = if (empty) View.GONE else View.VISIBLE
        v<TextView>(R.id.photoHint).apply {
            visibility = strip.visibility
            text = "已选 ${pictures.size}/6 张，首张作为封面"
        }
        box.removeAllViews()
        for (i in pictures.indices) {
            val cell = android.widget.FrameLayout(this).apply {
                setBackgroundResource(R.drawable.publish_photo)
                clipToOutline = true
            }
            val image = ImageView(this)
            image.scaleType = ImageView.ScaleType.CENTER_CROP
            image.contentDescription = "第 " + (i + 1) + " 张"
            cell.addView(image, android.widget.FrameLayout.LayoutParams(-1, -1))
            val badge = TextView(this)
            badge.text = if (i == 0) "封面" else (i + 1).toString()
            badge.textSize = 12f
            badge.setTextColor(Color.WHITE)
            badge.setBackgroundResource(R.drawable.pill)
            badge.backgroundTintList = getColorStateList(if (i == 0) R.color.primary_fill else R.color.photo_scrim)
            badge.setPadding(dp(8), dp(2), dp(8), dp(2))
            val badgeParams = android.widget.FrameLayout.LayoutParams(-2, -2)
            badgeParams.gravity = Gravity.BOTTOM or Gravity.START
            badgeParams.marginStart = dp(6)
            badgeParams.bottomMargin = dp(6)
            cell.addView(badge, badgeParams)
            val params = LinearLayout.LayoutParams(dp(108), dp(108))
            params.marginEnd = dp(10)
            box.addView(cell, params)
            val ref = pictures[i]
            if (ref.toIntOrNull() != null && original != null) {
                picture(image, original!!.id, ref.toInt(), false, original!!.revision)
            } else {
                val file = File(filesDir, ref)
                if (file.exists()) image.setImageBitmap(BitmapFactory.decodeFile(file.path))
            }
            // 保持角标小巧，扩大真正可点击的区域。
            cell.addView(android.widget.FrameLayout(this).apply {
                addView(ImageView(this@Publish).apply {
                    setImageResource(R.drawable.ic_close)
                    setPadding(dp(6), dp(6), dp(6), dp(6))
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    setColorFilter(Color.WHITE)
                    setBackgroundResource(R.drawable.publish_delete)
                }, android.widget.FrameLayout.LayoutParams(dp(28), dp(28), Gravity.TOP or Gravity.END).apply {
                    topMargin = dp(6)
                    marginEnd = dp(6)
                })
                contentDescription = "删除第 ${i + 1} 张图片"
                setOnClickListener(RemoveClick(i))
                MarketMotion.press(this)
            }, android.widget.FrameLayout.LayoutParams(dp(48), dp(48), Gravity.TOP or Gravity.END))
        }
        if (!empty && pictures.size < 6) {
            box.addView(layoutInflater.inflate(R.layout.publish_add_photo, box, false).apply {
                MarketMotion.press(this)
                setOnClickListener {
                    AlertDialog.Builder(this@Publish).setTitle("添加商品图片")
                        .setItems(arrayOf("从相册选择", "拍照")) { _, index ->
                            v<View>(if (index == 0) R.id.album else R.id.camera).performClick()
                        }.show()
                }
            })
        }
        renderCategory()
        if (pictures.isNotEmpty() && !catalogRequested) loadCatalog()
    }

    private inner class RemoveClick(private val index: Int) : View.OnClickListener {
        override fun onClick(view: View?) {
            AlertDialog.Builder(this@Publish).setTitle("删除这张图片？").setNegativeButton("取消", null)
                .setPositiveButton("删除", object : DialogInterface.OnClickListener {
                    override fun onClick(dialog: DialogInterface?, which: Int) {
                        val ref = pictures.removeAt(index)
                        if (ref !in draftPictures()) discard(ref)
                        renderPhotos()
                    }
                }).show()
        }
    }

    private fun openCamera() {
        try {
            startActivityForResult(Intent(MediaStore.ACTION_IMAGE_CAPTURE), 10)
        } catch (e: Exception) {
            toast("相机不可用，可使用相册")
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 12 && grantResults.isNotEmpty() && grantResults[0] == android.content.pm.PackageManager.PERMISSION_GRANTED) {
            openCamera()
        } else {
            toast("未获得相机权限，仍可使用相册")
        }
    }

    @Deprecated("Activity result")
    @Suppress("DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != Activity.RESULT_OK || data == null) return
        try {
            if (requestCode == 10) {
                val extras = data.extras
                val bitmap = if (extras == null) null else extras.get("data") as? Bitmap
                if (bitmap == null) throw IllegalStateException("相机未返回图片")
                append(bitmap)
            }
            if (requestCode == 11) {
                val clip = data.clipData
                val uris = ArrayList<Uri>()
                if (clip != null) {
                    for (i in 0 until clip.itemCount) uris.add(clip.getItemAt(i).uri)
                } else if (data.data != null) {
                    uris.add(data.data!!)
                }
                if (uris.size > 6 - pictures.size) throw IllegalStateException("所选数量超出六张限制")
                for (uri in uris) append(bitmap(uri))
            }
        } catch (e: Exception) {
            toast(e.message ?: "读取失败")
        }
        if (pictures.isNotEmpty()) notice(v(R.id.publishStatus), null)
        renderPhotos()
        val strip = v<android.widget.HorizontalScrollView>(R.id.photoStrip)
        strip.post { strip.scrollTo(strip.getChildAt(0).width, 0) }
    }

    private fun bitmap(uri: Uri): Bitmap {
        val options = BitmapFactory.Options()
        options.inJustDecodeBounds = true
        contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
        options.inJustDecodeBounds = false
        options.inSampleSize = 1
        while (Math.max(options.outWidth, options.outHeight) / options.inSampleSize > 1400) options.inSampleSize *= 2
        val stream = contentResolver.openInputStream(uri)
        val result = if (stream == null) null else BitmapFactory.decodeStream(stream, null, options)
        stream?.close()
        if (result == null) throw IllegalStateException("无法读取图片")
        return result
    }

    private fun append(source: Bitmap) {
        val out = ByteArrayOutputStream()
        if (!source.compress(Bitmap.CompressFormat.JPEG, 80, out)) throw IllegalStateException("图片压缩失败")
        source.recycle()
        if (out.size() > 2000000) throw IllegalStateException("图片超过 2 MB")
        val name = prefix + "-" + UUID.randomUUID() + ".jpg"
        File(filesDir, name).writeBytes(out.toByteArray())
        pictures.add(name)
    }

    private fun discard(ref: String) {
        if (ref.startsWith(prefix) && ref.endsWith(".jpg")) File(filesDir, ref).delete()
    }

    private fun form() = Bundle().apply {
        val content = v<EditText>(R.id.listingText).text.toString()
        putString("content", content)
        putString("title", ListingText.fromInput(content).title)
        putString("price", v<EditText>(R.id.price).text.toString())
        putString("categoryId", categoryId)
        putString("attributes", gson.toJson(values))
        putString("quality", quality)
        putInt("shipping", shipping)
        putString("area", area)
        putInt("revision", revision)
        putString("requestKey", requestKey)
        putString("pictures", gson.toJson(pictures))
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBundle("form", form())
        super.onSaveInstanceState(outState)
    }

    private fun saveDraft() {
        val removed = draftPictures() - pictures.toSet()
        val edit = draft.edit().clear().putBoolean("manual", true)
        val form = form()
        for (key in form.keySet()) when (val value = form.get(key)) {
            is String -> edit.putString(key, value)
            is Int -> edit.putInt(key, value)
        }
        edit.apply()
        removed.forEach(::discard)
    }

    @Deprecated("Activity back")
    override fun onBackPressed() {
        if (!submitting) finish()
    }

    override fun onDestroy() {
        if (isFinishing) {
            val keep = draftPictures()
            pictures.filterNot { it in keep }.forEach(::discard)
        }
        super.onDestroy()
    }

    private fun submit() {
        val status = v<TextView>(R.id.publishStatus)
        val (title, description) = ListingText.fromInput(v<EditText>(R.id.listingText).text.toString())
        val price = parsePrice(v<EditText>(R.id.price).text.toString())
        val scroll = v<android.widget.ScrollView>(R.id.publishScroll)
        if (pictures.isEmpty()) {
            notice(status, "请从相册选择图片，或拍一张商品照")
            scroll.smoothScrollTo(0, 0)
            return
        }
        if (title.isEmpty() || description.length > 800) {
            notice(status, if (title.isEmpty()) "请写下商品名称或描述" else "描述最多 800 字，首行可另写 60 字以内的商品名")
            focusField(v(R.id.listingText))
            return
        }
        val leaf = catalog.firstOrNull { it.id == categoryId && it.parent.isNotEmpty() && !it.id.endsWith("-unsorted") }
        if (leaf == null || quality.isEmpty()) {
            notice(status, if (leaf == null) "请选择商品分类" else "请选择商品成色")
            scroll.smoothScrollTo(0, v<View>(R.id.categoryCard).top)
            return
        }
        if (price == null || price <= 0) {
            notice(status, "售价需在 0.01 至 999999.99 元之间，最多两位小数")
            focusField(v(R.id.price))
            return
        }
        val refs = ArrayList<String>()
        for (ref in pictures) refs.add(ref)
        val body = HashMap<String, Any>()
        body["title"] = title
        body["description"] = description
        body["price"] = price
        body["categoryId"] = leaf.id
        body["attributes"] = leaf.fields.mapNotNull { field ->
            val selected = values[field.key].orEmpty().map(String::trim).filter(String::isNotEmpty)
            if (selected.isEmpty()) null else field.key to selected
        }.toMap()
        body["quality"] = quality
        body["shipping"] = shipping
        body["area"] = area
        body["revision"] = revision
        body["requestKey"] = requestKey
        val endpoint = if (original == null) "/goods" else "/goods/" + original!!.id + "/edit"
        val button = v<TextView>(R.id.post)
        val action = button.text
        submitting = true
        button.isEnabled = false
        v<TextView>(R.id.save).visibility = View.GONE
        button.text = if (original == null) "发布中…" else "保存中…"
        notice(status, "正在提交商品和图片，请稍候")
        submit(object : Job<Good>() {
            override fun run(): Good {
                val images = ArrayList<Any>()
                for (ref in refs) {
                    val index = ref.toIntOrNull()
                    if (index != null && original != null) {
                        images.add(index)
                    } else {
                        images.add(Base64.encodeToString(File(filesDir, ref).readBytes(), Base64.NO_WRAP))
                    }
                }
                body["images"] = images
                try {
                    return gson.fromJson(Api.call(endpoint, session.token, body), Good::class.java)
                } catch (error: java.net.SocketTimeoutException) {
                    throw IllegalStateException("上传超时，请重试或手动存草稿", error)
                }
            }

            override fun done(value: Good) {
                (draftPictures() - pictures.toSet()).forEach(::discard)
                draft.edit().clear().apply()
                toast(if (original == null) "发布成功" else "已保存修改")
                finish()
            }

            override fun failed(message: String) {
                submitting = false
                button.isEnabled = true
                v<TextView>(R.id.save).visibility = View.VISIBLE
                button.text = action
                notice(status, message.ifBlank { "提交失败，请重试或手动存草稿" })
            }
        })
    }
}
