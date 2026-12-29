package com.jarvis.os

import android.app.Activity
import jarvis.core.TextNorm
import android.content.ContentValues
import android.graphics.Color
import android.widget.*
import androidx.appcompat.app.AlertDialog

/** Explicit review of existing records. Optimistic match prevents stale edits/deletes. */
internal object MemoryReviewSheet {
    private val kit=ObsidianSheetFactory
    fun show(a:Activity, onChanged: () -> Unit = {}){
        ObsidianBottomSheet.show(a,"ذاكرة القرارات / Decision memory","بحث وتعديل وحذف محلي",secure=true){h->
            val b=h.contentContainer
            val db=JarvisDb.getInstance(a.applicationContext)
            val query=EditText(a).apply{hint="كلمات البحث / Query";setTextColor(Color.WHITE);isSingleLine=true;isSaveEnabled=false}
            val status=TextView(a).apply{setTextColor(Color.WHITE)}
            val rows=LinearLayout(a).apply{orientation=LinearLayout.VERTICAL}
            var revision=0L
            var busy=false
            var undo:Triple<Long,String,String>?=null
            val undoButton=kit.secondaryButton(a,"تراجع عن آخر تعديل / Undo last edit"){
                val entry=undo?:return@secondaryButton
                if(busy)return@secondaryButton
                busy=true
                JarvisExecutors.uiDb.execute{
                    val (id,old,current)=entry
                    val restored=runCatching{db.writableDatabase.update("memories",ContentValues().apply{
                        put("content",old);put("content_norm",TextNorm.key(old))
                    },"id=? AND content=?",arrayOf(id.toString(),current))==1}.getOrDefault(false)
                    a.runOnUiThread{
                        busy=false;undo=null
                        if(restored) onChanged()
                        if(h.dialog.isShowing){status.text=if(restored)"تم التراجع؛ أعد البحث" else "تعذر التراجع؛ ربما تغيّر السجل"}
                    }
                }
            }

            fun render(){
                if(busy)return
                val q=query.text.toString().trim()
                val token=++revision
                rows.removeAllViews()
                if(q.length<2){status.text="أدخل حرفين على الأقل";return}
                status.text="بحث…"
                JarvisExecutors.uiDb.execute{
                    val result=runCatching{db.recallMemories(q,30)}
                    a.runOnUiThread{
                        if(!h.dialog.isShowing||token!=revision||q!=query.text.toString().trim())return@runOnUiThread
                        status.text=result.fold({"عدد النتائج: ${it.size}"},{"تعذر البحث"})
                        for(item in result.getOrDefault(emptyList())){
                            val content=TextView(a).apply{
                                text="#${item.id} • ${item.tag} • ${item.origin}\n${java.util.Date(item.createdAtMs)}\n${item.content}";setTextColor(Color.WHITE);setTextIsSelectable(true);textSize=15f
                            }
                            rows.addView(content)
                            fun mutate(update:String?){
                                if(busy)return
                                busy=true;revision++
                                JarvisExecutors.uiDb.execute{
                                    val outcome=runCatching{
                                        val where="id=? AND content=?"
                                        val args=arrayOf(item.id.toString(),item.content)
                                        if(update==null)db.writableDatabase.delete("memories",where,args)
                                        else db.writableDatabase.update("memories",ContentValues().apply{
                                            put("content",update);put("content_norm",TextNorm.key(update))
                                        },where,args)
                                    }.getOrDefault(-1)
                                    a.runOnUiThread{
                                        busy=false
                                        if(outcome==1){
                                            undo=if(update!=null)Triple(item.id,item.content,update) else null
                                            onChanged()
                                        }
                                        if(h.dialog.isShowing){
                                            render()
                                            Toast.makeText(a,if(outcome==1)"تم تحديث الذاكرة" else "تغيّر السجل أو تعذر التعديل؛ أعد البحث",Toast.LENGTH_LONG).show()
                                        }
                                    }
                                }
                            }
                            val actions=LinearLayout(a).apply{orientation=LinearLayout.HORIZONTAL}
                            actions.addView(kit.secondaryButton(a,"تعديل / Edit"){
                                val field=EditText(a).apply{setText(item.content);minLines=3;maxLines=8;isSaveEnabled=false;filters=arrayOf(android.text.InputFilter.LengthFilter(8000))}
                                val dialog=AlertDialog.Builder(a).setTitle("تعديل القرار").setView(field)
                                    .setNegativeButton("إلغاء",null).setPositiveButton("حفظ",null).create()
                                dialog.window?.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
                                dialog.show()
                                dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener{
                                    val v=field.text.toString().trim()
                                    if(v.isBlank())field.error="النص مطلوب" else {dialog.dismiss();mutate(v)}
                                }
                            },LinearLayout.LayoutParams(0,-2,1f))
                            actions.addView(kit.secondaryButton(a,"حذف / Delete"){
                                AlertDialog.Builder(a).setTitle("حذف هذا السجل؟").setMessage("#${item.id}")
                                    .setNegativeButton("رجوع",null).setPositiveButton("حذف"){_,_->mutate(null)}.show()
                            },LinearLayout.LayoutParams(0,-2,1f))
                            rows.addView(actions)
                        }
                    }
                }
            }
            b.addView(query);b.addView(kit.primaryButton(a,"بحث / Search"){render()});b.addView(status);b.addView(undoButton);b.addView(rows)
            h.dialog.setOnDismissListener{revision++;undo=null;onChanged()}
        }
    }
}
