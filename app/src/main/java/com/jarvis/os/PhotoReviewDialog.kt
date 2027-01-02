package com.jarvis.os

import android.app.Activity
import androidx.appcompat.app.AlertDialog
import android.graphics.drawable.GradientDrawable
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.util.LruCache
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.FrameLayout
import android.widget.GridView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import java.util.concurrent.Executors

object PhotoReviewDialog {

    fun show(
        activity: Activity,
        categoryLabel: String,
        items: List<PhotoCandidate>,
        onConfirmTrash: (List<Uri>) -> Unit
    ) {
        if (items.isEmpty()) {
            Toast.makeText(activity, "لا توجد صور في فئة $categoryLabel (اضغط فحص أولاً).", Toast.LENGTH_SHORT).show()
            return
        }

        val dp = activity.resources.displayMetrics.density
        val selected = LinkedHashSet<Uri>(items.map { it.uri })
        val executor = Executors.newFixedThreadPool(3)
        val maxMemKb = (Runtime.getRuntime().maxMemory() / 1024L).toInt()
        val cacheKb = (maxMemKb / 8).coerceIn(4 * 1024, 24 * 1024)
        val thumbCache = object : LruCache<String, Bitmap>(cacheKb) {
            override fun sizeOf(key: String, value: Bitmap): Int = (value.byteCount / 1024).coerceAtLeast(1)
        }

        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((14 * dp).toInt(), (10 * dp).toInt(), (14 * dp).toInt(), (8 * dp).toInt())
            setBackgroundColor(Color.TRANSPARENT)
        }

        val tvStatus = TextView(activity).apply {
            setTextColor(Color.parseColor("#93C5FD"))
            textSize = 13f
            setPadding(0, 0, 0, (8 * dp).toInt())
        }

        val tvHint = TextView(activity).apply {
            text = "اضغط على أي صورة للتكبير والتفاصيل • شيل الصح عن أي صورة تريد إبقاءها."
            setTextColor(Color.parseColor("#94A3B8"))
            textSize = 11.5f
            setPadding(0, 0, 0, (8 * dp).toInt())
        }

        fun updateStatus() {
            var totalBytes = 0L
            for (item in items) {
                if (selected.contains(item.uri)) totalBytes += item.sizeBytes
            }
            tvStatus.text = "المحدد للحذف: ${selected.size} من ${items.size} (${SmartPhotoCleaner.formatBytes(totalBytes)})"
        }

