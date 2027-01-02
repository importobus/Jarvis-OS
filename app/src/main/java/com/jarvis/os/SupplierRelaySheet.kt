package com.jarvis.os

import android.app.Activity
import android.graphics.Color
import android.provider.ContactsContract
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog

/**
 * Obsidian v3.0 Bottom Sheet for Supplier Stock Relay:
 * - Supplier directory + 3 1-tap imports (WorkVault SUPPLIER, Android Contacts, Guided WA Label Scan)
 * - Campaign bindings CRUD (Primary/Backup supplier, customer prices, Mode A/B toggle)
 * - Active stock checks queue with 1-tap confirm/cancel
 */
object SupplierRelaySheet {

    fun show(activity: Activity, onChanged: () -> Unit = {}) {
        val appCtx = activity.applicationContext
        val db = JarvisDb.getInstance(appCtx)

        ObsidianBottomSheet.show(
            activity = activity,
            title = "تحويل الموردين وفحص التوفر",
            subtitle = "يسأل المورد تلقائياً • لا يُظهر سعر الجملة للعميل أبداً"
        ) { handle ->
            val d = { v: Int -> ObsidianSheetFactory.dp(activity, v) }

            fun reload() {
                handle.showState(activity, ObsidianBottomSheet.SheetState.LOADING, "جاري تحميل الموردين والحملات...")
                JarvisExecutors.uiDb.execute {
                    val suppliers = runCatching { db.listSuppliers(onlyActive = false) }.getOrDefault(emptyList())
                    val bindings = runCatching { db.listStockCampaignBindings(onlyEnabled = false) }.getOrDefault(emptyList())
                    val activeChecks = runCatching {
                        db.listSupplierStockChecks(
                            limit = 20,
                            states = listOf(
                                SupplierStockClassifier.STATE_AWAITING_CONFIRM,
                                SupplierStockClassifier.STATE_PENDING_SUPPLIER,
                                SupplierStockClassifier.STATE_BACKUP_ASKED,
                                SupplierStockClassifier.STATE_QUEUED_LOCKED,
                                SupplierStockClassifier.STATE_OUT_OF_STOCK,
                                SupplierStockClassifier.STATE_AMBIGUOUS
                            )
                        )
                    }.getOrDefault(emptyList())

                    activity.runOnUiThread {
                        if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                        handle.showState(activity, ObsidianBottomSheet.SheetState.CONTENT)
                        handle.contentContainer.removeAllViews()

                        // 1) Active Checks Queue
                        if (activeChecks.isNotEmpty()) {
                            handle.contentContainer.addView(TextView(activity).apply {
                                text = "طلبات قيد المتابعة (${activeChecks.size})"
                                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                                setTextColor(Color.parseColor(ObsidianSheetFactory.ACCENT_WARNING))
                                setPadding(0, d(4), 0, d(6))
                            })
                            for (chk in activeChecks) {
                                val card = ObsidianSheetFactory.card(activity, paddingDp = 12, bottomMarginDp = 8)
                                val stateAr = checkStateAr(chk.state)
                                card.addView(TextView(activity).apply {
                                    text = "$stateAr • العميل: ${chk.customerName}"
                                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
                                    setTextColor(Color.parseColor(ObsidianSheetFactory.INK_PRIMARY))
                                })
                                val qtyNote = chk.extractedQty?.let { " • الكمية: $it" }.orEmpty()
                                val replyNote = if (chk.supplierReplyRaw.isNotBlank()) "\nرد المورد: ${chk.supplierReplyRaw}" else ""
                                card.addView(TextView(activity).apply {
                                    text = "المورد: ${chk.supplierName}$qtyNote$replyNote"
                                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                                    setTextColor(Color.parseColor(ObsidianSheetFactory.INK_SECONDARY))
                                    setPadding(0, d(2), 0, d(6))
                                })
                                val row = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
                                if (chk.state == SupplierStockClassifier.STATE_AWAITING_CONFIRM ||
                                    chk.state == SupplierStockClassifier.STATE_OUT_OF_STOCK
                                ) {
                                    row.addView(ObsidianSheetFactory.primaryButton(activity, "إرسال للعميل ✅") {
                                        JarvisExecutors.uiDb.execute {
                                            val ok = SupplierStockRelayEngine.confirmAndSendCheck(appCtx, chk.id)
                                            activity.runOnUiThread {
                                                Toast.makeText(activity, if (ok) "تم الإرسال للعميل ✅" else "تعذر الإرسال عبر RemoteInput", Toast.LENGTH_SHORT).show()
                                                onChanged()
                                                reload()
                                            }
                                        }
                                    }.apply {
                                        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                                            marginEnd = d(6)
                                        }
                                    })
                                }
                                row.addView(ObsidianSheetFactory.secondaryButton(
                                    activity,
                                    "إلغاء",
                                    textColorHex = ObsidianSheetFactory.ACCENT_DANGER,
                                    fillHex = ObsidianSheetFactory.TINT_DANGER
                                ) {
                                    JarvisExecutors.uiDb.execute {
                                        SupplierStockRelayEngine.cancelCheck(appCtx, chk.id)
                                        activity.runOnUiThread {
                                            onChanged()
                                            reload()
                                        }
                                    }
                                }.apply {
                                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                                })
                                card.addView(row)
                                handle.contentContainer.addView(card)
                            }
                        }

                        // 2) 3 One-Tap Supplier Imports
                        handle.contentContainer.addView(TextView(activity).apply {
                            text = "استيراد الموردين بضغطة واحدة"
                            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                            setTextColor(Color.parseColor(ObsidianSheetFactory.ACCENT_PRIMARY))
                            setPadding(0, d(8), 0, d(6))
                        })
                        val importsCard = ObsidianSheetFactory.card(activity, paddingDp = 12, bottomMarginDp = 10)
                        importsCard.addView(ObsidianSheetFactory.secondaryButton(activity, "1) استيراد من خزنة العمل (SUPPLIER)") {
                            importFromWorkVault(activity, db) {
                                onChanged()
                                reload()
                            }
                        }.apply {
                            (layoutParams as? LinearLayout.LayoutParams)?.bottomMargin = d(8)
                        })
                        importsCard.addView(ObsidianSheetFactory.secondaryButton(activity, "2) استيراد من جهات اتصال الهاتف") {
                            importFromAndroidContacts(activity, db) {
                                onChanged()
                                reload()
                            }
                        }.apply {
                            (layoutParams as? LinearLayout.LayoutParams)?.bottomMargin = d(8)
                        })
                        importsCard.addView(ObsidianSheetFactory.secondaryButton(activity, "3) فحص تصنيف الموردين في واتساب للأعمال") {
                            if (!ActionEngine.hasService()) {
                                Toast.makeText(activity, "فعّل إذن الحماية (Accessibility) أولاً", Toast.LENGTH_SHORT).show()
                                return@secondaryButton
                            }
                            val msg = ActionEngine.startScanSupplierLabel(activity, "PRIMARY") { names, status ->
                                if (names.isEmpty()) {
                                    Toast.makeText(activity, status, Toast.LENGTH_LONG).show()
                                    return@startScanSupplierLabel
                                }
                                showReviewScannedNamesDialog(activity, db, names) {
                                    onChanged()
                                    reload()
                                }
                            }
                            Toast.makeText(activity, msg, Toast.LENGTH_LONG).show()
                        })
                        handle.contentContainer.addView(importsCard)

                        // 3) Supplier Directory
                        handle.contentContainer.addView(TextView(activity).apply {
                            text = "دليل الموردين (${suppliers.size})"
                            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                            setTextColor(Color.parseColor(ObsidianSheetFactory.ACCENT_PRIMARY))
                            setPadding(0, d(6), 0, d(6))
                        })
                        if (suppliers.isEmpty()) {
                            handle.contentContainer.addView(
                                ObsidianSheetFactory.row(activity, title = "لا يوجد موردون بعد", subtitle = "استورد من الخزنة أو أضف مورداً يدوياً.")
                            )
                        } else {
                            for (sup in suppliers) {
                                handle.contentContainer.addView(
                                    ObsidianSheetFactory.row(
                                        activity,
                                        title = sup.name,
                                        subtitle = "${sup.phone.ifBlank { "بدون رقم" }} • المصدر: ${sup.source}",
                                        trailing = ObsidianSheetFactory.pill(
                                            activity,
                                            if (sup.active) "نشط" else "معطّل",
                                            textColorHex = if (sup.active) ObsidianSheetFactory.ACCENT_SUCCESS else ObsidianSheetFactory.INK_SECONDARY,
                                            fillHex = if (sup.active) ObsidianSheetFactory.TINT_SUCCESS else ObsidianSheetFactory.SURFACE_4
                                        ),
                                        onClick = {
                                            AlertDialog.Builder(activity)
                                                .setTitle(sup.name)
                                                .setMessage("هل تريد حذف هذا المورد من الدليل؟")
                                                .setPositiveButton("حذف") { _, _ ->
                                                    JarvisExecutors.uiDb.execute {
                                                        db.deleteSupplier(sup.id)
                                                        activity.runOnUiThread {
                                                            onChanged()
                                                            reload()
                                                        }
                                                    }
                                                }
                                                .setNegativeButton("إلغاء", null)
                                                .show()
                                        }
                                    )
                                )
                            }
                        }

                        // 4) Campaign Bindings
                        handle.contentContainer.addView(TextView(activity).apply {
                            text = "الحملات والمنتجات المرتبطة (${bindings.size})"
                            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                            setTextColor(Color.parseColor(ObsidianSheetFactory.ACCENT_PRIMARY))
                            setPadding(0, d(10), 0, d(6))
                        })
                        if (bindings.isEmpty()) {
                            handle.contentContainer.addView(
                                ObsidianSheetFactory.row(activity, title = "لا توجد حملات مرتبطة بعد")
                            )
                        } else {
                            for (b in bindings) {
                                val modeLabel = if (b.autoReplyMode == SupplierStockClassifier.MODE_AUTO_AVAILABLE) {
                                    "Mode B: رد تلقائي (متوفر فقط)"
                                } else {
                                    "Mode A: تأكيد بلمسة واحدة"
                                }
                                val supName = suppliers.firstOrNull { it.id == b.primarySupplierId }?.name ?: "#${b.primarySupplierId}"
                                val priceStr = b.customerPriceYer?.let { "${it.toLong()} ريال" }
                                    ?: b.customerPriceUsd?.let { "${it} دولار" } ?: "بدون سعر"
                                handle.contentContainer.addView(
                                    ObsidianSheetFactory.row(
                                        activity,
                                        title = "${b.campaignName} • $priceStr",
                                        subtitle = "كلمات: ${b.keywordsRaw}\nالمورد: $supName • $modeLabel",
                                        onClick = {
                                            val nextMode = if (b.autoReplyMode == SupplierStockClassifier.MODE_AUTO_AVAILABLE) {
                                                SupplierStockClassifier.MODE_CONFIRM
                                            } else {
                                                SupplierStockClassifier.MODE_AUTO_AVAILABLE
                                            }
                                            JarvisExecutors.uiDb.execute {
                                                db.setStockCampaignBindingMode(b.id, nextMode)
                                                activity.runOnUiThread {
                                                    Toast.makeText(
                                                        activity,
                                                        if (nextMode == SupplierStockClassifier.MODE_AUTO_AVAILABLE) "تم التبديل إلى Mode B (تلقائي عند المتوفر فقط)" else "تم التبديل إلى Mode A (تأكيد بلمسة)",
                                                        Toast.LENGTH_SHORT
                                                    ).show()
                                                    onChanged()
                                                    reload()
                                                }
                                            }
                                        }
                                    )
                                )
                            }
                        }
                    }
                }
            }

            // Footer buttons
            val footerRow = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
            footerRow.addView(ObsidianSheetFactory.secondaryButton(activity, "+ مورد يدوي") {
                showAddSupplierDialog(activity, db) {
                    onChanged()
                    reload()
                }
            }.apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = d(8)
                }
            })
            footerRow.addView(ObsidianSheetFactory.primaryButton(activity, "+ ربط حملة بمورد") {
                JarvisExecutors.uiDb.execute {
                    val sups = db.listSuppliers(onlyActive = true)
                    activity.runOnUiThread {
                        if (sups.isEmpty()) {
                            Toast.makeText(activity, "أضف مورداً واحداً على الأقل أولاً", Toast.LENGTH_SHORT).show()
                        } else {
                            showAddBindingDialog(activity, db, sups) {
                                onChanged()
                                reload()
                            }
                        }
                    }
                }
            }.apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            handle.footerContainer.addView(footerRow)
            reload()
        }
    }

    private fun checkStateAr(state: String): String = when (state) {
        SupplierStockClassifier.STATE_PENDING_SUPPLIER -> "⏳ بانتظار المورد"
        SupplierStockClassifier.STATE_QUEUED_LOCKED -> "🔒 مجدول بعد فتح القفل"
        SupplierStockClassifier.STATE_BACKUP_ASKED -> "🔁 تم سؤال الاحتياطي"
        SupplierStockClassifier.STATE_AWAITING_CONFIRM -> "✅ متوفر — جاهز للتأكيد"
        SupplierStockClassifier.STATE_OUT_OF_STOCK -> "⚠️ غير متوفر"
        SupplierStockClassifier.STATE_AMBIGUOUS -> "❓ يحتاج مراجعة"
        else -> state
    }

    private fun importFromWorkVault(activity: Activity, db: JarvisDb, onDone: () -> Unit) {
        JarvisExecutors.uiDb.execute {
            val entities = runCatching { WorkVaultRepository.listEntities(activity.applicationContext) }.getOrDefault(emptyList())
            val suppliers = entities.filter { it.entityType == VaultEntityType.SUPPLIER }
            var added = 0
            for (e in suppliers) {
                val phoneGuess = e.notes.filter { it.isDigit() || it == '+' }.take(15).takeIf { it.length >= 7 }.orEmpty()
                if (db.upsertSupplier(name = e.name, phone = phoneGuess, source = "WORK_VAULT", notes = e.notes) > 0L) added++
            }
            activity.runOnUiThread {
                Toast.makeText(
                    activity,
                    if (added > 0) "تم استيراد $added مورد من خزنة العمل ✅" else "لا يوجد موردون (SUPPLIER) في خزنة العمل بعد.",
                    Toast.LENGTH_SHORT
                ).show()
                onDone()
            }
        }
    }

    private fun importFromAndroidContacts(activity: Activity, db: JarvisDb, onDone: () -> Unit) {
        if (!PhoneContactsHelper.hasReadContactsPermission(activity)) {
            Toast.makeText(activity, "امنح إذن جهات الاتصال أولاً من إعدادات التطبيق.", Toast.LENGTH_SHORT).show()
            return
        }
        JarvisExecutors.uiDb.execute {
            val found = ArrayList<Pair<String, String>>()
            runCatching {
                activity.contentResolver.query(
                    ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                    arrayOf(
                        ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                        ContactsContract.CommonDataKinds.Phone.NUMBER
                    ),
                    null,
                    null,
                    "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} ASC"
                )?.use { c ->
                    while (c.moveToNext() && found.size < 200) {
                        val name = c.getString(0)?.trim().orEmpty()
                        val phone = c.getString(1)?.trim().orEmpty()
                        if (name.isNotEmpty() && phone.isNotEmpty()) found.add(name to phone)
                    }
                }
            }
            activity.runOnUiThread {
                if (found.isEmpty()) {
                    Toast.makeText(activity, "لا توجد جهات اتصال بأرقام.", Toast.LENGTH_SHORT).show()
                    return@runOnUiThread
                }
                val labels = found.map { "${it.first} (${it.second})" }.toTypedArray()
                val checked = BooleanArray(found.size) { false }
                AlertDialog.Builder(activity)
                    .setTitle("اختر الموردين من الهاتف")
                    .setMultiChoiceItems(labels, checked) { _, which, isChecked -> checked[which] = isChecked }
                    .setPositiveButton("استيراد المحدد") { _, _ ->
                        JarvisExecutors.uiDb.execute {
                            var count = 0
                            for (i in found.indices) {
                                if (checked[i]) {
                                    db.upsertSupplier(found[i].first, found[i].second, source = "CONTACTS")
                                    count++
                                }
                            }
                            activity.runOnUiThread {
                                Toast.makeText(activity, "تم استيراد $count مورد ✅", Toast.LENGTH_SHORT).show()
                                onDone()
                            }
                        }
                    }
                    .setNegativeButton("إلغاء", null)
                    .show()
            }
        }
    }

    private fun showReviewScannedNamesDialog(
        activity: Activity,
        db: JarvisDb,
        names: List<String>,
        onDone: () -> Unit
    ) {
        val checked = BooleanArray(names.size) { true }
        AlertDialog.Builder(activity)
            .setTitle("مراجعة أسماء تصنيف الموردين (${names.size})")
            .setMultiChoiceItems(names.toTypedArray(), checked) { _, which, isChecked -> checked[which] = isChecked }
            .setPositiveButton("حفظ المحدد") { _, _ ->
                JarvisExecutors.uiDb.execute {
                    var count = 0
                    for (i in names.indices) {
                        if (checked[i]) {
                            db.upsertSupplier(name = names[i], source = "WA_LABEL")
                            count++
                        }
                    }
                    activity.runOnUiThread {
                        Toast.makeText(activity, "تم حفظ $count مورد من التصنيف ✅", Toast.LENGTH_SHORT).show()
                        onDone()
                    }
                }
            }
            .setNegativeButton("إلغاء", null)
            .show()
    }

    private fun showAddSupplierDialog(activity: Activity, db: JarvisDb, onDone: () -> Unit) {
        val d = { v: Int -> ObsidianSheetFactory.dp(activity, v) }
        val box = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(d(16), d(10), d(16), d(8))
        }
        val etName = EditText(activity).apply { hint = "اسم المورد" }
        val etPhone = EditText(activity).apply {
            hint = "رقم الواتساب (اختياري)"
            inputType = android.text.InputType.TYPE_CLASS_PHONE
        }
        box.addView(etName)
        box.addView(etPhone)
        AlertDialog.Builder(activity)
            .setTitle("إضافة مورد جديد")
            .setView(box)
            .setPositiveButton("حفظ") { _, _ ->
                val name = etName.text.toString().trim()
                if (name.isEmpty()) return@setPositiveButton
                JarvisExecutors.uiDb.execute {
                    db.upsertSupplier(name, etPhone.text.toString().trim(), source = "MANUAL")
                    activity.runOnUiThread { onDone() }
                }
            }
            .setNegativeButton("إلغاء", null)
            .show()
    }

    private fun showAddBindingDialog(
        activity: Activity,
        db: JarvisDb,
        suppliers: List<SupplierDirectoryRow>,
        onDone: () -> Unit
    ) {
        val d = { v: Int -> ObsidianSheetFactory.dp(activity, v) }
        val box = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(d(16), d(10), d(16), d(8))
        }
        val etCampaign = EditText(activity).apply { hint = "اسم المنتج/الحملة" }
        val etKeywords = EditText(activity).apply { hint = "كلمات العميل (مثال: ايفون 15، شاحن 65 واط)" }
        val etPriceYer = EditText(activity).apply {
            hint = "سعر البيع للعميل (ريال يمني)"
            inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL
        }
        val supNames = suppliers.map { it.name }
        val spPrimary = Spinner(activity).apply {
            adapter = ArrayAdapter(activity, android.R.layout.simple_spinner_dropdown_item, supNames)
        }
        val backupNames = listOf("بدون مورد احتياطي") + supNames
        val spBackup = Spinner(activity).apply {
            adapter = ArrayAdapter(activity, android.R.layout.simple_spinner_dropdown_item, backupNames)
        }
        box.addView(etCampaign)
        box.addView(etKeywords)
        box.addView(etPriceYer)
        box.addView(TextView(activity).apply {
            text = "المورد الأساسي:"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(0, d(6), 0, 0)
        })
        box.addView(spPrimary)
        box.addView(TextView(activity).apply {
            text = "المورد الاحتياطي:"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(0, d(6), 0, 0)
        })
        box.addView(spBackup)

        AlertDialog.Builder(activity)
            .setTitle("ربط حملة بمورد")
            .setView(box)
            .setPositiveButton("حفظ") { _, _ ->
                val name = etCampaign.text.toString().trim()
                val kws = etKeywords.text.toString().trim()
                if (name.isEmpty() || kws.isEmpty()) {
                    Toast.makeText(activity, "أدخل اسم المنتج وكلمات البحث", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                val primaryId = suppliers[spPrimary.selectedItemPosition.coerceIn(suppliers.indices)].id
                val backupIdx = spBackup.selectedItemPosition - 1
                val backupId = if (backupIdx in suppliers.indices) suppliers[backupIdx].id else null
                val priceYer = etPriceYer.text.toString().trim().toDoubleOrNull()
                JarvisExecutors.uiDb.execute {
                    db.upsertStockCampaignBinding(
                        campaignName = name,
                        keywordsRaw = kws,
                        primarySupplierId = primaryId,
                        backupSupplierId = backupId,
                        customerPriceYer = priceYer,
                        autoReplyMode = SupplierStockClassifier.MODE_CONFIRM
                    )
                    activity.runOnUiThread { onDone() }
                }
            }
            .setNegativeButton("إلغاء", null)
            .show()
    }
}
