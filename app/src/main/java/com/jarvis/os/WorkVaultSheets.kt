package com.jarvis.os

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Color
import android.net.Uri
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

object EntityVaultHubSheet {
    fun show(activity: Activity) {
        ObsidianBottomSheet.show(
            activity = activity,
            title = "خزنة العمل والشخصي",
            subtitle = "محفوظة محلياً بالكامل • بدون استهلاك رصيد الذكاء",
            secure = true
        ) { h ->
            VaultPrivacyGuard.isVaultScreenActive = true
            h.dialog.setOnDismissListener { VaultPrivacyGuard.isVaultScreenActive = false }

            val dp: (Int) -> Int = { ObsidianSheetFactory.dp(activity, it) }

            val searchInput = EditText(activity).apply {
                hint = "ابحث عن شركة، مورد، عميل، مشروع..."
                setHintTextColor(Color.parseColor(ObsidianSheetFactory.INK_MUTED))
                setTextColor(Color.parseColor(ObsidianSheetFactory.INK_PRIMARY))
                textSize = 14f
                letterSpacing = 0f
                minHeight = dp(48)
                background = ObsidianSheetFactory.roundedBg(
                    activity,
                    ObsidianSheetFactory.SURFACE_1,
                    ObsidianSheetFactory.BORDER_RIM,
                    radiusDp = 12
                )
                setPadding(dp(12), dp(10), dp(12), dp(10))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(10) }
            }
            h.contentContainer.addView(searchInput)

            val listContainer = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
            }
            h.contentContainer.addView(listContainer)

            fun render(query: String) {
                listContainer.removeAllViews()
                val entities = WorkVaultRepository.listEntities(activity, query)
                if (entities.isEmpty()) {
                    listContainer.addView(TextView(activity).apply {
                        text = "لا توجد سجلات مطابقة."
                        setTextColor(Color.parseColor(ObsidianSheetFactory.INK_MUTED))
                        textSize = 13f
                        letterSpacing = 0f
                    })
                    return
                }
                for (ent in entities) {
                    val isPersonal = ent.zone == VaultZone.PERSONAL
                    val badge = if (isPersonal) "شخصي معزول" else "عمل"
                    val pillColor = if (isPersonal) ObsidianSheetFactory.ACCENT_WARNING else ObsidianSheetFactory.ACCENT_PRIMARY
                    val pillFill = if (isPersonal) ObsidianSheetFactory.TINT_WARNING else ObsidianSheetFactory.TINT_ACCENT
                    val trailing = ObsidianSheetFactory.pill(activity, badge, pillColor, pillFill)
                    val row = ObsidianSheetFactory.row(
                        activity = activity,
                        title = ent.name,
                        subtitle = ent.notes.ifBlank { null },
                        trailing = trailing
                    ) {
                        EntityWorkspaceDialog.show(activity, ent)
                    }
                    listContainer.addView(row)
                }
            }

            render("")
            searchInput.addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: Editable?) = render(s?.toString().orEmpty())
            })

            h.footerContainer.visibility = View.VISIBLE
            val footerRow = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutDirection = View.LAYOUT_DIRECTION_RTL
                setPadding(dp(16), dp(8), dp(16), dp(12))
            }
            val lockBtn = ObsidianSheetFactory.secondaryButton(
                activity,
                "قفل أي صلاحية للذكاء",
                textColorHex = ObsidianSheetFactory.INK_PRIMARY,
                fillHex = ObsidianSheetFactory.SURFACE_3
            ) {
                GlobalAiConsentGate.instance.revoke()
                Toast.makeText(activity, "تم قفل بوابة الذكاء 🔒", Toast.LENGTH_SHORT).show()
            }.apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = dp(8)
                }
            }
            val closeBtn = ObsidianSheetFactory.secondaryButton(
                activity,
                "إغلاق",
                textColorHex = ObsidianSheetFactory.INK_SECONDARY,
                fillHex = ObsidianSheetFactory.SURFACE_2
            ) { h.dialog.dismiss() }.apply {
                layoutParams = LinearLayout.LayoutParams(dp(96), ViewGroup.LayoutParams.WRAP_CONTENT)
            }
            footerRow.addView(lockBtn)
            footerRow.addView(closeBtn)
            h.footerContainer.addView(footerRow)
        }
    }
}

