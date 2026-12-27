package com.jarvis.os

import android.app.Activity
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.google.android.material.bottomsheet.BottomSheetDialog

object UnifiedLocalSearchSheet {
    fun show(activity: Activity, pin: ((String) -> Boolean)? = null) {
        val db = JarvisDb.getInstance(activity)
        val dp = activity.resources.displayMetrics.density
        fun px(v: Int) = (v * dp).toInt()
        fun cardBg() = GradientDrawable().apply {
            setColor(Color.parseColor("#161E2E"))
            cornerRadius = px(12).toFloat()
            setStroke(px(1).coerceAtLeast(1), Color.parseColor("#263248"))
        }

        val dialog = BottomSheetDialog(activity)
        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            setBackgroundColor(Color.parseColor("#0B0F17"))
            setPadding(px(16), px(14), px(16), px(16))
        }
        val titleTv = TextView(activity).apply {
            text = "🔎 بحث موحّد محلي (الذاكرة • الإشعارات • الصفقات • الخزنة)"
            setTextColor(Color.parseColor("#E2E8F0"))
            textSize = 14.5f
            setPadding(0, 0, 0, px(8))
        }
        val queryEt = EditText(activity).apply {
            hint = "اكتب كلمة للبحث الفوري محلياً بدون إنترنت..."
            setHintTextColor(Color.parseColor("#94A3B8"))
            setTextColor(Color.parseColor("#E2E8F0"))
            textSize = 13f
            background = cardBg()
            setPadding(px(12), px(10), px(12), px(10))
        }
        val resultsBox = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, px(10), 0, 0)
        }
        val scroll = ScrollView(activity).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, px(380))
            addView(resultsBox)
        }

        val revision = java.util.concurrent.atomic.AtomicInteger()
        val handler = android.os.Handler(android.os.Looper.getMainLooper())
        dialog.window?.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
        dialog.setOnDismissListener { revision.incrementAndGet(); handler.removeCallbacksAndMessages(null) }
        fun runSearch(q: String) {
            val current = revision.incrementAndGet()
            handler.removeCallbacksAndMessages(null)
            val clean = LocalSearchPolicy.query(q)
            if (clean.length < 2) {
                resultsBox.removeAllViews()
                resultsBox.addView(TextView(activity).apply {
                    text = "اكتب حرفين على الأقل للبحث في السجلات المحلية."
                    setTextColor(Color.parseColor("#94A3B8"))
                    textSize = 12.5f
                })
                return
            }
            resultsBox.removeAllViews()
            handler.postDelayed({
            JarvisExecutors.uiDb.execute {
                if (current != revision.get()) return@execute
                val memAndInbox = runCatching { db.searchMemoriesAndInbox(clean, limit = 10, includeEmptyMessage=false) }.getOrDefault("")
                val deals = runCatching {
                    ShadowDealLedger.listDeals(db, query = clean, limit = 10)
                }.getOrDefault(emptyList())
                val entities = runCatching {
                    WorkVaultRepository.listEntities(activity, clean, limit = 30)
                }.getOrDefault(emptyList())

                activity.runOnUiThread {
                    if (current != revision.get() || !dialog.isShowing || activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                    resultsBox.removeAllViews()

                    fun addSection(header: String, body: String) {
                        val card = LinearLayout(activity).apply {
                            orientation = LinearLayout.VERTICAL
                            background = cardBg()
                            setPadding(px(12), px(10), px(12), px(10))
                            layoutParams = LinearLayout.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.WRAP_CONTENT
                            ).apply { bottomMargin = px(8) }
                        }
                        card.addView(TextView(activity).apply {
                            text = header
                            setTextColor(Color.parseColor("#38BDF8"))
                            textSize = 12.5f
                        })
                        val content=TextView(activity).apply {
                            text = body
                            setTextIsSelectable(true)
                            setTextColor(Color.parseColor("#E2E8F0"))
                            textSize = 12f
                            setPadding(0, px(4), 0, 0)
                        }
                        card.addView(content)
                        if (pin != null) card.addView(android.widget.Button(activity).apply {
                            text = "إضافة القسم إلى مساحة العمل"
                            setOnClickListener {
                                if(pin("Source: local search • $header\n"+WorkspacePolicy.excerpt(body,content.selectionStart,content.selectionEnd)))dialog.dismiss()
                                else android.widget.Toast.makeText(activity,"المرجع ممتلئ؛ اختر نصًا أقصر",android.widget.Toast.LENGTH_SHORT).show()
                            }
                        })
                        resultsBox.addView(card)
                    }

                    if (deals.isNotEmpty()) {
                        addSection(
                            "📒 صفقات مطابقة (${deals.size})",
                            deals.joinToString("\n") { "• [${it.brand.name}] ${it.counterparty}: ${it.itemSummary} (${it.status.name})" }
                        )
                    }
                    if (entities.isNotEmpty()) {
                        addSection(
                            "🗄️ كيانات خزنة العمل (${entities.size})",
                            entities.joinToString("\n") { "• ${it.name} [${it.zone.name}]" }
                        )
                    }
                    if (memAndInbox.isNotBlank()) {
                        addSection("🧠 الذاكرة وصندوق الإشعارات", memAndInbox)
                    }
                    if (deals.isEmpty() && entities.isEmpty() && memAndInbox.isBlank()) {
                        resultsBox.addView(TextView(activity).apply {
                            text = "لا توجد نتائج محلية مطابقة لـ «$clean»."
                            setTextColor(Color.parseColor("#94A3B8"))
                            textSize = 13f
                        })
                    }
                }
            }
            }, 220L)
        }

        queryEt.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) = runSearch(s?.toString().orEmpty())
        })

        root.addView(titleTv)
        root.addView(queryEt)
        root.addView(scroll)
        dialog.setContentView(root)
        dialog.show()
        runSearch("")
    }
}