        val actionRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 0, 0, (8 * dp).toInt())
        }

        val btnAll = Button(activity).apply {
            text = "تحديد الكل"
            textSize = 12f
            isAllCaps = false
            setTextColor(Color.WHITE)
            minHeight = (48 * dp).toInt()
            background = GradientDrawable().apply { setColor(Color.parseColor("#1E3A5F")); cornerRadius = 14 * dp }
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = (6 * dp).toInt()
            }
        }

        val btnNone = Button(activity).apply {
            text = "إلغاء الكل"
            textSize = 12f
            isAllCaps = false
            setTextColor(Color.WHITE)
            minHeight = (48 * dp).toInt()
            background = GradientDrawable().apply { setColor(Color.parseColor("#1E293B")); cornerRadius = 14 * dp }
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }

        actionRow.addView(btnAll)
        actionRow.addView(btnNone)

        val cellSize = ((activity.resources.displayMetrics.widthPixels - (64 * dp).toInt()) / 3).coerceIn(
            (88 * dp).toInt(),
            (130 * dp).toInt()
        )

        lateinit var adapter: BaseAdapter

        fun showFullPreview(item: PhotoCandidate) {
            val box = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding((14 * dp).toInt(), (12 * dp).toInt(), (14 * dp).toInt(), (8 * dp).toInt())
                setBackgroundColor(Color.TRANSPARENT)
            }

            val img = ImageView(activity).apply {
                scaleType = ImageView.ScaleType.FIT_CENTER
                setBackgroundColor(Color.parseColor("#111827"))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    (320 * dp).toInt()
                )
            }

            val info = TextView(activity).apply {
                setTextColor(Color.parseColor("#E2E8F0"))
                textSize = 12.5f
                setPadding(0, (10 * dp).toInt(), 0, 0)
                text = buildString {
                    append("الملف: ${item.displayName}\n")
                    append("الحجم: ${SmartPhotoCleaner.formatBytes(item.sizeBytes)}\n")
                    if (item.relativePath.isNotBlank()) append("المجلد: ${item.relativePath}\n")
                    if (item.detail.isNotBlank()) append(item.detail)
                }
            }

            box.addView(img)
            box.addView(info)

            executor.execute {
                val bmp = SmartPhotoCleaner.loadPreviewBitmap(activity, item.uri, 1080)
                if (!activity.isFinishing) {
                    activity.runOnUiThread {
                        if (bmp != null) img.setImageBitmap(bmp)
                    }
                }
            }

            val isSelectedNow = selected.contains(item.uri)
            AlertDialog.Builder(activity)
                .setTitle("معاينة الصورة")
                .setView(box)
                .setPositiveButton(if (isSelectedNow) "إبقاء هذه الصورة (لا تحذفها)" else "تحديدها للحذف") { _, _ ->
                    if (selected.contains(item.uri)) selected.remove(item.uri) else selected.add(item.uri)
                    updateStatus()
                    adapter.notifyDataSetChanged()
                }
                .setNegativeButton("إغلاق", null)
                .show()
        }

        adapter = object : BaseAdapter() {
            override fun getCount(): Int = items.size
            override fun getItem(position: Int): Any = items[position]
            override fun getItemId(position: Int): Long = position.toLong()

            override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
                val item = items[position]
                val holder: CellHolder
                val view: FrameLayout
                if (convertView == null) {
                    view = FrameLayout(activity).apply {
                        layoutParams = ViewGroup.LayoutParams(cellSize, cellSize)
                        setBackgroundColor(Color.parseColor("#162238"))
                    }
                    val iv = ImageView(activity).apply {
                        scaleType = ImageView.ScaleType.CENTER_CROP
                        layoutParams = FrameLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT
                        )
                    }
                    val cb = CheckBox(activity).apply {
                        layoutParams = FrameLayout.LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                            Gravity.TOP or Gravity.END
                        )
                        setBackgroundColor(Color.parseColor("#66000000"))
                    }
                    val badge = TextView(activity).apply {
                        setTextColor(Color.WHITE)
                        textSize = 10f
                        setBackgroundColor(Color.parseColor("#99000000"))
                        setPadding((4 * dp).toInt(), (2 * dp).toInt(), (4 * dp).toInt(), (2 * dp).toInt())
                        layoutParams = FrameLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                            Gravity.BOTTOM
                        )
                    }
                    view.addView(iv)
                    view.addView(cb)
                    view.addView(badge)
                    holder = CellHolder(iv, cb, badge)
                    view.tag = holder
                } else {
                    val existingView = convertView as? FrameLayout
                    val existingHolder = existingView?.tag as? CellHolder
                    if (existingView != null && existingHolder != null) {
                        view = existingView
                        holder = existingHolder
                    } else {
                        val fallback = FrameLayout(activity)
                        val iv = ImageView(activity)
                        val cb = CheckBox(activity)
                        val badge = TextView(activity)
                        fallback.addView(iv)
                        fallback.addView(cb)
                        fallback.addView(badge)
                        view = fallback
                        holder = CellHolder(iv, cb, badge)
                        view.tag = holder
                    }
                }

                val key = item.uri.toString()
                holder.boundUri = key
                holder.badge.text = SmartPhotoCleaner.formatBytes(item.sizeBytes)

                holder.cb.setOnCheckedChangeListener(null)
                val checked = selected.contains(item.uri)
                holder.cb.isChecked = checked
                holder.iv.alpha = if (checked) 1.0f else 0.45f

                holder.cb.setOnCheckedChangeListener { _, isChecked ->
                    if (isChecked) selected.add(item.uri) else selected.remove(item.uri)
                    holder.iv.alpha = if (isChecked) 1.0f else 0.45f
                    updateStatus()
                }

                holder.iv.setOnClickListener {
                    showFullPreview(item)
                }

                val cached = thumbCache.get(key)
                if (cached != null && !cached.isRecycled) {
                    holder.iv.setImageBitmap(cached)
                } else {
                    holder.iv.setImageDrawable(null)
                    executor.execute {
                        val bmp = SmartPhotoCleaner.loadThumbnail(activity, item.uri, 220)
                        if (bmp != null) {
                            thumbCache.put(key, bmp)
                            if (!activity.isFinishing) {
                                activity.runOnUiThread {
                                    if (holder.boundUri == key) {
                                        holder.iv.setImageBitmap(bmp)
                                    }
                                }
                            }
                        }
                    }
                }

                return view
            }
        }

        val grid = GridView(activity).apply {
            numColumns = 3
            horizontalSpacing = (6 * dp).toInt()
            verticalSpacing = (6 * dp).toInt()
            stretchMode = GridView.STRETCH_COLUMN_WIDTH
            this.adapter = adapter
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                (360 * dp).toInt()
            )
        }

        btnAll.setOnClickListener {
            selected.clear()
            selected.addAll(items.map { it.uri })
            updateStatus()
            adapter.notifyDataSetChanged()
        }

        btnNone.setOnClickListener {
            selected.clear()
            updateStatus()
            adapter.notifyDataSetChanged()
        }

        updateStatus()
        root.addView(tvStatus)
        root.addView(tvHint)
        root.addView(actionRow)
        root.addView(grid)

        val dialog = AlertDialog.Builder(activity)
            .setTitle("معاينة $categoryLabel (${items.size})")
            .setView(root)
            .setPositiveButton("نقل المحدد لسلة المحذوفات") { _, _ ->
                val chosen = items.filter { selected.contains(it.uri) }.map { it.uri }
                if (chosen.isEmpty()) {
                    Toast.makeText(activity, "لم تحدد أي صورة للحذف.", Toast.LENGTH_SHORT).show()
                } else {
                    onConfirmTrash(chosen)
                }
            }
            .setNegativeButton("إلغاء", null)
            .create()

        dialog.setOnDismissListener {
            try {
                executor.shutdownNow()
            } catch (_: Throwable) {
            }
        }

        dialog.show()
    }

    private class CellHolder(
        val iv: ImageView,
        val cb: CheckBox,
        val badge: TextView,
        var boundUri: String = ""
    )
}