object EntityWorkspaceDialog {
    fun show(activity: Activity, entity: VaultEntityRecord) {
        var filter: VaultRecordStatus? = null
        val dp: (Int) -> Int = { ObsidianSheetFactory.dp(activity, it) }

        ObsidianBottomSheet.show(
            activity = activity,
            title = entity.name,
            subtitle = "مقفل محلياً افتراضياً",
            secure = true
        ) { h ->
            VaultPrivacyGuard.isVaultScreenActive = true
            h.dialog.setOnDismissListener { VaultPrivacyGuard.isVaultScreenActive = false }

            val gateBanner = ObsidianSheetFactory.pill(
                activity,
                "🔒 مقفل محلياً (بدون إرسال للسحابة)",
                ObsidianSheetFactory.INK_SECONDARY,
                ObsidianSheetFactory.SURFACE_3
            ).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(10) }
            }

            fun updateGateBanner() {
                val mode = GlobalAiConsentGate.instance.currentMode
                val (label, textHex, fillHex) = when (mode) {
                    AiConsentMode.LOCKED_LOCAL -> Triple(
                        "🔒 مقفل محلياً (بدون إرسال للسحابة)",
                        ObsidianSheetFactory.INK_SECONDARY,
                        ObsidianSheetFactory.SURFACE_3
                    )
                    AiConsentMode.SINGLE_ITEM -> Triple(
                        "👁️ موافقة لعنصر واحد فقط",
                        ObsidianSheetFactory.ACCENT_PRIMARY,
                        ObsidianSheetFactory.TINT_ACCENT
                    )
                    AiConsentMode.SESSION_GROUP -> Triple(
                        "🟢 جلسة مؤقتة نشطة",
                        ObsidianSheetFactory.ACCENT_SUCCESS,
                        ObsidianSheetFactory.TINT_SUCCESS
                    )
                }
                gateBanner.text = label
                gateBanner.setTextColor(Color.parseColor(textHex))
                gateBanner.background = ObsidianSheetFactory.roundedBg(activity, fillHex, ObsidianSheetFactory.BORDER_HAIRLINE, radiusDp = 999)
            }
            updateGateBanner()
            h.contentContainer.addView(gateBanner)

            val filterRow = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutDirection = View.LAYOUT_DIRECTION_RTL
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(10) }
            }
            val listBox = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }

            fun renderItems() {
                listBox.removeAllViews()
                val stored = WorkVaultRepository.listItemsForEntity(activity, entity.id, filter)
                if (stored.isEmpty()) {
                    listBox.addView(TextView(activity).apply {
                        text = "لا توجد عناصر محفوظة بعد في هذا التصنيف."
                        setTextColor(Color.parseColor(ObsidianSheetFactory.INK_MUTED))
                        textSize = 13f
                        letterSpacing = 0f
                    })
                    return
                }
                for (entry in stored) {
                    val it = entry.item
                    val statusAr = when (it.status) {
                        VaultRecordStatus.RAW -> "مسودة"
                        VaultRecordStatus.CURATED -> "معتمد"
                        else -> "مؤرشف"
                    }
                    val card = ObsidianSheetFactory.card(activity, paddingDp = 12, bottomMarginDp = 8)
                    card.addView(TextView(activity).apply {
                        text = "${it.title}  •  $statusAr"
                        setTextColor(Color.parseColor(ObsidianSheetFactory.INK_PRIMARY))
                        textSize = 14f
                        letterSpacing = 0f
                    })
                    card.addView(TextView(activity).apply {
                        text = it.content.take(220)
                        setTextColor(Color.parseColor(ObsidianSheetFactory.INK_SECONDARY))
                        textSize = 12.5f
                        letterSpacing = 0f
                        setPadding(0, dp(4), 0, 0)
                    })
                    listBox.addView(card)
                }
            }

            val filterBtns = mutableListOf<Pair<VaultRecordStatus?, TextView>>()
            fun refreshFilterStyles() {
                filterBtns.forEach { (target, view) ->
                    val active = target == filter
                    view.setTextColor(
                        Color.parseColor(
                            if (active) ObsidianSheetFactory.INK_ON_ACCENT else ObsidianSheetFactory.INK_PRIMARY
                        )
                    )
                    view.background = ObsidianSheetFactory.roundedBg(
                        activity,
                        if (active) ObsidianSheetFactory.ACCENT_PRIMARY else ObsidianSheetFactory.SURFACE_3,
                        if (active) ObsidianSheetFactory.ACCENT_PRIMARY else ObsidianSheetFactory.BORDER_HAIRLINE,
                        radiusDp = 999
                    )
                }
            }

            fun addFilterBtn(label: String, target: VaultRecordStatus?) {
                val btn = ObsidianSheetFactory.pill(activity, label).apply {
                    minimumHeight = dp(48)
                    layoutParams = LinearLayout.LayoutParams(0, dp(40), 1f).apply {
                        marginEnd = dp(6)
                    }
                    isClickable = true
                    isFocusable = true
                    JarvisMotion.applyJarvisPressFeedback(this)
                    setOnClickListener {
                        filter = target
                        refreshFilterStyles()
                        renderItems()
                    }
                }
                filterBtns.add(target to btn)
                filterRow.addView(btn)
            }

            addFilterBtn("الكل", null)
            addFilterBtn("مسودات", VaultRecordStatus.RAW)
            addFilterBtn("معتمدة", VaultRecordStatus.CURATED)
            refreshFilterStyles()

            h.contentContainer.addView(filterRow)
            h.contentContainer.addView(listBox)
            renderItems()

            h.footerContainer.visibility = View.VISIBLE
            val actionRow = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutDirection = View.LAYOUT_DIRECTION_RTL
                setPadding(dp(16), dp(8), dp(16), dp(12))
            }
            val btnConsent = ObsidianSheetFactory.primaryButton(activity, "صلاحية الذكاء") {
                val items = WorkVaultRepository.listItemsForEntity(activity, entity.id).map { it.item }
                ConsentGateSheet.show(activity, entity, items) {
                    updateGateBanner()
                    renderItems()
                }
            }.apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = dp(8)
                }
            }
            val btnBrief = ObsidianSheetFactory.secondaryButton(activity, "تجهيز ملخص موجز") {
                val items = WorkVaultRepository.listItemsForEntity(activity, entity.id).map { it.item }
                BriefPackSheet.show(activity, entity.name, items)
            }.apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            actionRow.addView(btnConsent)
            actionRow.addView(btnBrief)
            h.footerContainer.addView(actionRow)
        }
    }
}

