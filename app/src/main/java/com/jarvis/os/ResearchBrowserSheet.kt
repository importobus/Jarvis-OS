package com.jarvis.os

import android.annotation.SuppressLint
import android.app.Activity
import android.graphics.Color
import android.net.Uri
import android.view.View
import android.webkit.*
import android.widget.*
import org.json.JSONTokener

/** User-operated research view. No JS bridge, auto-clicks, model-controlled navigation or downloads. */
internal object ResearchBrowserSheet {
    @SuppressLint("SetJavaScriptEnabled")
    fun show(a:Activity, onDone:()->Unit={}, onCapture: (String)->Boolean) {
        val kit=ObsidianSheetFactory
        fun dp(v:Int)=kit.dp(a,v)
        val ar=a.resources.configuration.locales[0].language=="ar"
        fun l(arText:String,en:String)=if(ar)arText else en
        ObsidianBottomSheet.show(a,l("متصفح البحث","Research browser"),
            l("HTTPS • جلسة WebView عادية؛ القراءة المستقلة دون كوكيز","HTTPS • normal WebView session; stateless read without cookies"),secure=true){ sheet ->
            val body=sheet.contentContainer
            val input=EditText(a).apply {
                hint="https://example.com"
                inputType=android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_URI
                isSingleLine=true
                setTextColor(Color.WHITE)
                textDirection=View.TEXT_DIRECTION_LTR
                isSaveEnabled=false
            }
            val status=TextView(a).apply{setTextColor(Color.WHITE);text=l("أدخل عنوان HTTPS","Enter an HTTPS URL")}
            val web=object:WebView(a){
                override fun onTouchEvent(event:android.view.MotionEvent):Boolean{
                    when(event.actionMasked){
                        android.view.MotionEvent.ACTION_DOWN,android.view.MotionEvent.ACTION_MOVE -> parent?.requestDisallowInterceptTouchEvent(true)
                        android.view.MotionEvent.ACTION_UP,android.view.MotionEvent.ACTION_CANCEL -> parent?.requestDisallowInterceptTouchEvent(false)
                    }
                    return super.onTouchEvent(event)
                }
            }
            var generation=0L
            var closed=false
            var ready=false
            var loadFailed=false
            var requestedUrl:String?=null
            var captured:ResearchEvidence?=null
            var textRead:okhttp3.Call?=null
            var pageUrl:String?=null
            val preview=EditText(a).apply {
                hint=l("النص المستخرج للمراجعة","Extracted text for review")
                setTextColor(Color.WHITE); minLines=3; maxLines=6; isSaveEnabled=false
                filters=arrayOf(android.text.InputFilter.LengthFilter(WorkspacePolicy.LIMIT))
            }
            fun resetCapture(){
                generation++;ready=false;captured=null;preview.setText("")
                textRead?.cancel();textRead=null
            }
            web.settings.apply {
                javaScriptEnabled=false
                allowFileAccess=false;allowContentAccess=false
                javaScriptCanOpenWindowsAutomatically=false;setSupportMultipleWindows(false)
                domStorageEnabled=false;databaseEnabled=false
                mixedContentMode=WebSettings.MIXED_CONTENT_NEVER_ALLOW
                cacheMode=WebSettings.LOAD_NO_CACHE
                safeBrowsingEnabled=true
                setGeolocationEnabled(false)
            }
            CookieManager.getInstance().setAcceptThirdPartyCookies(web,false)
            WebView.setWebContentsDebuggingEnabled(false)
            web.webChromeClient=object:WebChromeClient(){
                override fun onPermissionRequest(request:PermissionRequest){request.deny()}
                override fun onGeolocationPermissionsShowPrompt(origin:String?, callback:GeolocationPermissions.Callback?){callback?.invoke(origin,false,false)}
            }
            web.webViewClient=object:WebViewClient(){
                override fun shouldOverrideUrlLoading(view:WebView,request:WebResourceRequest):Boolean =
                    ResearchUrlPolicy.parse(request.url.toString())==null
                override fun onPageStarted(view:WebView,url:String?,favicon:android.graphics.Bitmap?){
                    resetCapture();loadFailed=false;pageUrl=url
                    if(ResearchUrlPolicy.parse(url.orEmpty())==null){view.stopLoading();status.text=l("عنوان محظور","Blocked URL");return}
                    status.text=l("جارٍ التحميل…","Loading…")
                }
                override fun onPageFinished(view:WebView,url:String?){
                    if(!closed && !loadFailed && pageUrl==url && ResearchUrlPolicy.parse(url.orEmpty())!=null && view.url==url){
                        ready=true;input.setText(url);status.text=l("تم تحميل الصفحة","Page loaded")
                    }
                }
                override fun doUpdateVisitedHistory(view:WebView,url:String?,isReload:Boolean){
                    if(pageUrl!=url){resetCapture();pageUrl=url}
                }
                override fun onReceivedSslError(view:WebView,handler:SslErrorHandler,error:android.net.http.SslError){
                    handler.cancel();loadFailed=true;resetCapture();status.text=l("فشل التحقق من شهادة الموقع","Site certificate rejected")
                }
                override fun onReceivedError(view:WebView,request:WebResourceRequest,error:WebResourceError){
                    if(request.isForMainFrame){loadFailed=true;resetCapture();status.text=l("تعذر تحميل الصفحة","Page failed to load")}
                }
                override fun onReceivedHttpError(view:WebView,request:WebResourceRequest,errorResponse:WebResourceResponse){
                    if(request.isForMainFrame){loadFailed=true;resetCapture();status.text="HTTP ${errorResponse.statusCode}"}
                }
            }
            web.setDownloadListener{_,_,_,_,_->status.text=l("التحميل غير متاح هنا","Downloads are disabled here")}
            fun btn(text:String,action:()->Unit)=kit.secondaryButton(a,text,onClick=action)
            fun row(vararg views:View){body.addView(LinearLayout(a).apply{orientation=LinearLayout.HORIZONTAL;views.forEach{addView(it,LinearLayout.LayoutParams(0,-2,1f))}})}
            fun navigate(url:String){
                val safe=ResearchUrlPolicy.parse(url)
                if(safe==null){status.text=l("العنوان غير صالح. HTTPS فقط","Invalid URL. HTTPS only");return}
                resetCapture();web.stopLoading();requestedUrl=safe;pageUrl=safe;web.loadUrl(safe)
            }
            body.addView(input)
            row(btn(l("فتح","Open")){navigate(input.text.toString())},btn(l("سابق","Back")){if(web.canGoBack()) {resetCapture();web.goBack()}},btn(l("إيقاف","Stop")){web.stopLoading();loadFailed=true;resetCapture();status.text=l("توقف التحميل","Stopped")})
            body.addView(androidx.appcompat.widget.SwitchCompat(a).apply{
                text=l("السماح بجافاسكربت في هذه النافذة • اختياري","Allow JavaScript in this window • optional")
                setTextColor(Color.WHITE);minimumHeight=dp(48)
                setOnCheckedChangeListener{_,v->
                    resetCapture();web.settings.javaScriptEnabled=v
                    requestedUrl?.let{navigate(web.url?:it)}
                }
            })
            body.addView(status)
            body.addView(btn(l("قراءة نص مستقلة • دون كوكيز","Stateless text read • no cookies")){
                val url=ResearchUrlPolicy.parse(input.text.toString())
                if(url==null){status.text=l("أدخل عنوان HTTPS","Enter HTTPS URL");return@btn}
                androidx.appcompat.app.AlertDialog.Builder(a).setTitle(l("طلب HTTPS مستقل","Independent HTTPS request"))
                    .setMessage(l("سيُطلب العنوان من الموقع دون جلسة دخول أو اتباع التحويلات. يُظهر الخادم عنوان IP؛ ليس وضع تصفح خفيًّا.","Requests this URL without login cookies or redirects. The server sees your IP; this is not anonymous browsing."))
                    .setNegativeButton(l("إلغاء","Cancel"),null)
                    .setPositiveButton(l("قراءة","Read")){_,_->
                        if(closed)return@setPositiveButton
                        web.stopLoading();loadFailed=true;resetCapture()
                        val ticket=generation
                        val call=ResearchTextReader.request(url)?:return@setPositiveButton
                        textRead=call;status.text=l("جارٍ قراءة النص…","Reading text…")
                        JarvisExecutors.cloudNet.execute{
                            val result=runCatching{ResearchTextReader.read(call)}
                            a.runOnUiThread{
                                if(!closed && generation==ticket && textRead===call){
                                    textRead=null
                                    result.onSuccess{capture->captured=capture;preview.setText(capture.text);status.text=l("راجع نص الطلب المستقل","Review independent text")+"\n"+capture.url}
                                        .onFailure{status.text=l("تعذرت القراءة؛ قد يحتاج الموقع جافاسكربت أو تسجيل دخول","Text read failed; site may require JavaScript or login")}
                                }
                            }
                        }
                    }.show()
            })
            body.addView(btn(l("بحث ويب • DuckDuckGo","Web search • DuckDuckGo")){
                val q=input.text.toString().trim()
                if(q.isBlank() || q.length>512){status.text=l("اكتب كلمات البحث","Enter search terms");return@btn}
                androidx.appcompat.app.AlertDialog.Builder(a).setTitle(l("إرسال كلمات البحث إلى DuckDuckGo؟","Send query to DuckDuckGo?"))
                    .setNegativeButton(l("إلغاء","Cancel"),null)
                    .setPositiveButton(l("بحث","Search")){_,_->if(!closed)navigate("https://duckduckgo.com/?q="+Uri.encode(q))}.show()
            })
            body.addView(web,LinearLayout.LayoutParams(-1,dp(300)))
            body.addView(btn(l("تغيير ارتفاع الصفحة","Resize page")){
                val lp=web.layoutParams;lp.height=if(lp.height==dp(300))dp(480) else dp(300);web.layoutParams=lp
            })
            body.addView(btn(l("استخراج نص الصفحة","Extract page text")){
                val url=web.url
                if(!ready || !web.settings.javaScriptEnabled || ResearchUrlPolicy.parse(url.orEmpty())==null){
                    status.text=l("يلزم تحميل الصفحة والسماح بجافاسكربت","Load a page and allow JavaScript");return@btn
                }
                captured=null;preview.setText("")
                val ticket=++generation
                val title=web.title.orEmpty()
                web.evaluateJavascript("(function(){return (document.body && document.body.innerText || '').slice(0,6500)})()"){ raw ->
                    if(!closed && generation==ticket && web.url==url){
                        val t=runCatching{JSONTokener(raw).nextValue() as? String}.getOrNull().orEmpty()
                        if(t.isNotBlank() && url!=null)captured=ResearchEvidence(url,title,t,System.currentTimeMillis(),"WebView visible text")
                        preview.setText(t)
                        status.text=if(t.isBlank())l("لا يوجد نص ظاهر","No visible text") else l("راجع النص قبل إضافته","Review text before adding")+"\n"+url
                    }
                }
            })
            body.addView(btn(l("فحص روابط الصفحة","Inspect page links")){
                val url=web.url
                if(!ready || !web.settings.javaScriptEnabled || ResearchUrlPolicy.parse(url.orEmpty())==null){
                    status.text=l("حمّل الصفحة وفعّل جافاسكربت","Load page and enable JavaScript");return@btn
                }
                val ticket=++generation
                web.evaluateJavascript("(function(){return JSON.stringify(Array.from(document.querySelectorAll('a[href]')).slice(0,80).map(function(a){return {url:a.href,title:(a.innerText||a.getAttribute('aria-label')||'').slice(0,160)}}))})()"){raw->
                    if(closed || generation!=ticket || web.url!=url)return@evaluateJavascript
                    val links=runCatching{
                        val encoded=JSONTokener(raw).nextValue() as? String ?: "[]"
                        val arr=org.json.JSONArray(encoded)
                        (0 until minOf(arr.length(),80)).mapNotNull{i->
                            val item=arr.optJSONObject(i)?:return@mapNotNull null
                            ResearchUrlPolicy.parse(item.optString("url"))?.let{it to item.optString("title").take(160)}
                        }.distinctBy{it.first}.take(35)
                    }.getOrDefault(emptyList())
                    if(links.isEmpty()){status.text=l("لا توجد روابط HTTPS","No HTTPS links");return@evaluateJavascript}
                    androidx.appcompat.app.AlertDialog.Builder(a).setTitle(l("اختر رابطًا لفتحه","Select a link to open"))
                        .setItems(links.map{(u,t)->(t.ifBlank{u})+"\n"+u}.toTypedArray()){_,index->
                            if(!closed && generation==ticket && web.url==url)navigate(links[index].first)
                        }.setNegativeButton(l("إلغاء","Cancel"),null).show()
                }
            })
            val find=EditText(a).apply{
                hint=l("بحث في الصفحة","Find in page");isSingleLine=true;setTextColor(Color.WHITE)
                isSaveEnabled=false
            }
            body.addView(find)
            row(btn(l("بحث","Find")){if(find.text.isNotBlank())web.findAllAsync(find.text.toString())},
                btn(l("التالي","Next")){web.findNext(true)},btn(l("السابق","Previous")){web.findNext(false)})
            web.setFindListener{active,total,done->if(done && !closed)status.text=" ${if(total==0)0 else active+1} / $total "}
            body.addView(preview)
            row(btn(l("إضافة للمراجع","Add to references")){
                val t=WorkspacePolicy.excerpt(preview.text.toString(),preview.selectionStart,preview.selectionEnd)
                val payload=captured?.export(t)
                if(payload!=null){
                    if(onCapture(payload)){sheet.dialog.dismiss();onDone()}else status.text=l("المرجع ممتلئ؛ اختصر التحديد","Reference full; choose a shorter selection")
                }
                else status.text=l("استخرج نصًا صالحًا أو اختصر المقتطف؛ المصدر مطلوب","Extract valid text or shorten excerpt; source required")
            },btn(l("المتصفح الخارجي","External browser")){
                val url=ResearchUrlPolicy.parse(web.url?:input.text.toString())
                if(url!=null)runCatching{a.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW,Uri.parse(url)))}
                    .onFailure{status.text=l("لا يوجد تطبيق متصفح","Browser unavailable")}
            })
            body.addView(btn(l("فتح بجانب جارفيس","Open adjacent to JARVIS")){
                val url=ResearchUrlPolicy.parse(web.url?:input.text.toString())
                if(url==null){status.text=l("أدخل عنوانًا صالحًا","Enter valid URL");return@btn}
                if(!a.isInMultiWindowMode){status.text=l("فعّل تقسيم الشاشة من نظام Android أولًا","Enter Android split screen first");return@btn}
                runCatching{a.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW,Uri.parse(url))
                    .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT))}
                    .onFailure{status.text=l("تعذر طلب فتح نافذة مجاورة","Adjacent launch unavailable")}
            })
            sheet.dialog.setOnDismissListener{
                closed=true;resetCapture();web.stopLoading()
                (web.parent as? android.view.ViewGroup)?.removeView(web)
                web.destroy()
            }
        }
    }
}
