package com.jarvis.os

import android.app.Activity
import android.graphics.Color
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

object UnifiedTaskCenterSheet {
    fun show(activity: Activity, onChanged: () -> Unit = {}) {
        val db = JarvisDb.getInstance(activity)
        val dp: (Int) -> Int = { ObsidianSheetFactory.dp(activity, it) }

        ObsidianBottomSheet.show(
            activity = activity,
            title = "مركز المهام والحملات",
            subtitle = "الحملة النشطة، التذكيرات الذكية، وآخر العمليات"
        ) { h ->
            val bodyBox = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
            h.contentContainer.addView(bodyBox)

            fun render() {
                JarvisExecutors.uiDb.execute {
                    val camp = db.getLatestActiveCampaign()
                    val campProgress = camp?.let { db.getCampaignProgress(it.id) }
                    val campFailed = camp?.let { db.countFailedChunks(it.id) } ?: 0
                    val reminders = runCatching { db.listPendingContextReminders("") }.getOrDefault(emptyList())
                    val audits = runCatching { db.getRecentAuditLogs(12) }.getOrDefault(emptyList())

                    activity.runOnUiThread {
                        if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                        bodyBox.removeAllViews()

                        // 1. Campaign Card
                        val campCard = ObsidianSheetFactory.card(
                            activity,
                            strokeHex = if (camp != null) ObsidianSheetFactory.ACCENT_PRIMARY else ObsidianSheetFactory.BORDER_HAIRLINE,
                            paddingDp = 12,
                            bottomMarginDp = 10
                        )
                        campCard.addView(TextView(activity).apply {
                            text = "الحملة النشطة"
                            setTextColor(Color.parseColor(ObsidianSheetFactory.ACCENT_PRIMARY))
                            textSize = 14f
                            letterSpacing = 0f
                        })
                        if (camp != null && campProgress != null) {
                            val (done, total) = campProgress
                            val profAr = if (camp.accountProfile == "TWIN") "المنسوخ" else "الأساسي"
                            val stAr = when (camp.status) {
                                "RUNNING" -> "قيد التنفيذ"
                                "PAUSED" -> "متوقفة مؤقتاً"
                                "DONE" -> "مكتملة"
                                else -> camp.status
                            }
                            campCard.addView(TextView(activity).apply {
                                text = "حملة #${camp.id} ($profAr) • التقدم: $done/$total • فشل: $campFailed • $stAr"
                                setTextColor(Color.parseColor(ObsidianSheetFactory.INK_PRIMARY))
                                textSize = 13f
                                letterSpacing = 0f
                                setPadding(0, dp(4), 0, dp(8))
                            })
                            val row = LinearLayout(activity).apply {
                                orientation = LinearLayout.HORIZONTAL
                                layoutDirection = View.LAYOUT_DIRECTION_RTL
                            }
                            val resumeBtn = ObsidianSheetFactory.secondaryButton(
                                activity,
                                "استئناف ▶",
                                textColorHex = ObsidianSheetFactory.ACCENT_SUCCESS,
                                fillHex = ObsidianSheetFactory.TINT_SUCCESS,
                                strokeHex = ObsidianSheetFactory.ACCENT_SUCCESS
                            ) {
                                val result = ActionEngine.startOrResumeStatusCampaign(activity, camp.id)
                                Toast.makeText(activity, result, Toast.LENGTH_LONG).show()
                                onChanged()
                                render()
                            }.apply {
                                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                                    marginEnd = dp(8)
                                }
                            }
                            val stopBtn = ObsidianSheetFactory.secondaryButton(
                                activity,
                                "إيقاف فوري ⏹",
                                textColorHex = ObsidianSheetFactory.ACCENT_DANGER,
                                fillHex = ObsidianSheetFactory.TINT_DANGER,
                                strokeHex = ObsidianSheetFactory.ACCENT_DANGER
                            ) {
                                ActionEngine.stopAll("إيقاف من مركز المهام.")
                                JarvisExecutors.uiDb.execute {
                                    db.updateCampaignStatus(camp.id, "PAUSED")
                                    activity.runOnUiThread {
                                        onChanged()
                                        render()
                                    }
                                }
                            }.apply {
                                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                            }
                            row.addView(resumeBtn)
                            row.addView(stopBtn)
                            campCard.addView(row)
                        } else {
                            campCard.addView(TextView(activity).apply {
                                text = "لا توجد حملة واتساب نشطة حالياً."
                                setTextColor(Color.parseColor(ObsidianSheetFactory.INK_SECONDARY))
                                textSize = 13f
                                letterSpacing = 0f
                                setPadding(0, dp(4), 0, 0)
                            })
                        }
                        bodyBox.addView(campCard)

                        // 2. Smart Context Reminders
                        val remCard = ObsidianSheetFactory.card(activity, paddingDp = 12, bottomMarginDp = 10)
                        remCard.addView(TextView(activity).apply {
                            text = "التذكيرات الذكية المعلّقة (${reminders.size})"
                            setTextColor(Color.parseColor(ObsidianSheetFactory.ACCENT_WARNING))
                            textSize = 14f
                            letterSpacing = 0f
                            setPadding(0, 0, 0, dp(4))
                        })
                        if (reminders.isEmpty()) {
                            remCard.addView(TextView(activity).apply {
                                text = "لا توجد تذكيرات معلّقة."
                                setTextColor(Color.parseColor(ObsidianSheetFactory.INK_SECONDARY))
                                textSize = 13f
                                letterSpacing = 0f
                            })
                        } else {
                            reminders.take(8).forEach { r ->
                                remCard.addView(TextView(activity).apply {
                                    text = "• ${r.title.ifBlank { r.command }}"
                                    setTextColor(Color.parseColor(ObsidianSheetFactory.INK_PRIMARY))
                                    textSize = 13f
                                    letterSpacing = 0f
                                    setPadding(0, dp(2), 0, dp(2))
                                })
                            }
                        }
                        bodyBox.addView(remCard)

                        // 3. Recent Audit Log
                        val auditCard = ObsidianSheetFactory.card(activity, paddingDp = 12, bottomMarginDp = 4)
                        auditCard.addView(TextView(activity).apply {
                            text = "آخر العمليات المنفّذة (${audits.size})"
                            setTextColor(Color.parseColor(ObsidianSheetFactory.INK_SECONDARY))
                            textSize = 14f
                            letterSpacing = 0f
                            setPadding(0, 0, 0, dp(4))
                        })
                        if (audits.isEmpty()) {
                            auditCard.addView(TextView(activity).apply {
                                text = "السجل فارغ حالياً."
                                setTextColor(Color.parseColor(ObsidianSheetFactory.INK_MUTED))
                                textSize = 13f
                                letterSpacing = 0f
                            })
                        } else {
                            audits.forEach { line ->
                                auditCard.addView(TextView(activity).apply {
                                    text = "• $line"
                                    setTextColor(Color.parseColor(ObsidianSheetFactory.INK_PRIMARY))
                                    textSize = 12.5f
                                    letterSpacing = 0f
                                    setPadding(0, dp(2), 0, dp(2))
                                })
                            }
                        }
                        bodyBox.addView(auditCard)
                    }
                }
            }

            h.footerContainer.visibility = View.VISIBLE
            val footerWrap = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(16), dp(8), dp(16), dp(12))
            }
            footerWrap.addView(ObsidianSheetFactory.primaryButton(activity, "تحديث الآن") { render() })
            h.footerContainer.addView(footerWrap)

            render()
        }
    }
}