object QuickCaptureSheet {
    fun show(
        activity: Activity,
        sharedText: String? = null,
        sharedUris: List<Uri> = emptyList(),
        mimeType: String = "",
        onAnalyzeAudioOneShot: ((Uri, String) -> Unit)? = null,
        onWorkspaceText: ((String) -> Boolean)? = null
    ) {
        val entities = WorkVaultRepository.listEntities(activity)
        val defaultEntity = entities.firstOrNull { it.zone == VaultZone.WORK } ?: entities.firstOrNull() ?: return
        val dp: (Int) -> Int = { ObsidianSheetFactory.dp(activity, it) }

        ObsidianBottomSheet.show(
            activity = activity,
            title = "التقاط سريع محلي",
            subtitle = "يُحفظ داخل «${defaultEntity.name}» دون إرسال للسحابة",
            secure = true
        ) { h ->
            VaultPrivacyGuard.isVaultScreenActive = true
            h.dialog.setOnDismissListener { VaultPrivacyGuard.isVaultScreenActive = false }

            val summary = buildString {
                if (!sharedText.isNullOrBlank()) append("نص مشارَك: ${sharedText.take(180)}\n")
                if (sharedUris.isNotEmpty()) append("عدد المرفقات: ${sharedUris.size} ($mimeType)\n")
                append("الخصوصية: حفظ محلي آمن بدون استخدام الذكاء.")
            }
            h.contentContainer.addView(TextView(activity).apply {
                text = summary
                setTextColor(Color.parseColor(ObsidianSheetFactory.INK_SECONDARY))
                textSize = 13f
                letterSpacing = 0f
                setPadding(0, 0, 0, dp(10))
            })

            if(onWorkspaceText!=null && sharedUris.isEmpty() && !sharedText.isNullOrBlank()){
                val review=EditText(activity).apply{
                    setText(sharedText.take(WorkspacePolicy.LIMIT));setTextColor(Color.WHITE)
                    isSaveEnabled=false;minLines=2;maxLines=5
                    filters=arrayOf(android.text.InputFilter.LengthFilter(WorkspacePolicy.LIMIT))
                }
                h.contentContainer.addView(review)
                if(sharedText.length>WorkspacePolicy.LIMIT)h.contentContainer.addView(TextView(activity).apply{text="المشاركة طويلة؛ راجع أول 8000 حرف فقط.";setTextColor(Color.WHITE)})
                h.contentContainer.addView(ObsidianSheetFactory.secondaryButton(activity,"إضافة التحديد لمساحة العمل"){
                    val excerpt=WorkspacePolicy.excerpt(review.text.toString(),review.selectionStart,review.selectionEnd)
                    if(excerpt.isNotBlank() && onWorkspaceText(excerpt))h.dialog.dismiss()
                    else Toast.makeText(activity,"لا توجد مساحة كافية؛ اختصر النص.",Toast.LENGTH_SHORT).show()
                })
            }
            val titleInput = EditText(activity).apply {
                hint = "عنوان مختصر للحفظ المحلي"
                setHintTextColor(Color.parseColor(ObsidianSheetFactory.INK_MUTED))
                setTextColor(Color.parseColor(ObsidianSheetFactory.INK_PRIMARY))
                textSize = 14f
                letterSpacing = 0f
                minHeight = dp(48)
                setText(
                    when {
                        mimeType.startsWith("audio/") || mimeType == "application/ogg" -> "تسجيل صوتي مشارَك"
                        mimeType.startsWith("video/") -> "فيديو مشارَك"
                        mimeType.startsWith("image/") -> "صورة مشارَكة (${sharedUris.size})"
                        mimeType == "application/pdf" -> "مستند PDF مشارَك"
                        else -> "ملاحظة مشارَكة"
                    }
                )
                background = ObsidianSheetFactory.roundedBg(
                    activity,
                    ObsidianSheetFactory.SURFACE_1,
                    ObsidianSheetFactory.BORDER_RIM,
                    radiusDp = 12
                )
                setPadding(dp(12), dp(10), dp(12), dp(10))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(12) }
            }
            h.contentContainer.addView(titleInput)

            val saveBtn = ObsidianSheetFactory.primaryButton(activity, "حفظ محلياً 🔒") {
                val title = titleInput.text?.toString()?.trim().orEmpty().ifEmpty { "مشاركة محلية" }
                if (sharedUris.isEmpty()) {
                    WorkVaultRepository.addItem(
                        context = activity,
                        entityId = defaultEntity.id,
                        zone = defaultEntity.zone,
                        entityType = defaultEntity.entityType,
                        title = title,
                        content = sharedText.orEmpty(),
                        status = VaultRecordStatus.RAW,
                        mimeType = mimeType.ifEmpty { "text/plain" }
                    )
                } else {
                    sharedUris.forEachIndexed { idx, uri ->
                        WorkVaultRepository.addItem(
                            context = activity,
                            entityId = defaultEntity.id,
                            zone = defaultEntity.zone,
                            entityType = defaultEntity.entityType,
                            title = if (sharedUris.size > 1) "$title #${idx + 1}" else title,
                            content = sharedText?.takeIf { it.isNotBlank() } ?: uri.lastPathSegment.orEmpty(),
                            status = VaultRecordStatus.RAW,
                            mediaUri = uri.toString(),
                            mimeType = mimeType
                        )
                    }
                }
                Toast.makeText(activity, "تم الحفظ محلياً بأمان 🔒✅", Toast.LENGTH_SHORT).show()
                h.dialog.dismiss()
            }.apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(8) }
            }
            h.contentContainer.addView(saveBtn)

            val isAudioSingle = (mimeType.startsWith("audio/") || mimeType == "application/ogg") && sharedUris.size == 1
            if (isAudioSingle && onAnalyzeAudioOneShot != null) {
                val analyzeBtn = ObsidianSheetFactory.secondaryButton(activity, "تفريغ وتحليل الصوت (مرة واحدة)") {
                    val uri = sharedUris.first()
                    val tmp = VaultItem(
                        id = "share_audio_${System.currentTimeMillis()}",
                        zone = defaultEntity.zone,
                        entityType = defaultEntity.entityType,
                        title = titleInput.text?.toString().orEmpty(),
                        content = uri.toString(),
                        status = VaultRecordStatus.RAW
                    )
                    val dec = GlobalAiConsentGate.instance.grantSingleItem(tmp, MonotonicTtlClock.nowMs())
                    WorkVaultRepository.logConsentAudit(activity, AiConsentMode.SINGLE_ITEM, defaultEntity.zone, 1, dec, "quick_capture_audio")
                    if (dec == ConsentDecision.ALLOWED) {
                        GlobalAiConsentGate.instance.consumeForAi(listOf(tmp), MonotonicTtlClock.nowMs())
                        h.dialog.dismiss()
                        onAnalyzeAudioOneShot(uri, mimeType)
                    }
                }.apply {
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = dp(8) }
                }
                h.contentContainer.addView(analyzeBtn)
            }

            h.contentContainer.addView(
                ObsidianSheetFactory.secondaryButton(
                    activity,
                    "إلغاء",
                    textColorHex = ObsidianSheetFactory.INK_SECONDARY,
                    fillHex = ObsidianSheetFactory.SURFACE_2
                ) { h.dialog.dismiss() }
            )
        }
    }
}

object ConsentGateSheet {
    fun show(
        activity: Activity,
        entity: VaultEntityRecord,
        items: List<VaultItem>,
        onChanged: () -> Unit = {}
    ) {
        val isPersonal = entity.zone == VaultZone.PERSONAL
        val dp: (Int) -> Int = { ObsidianSheetFactory.dp(activity, it) }

        ObsidianBottomSheet.show(
            activity = activity,
            title = if (isPersonal) "عزل شخصي صارم" else "بوابة الموافقة للذكاء",
            subtitle = if (isPersonal) "يُمنع فتح جلسة جماعية للبيانات الشخصية" else "موافقة صريحة قبل إرسال أي عنصر (${items.size})",
            secure = true
        ) { h ->
            VaultPrivacyGuard.isVaultScreenActive = true
            h.dialog.setOnDismissListener { VaultPrivacyGuard.isVaultScreenActive = false }

            val previewText = runCatching {
                val sample = items.take(3).joinToString(" | ") { it.title + ": " + it.content.take(120) }
                val res = ConsentEnforcementGuard.redactBeforeHistory(sample)
                val workTag = if (ConsentEnforcementGuard.canGrantWorkSession15m(entity.zone)) "عمل فقط (15د)" else "شخصي معزول"
                "🛡️ $workTag • ${res.previewChipArabic()}"
            }.getOrDefault("🔒 إخفاء تلقائي للأرقام والهويات قبل أي إرسال")

            h.contentContainer.addView(ObsidianSheetFactory.card(
                activity,
                fillHex = ObsidianSheetFactory.SURFACE_1,
                strokeHex = ObsidianSheetFactory.BORDER_RIM,
                paddingDp = 12,
                bottomMarginDp = 12
            ).apply {
                addView(TextView(activity).apply {
                    text = previewText
                    setTextColor(Color.parseColor(ObsidianSheetFactory.ACCENT_PRIMARY))
                    textSize = 12.5f
                    letterSpacing = 0f
                })
            })

            fun addAction(view: View) {
                val lp = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(8) }
                h.contentContainer.addView(view, lp)
            }

            if (isPersonal) {
                addAction(ObsidianSheetFactory.secondaryButton(
                    activity,
                    "موافقة لعنصر واحد فقط (تأكيد شخصي)",
                    textColorHex = ObsidianSheetFactory.INK_ON_ACCENT,
                    fillHex = ObsidianSheetFactory.ACCENT_WARNING,
                    strokeHex = ObsidianSheetFactory.ACCENT_WARNING
                ) {
                    val first = items.firstOrNull() ?: return@secondaryButton
                    val dec = GlobalAiConsentGate.instance.grantSingleItem(first, MonotonicTtlClock.nowMs(), personalExplicitConfirm = true)
                    WorkVaultRepository.logConsentAudit(activity, AiConsentMode.SINGLE_ITEM, VaultZone.PERSONAL, 1, dec, "personal_explicit")
                    Toast.makeText(activity, "تم التحديث ✅", Toast.LENGTH_SHORT).show()
                    onChanged()
                    h.dialog.dismiss()
                })
            } else {
                addAction(ObsidianSheetFactory.primaryButton(activity, "السماح لعنصر واحد (5 دقائق)") {
                    val first = items.firstOrNull() ?: return@primaryButton
                    val dec = GlobalAiConsentGate.instance.grantSingleItem(first, MonotonicTtlClock.nowMs())
                    WorkVaultRepository.logConsentAudit(activity, AiConsentMode.SINGLE_ITEM, VaultZone.WORK, 1, dec, "single_item")
                    Toast.makeText(activity, "تم التحديث ✅", Toast.LENGTH_SHORT).show()
                    onChanged()
                    h.dialog.dismiss()
                })
                addAction(ObsidianSheetFactory.secondaryButton(
                    activity,
                    "جلسة عمل مؤقتة (15 دقيقة)",
                    textColorHex = ObsidianSheetFactory.ACCENT_SUCCESS,
                    fillHex = ObsidianSheetFactory.TINT_SUCCESS,
                    strokeHex = ObsidianSheetFactory.ACCENT_SUCCESS
                ) {
                    val dec = GlobalAiConsentGate.instance.grantSessionGroup(items, 15, MonotonicTtlClock.nowMs())
                    WorkVaultRepository.logConsentAudit(activity, AiConsentMode.SESSION_GROUP, VaultZone.WORK, items.size, dec, "ttl=15m")
                    Toast.makeText(activity, "تم تفعيل الجلسة المؤقتة (15 دقيقة) ✅", Toast.LENGTH_SHORT).show()
                    onChanged()
                    h.dialog.dismiss()
                })
            }

            addAction(ObsidianSheetFactory.secondaryButton(
                activity,
                "🔒 إقفال فوري وإلغاء أي جلسة",
                textColorHex = ObsidianSheetFactory.INK_PRIMARY,
                fillHex = ObsidianSheetFactory.SURFACE_3
            ) {
                GlobalAiConsentGate.instance.revoke()
                WorkVaultRepository.logConsentAudit(activity, AiConsentMode.LOCKED_LOCAL, entity.zone, 0, ConsentDecision.DENIED_LOCKED, "manual_revoke")
                Toast.makeText(activity, "تم القفل 🔒", Toast.LENGTH_SHORT).show()
                onChanged()
                h.dialog.dismiss()
            })

            h.dialog.setCanceledOnTouchOutside(true)
        }
    }
}

object BriefPackSheet {
    fun show(activity: Activity, entityName: String, items: List<VaultItem>) {
        val pack = BriefPackFormatter.build(items, includeRaw = false, redactPhones = true, maxTokens = 2_000)

        ObsidianBottomSheet.show(
            activity = activity,
            title = "ملخص موجز — $entityName",
            subtitle = "مضمّن: ${pack.includedCount} • مستبعد: ${pack.excludedCount}",
            secure = true
        ) { h ->
            VaultPrivacyGuard.isVaultScreenActive = true
            h.dialog.setOnDismissListener { VaultPrivacyGuard.isVaultScreenActive = false }

            val card = ObsidianSheetFactory.card(activity, fillHex = ObsidianSheetFactory.SURFACE_1, paddingDp = 12, bottomMarginDp = 12)
            card.addView(TextView(activity).apply {
                text = pack.text.ifEmpty { "لا توجد عناصر معتمدة متاحة لتكوين الملخص الموجز." }
                setTextColor(Color.parseColor(ObsidianSheetFactory.INK_PRIMARY))
                textSize = 13f
                letterSpacing = 0f
                setTextIsSelectable(true)
            })
            h.contentContainer.addView(card)

            val dp: (Int) -> Int = { ObsidianSheetFactory.dp(activity, it) }
            h.footerContainer.visibility = View.VISIBLE
            val footerRow = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutDirection = View.LAYOUT_DIRECTION_RTL
                setPadding(dp(16), dp(8), dp(16), dp(12))
            }
            val copyBtn = ObsidianSheetFactory.primaryButton(activity, "نسخ الملخص") {
                ClipboardPulseObserver.markInternalCopy(pack.text)
                val cm = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("Summary-$entityName", pack.text))
                Toast.makeText(activity, "تم النسخ ✅", Toast.LENGTH_SHORT).show()
                h.dialog.dismiss()
            }.apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = dp(8)
                }
            }
            val closeBtn = ObsidianSheetFactory.secondaryButton(activity, "إغلاق") {
                h.dialog.dismiss()
            }.apply {
                layoutParams = LinearLayout.LayoutParams(dp(96), ViewGroup.LayoutParams.WRAP_CONTENT)
            }
            footerRow.addView(copyBtn)
            footerRow.addView(closeBtn)
            h.footerContainer.addView(footerRow)
        }
    }
}
