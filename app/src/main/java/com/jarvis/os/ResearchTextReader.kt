package com.jarvis.os

import android.text.Html
import okhttp3.Call
import okhttp3.CookieJar
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.Proxy
import java.util.concurrent.TimeUnit

/** Explicit, stateless network read. Does not use WebView cookies, auth, cache or redirects. */
internal object ResearchTextReader {
    private val client=OkHttpClient.Builder().cookieJar(CookieJar.NO_COOKIES)
        .proxy(Proxy.NO_PROXY).followRedirects(false).followSslRedirects(false)
        .connectTimeout(8,TimeUnit.SECONDS).readTimeout(12,TimeUnit.SECONDS)
        .callTimeout(20,TimeUnit.SECONDS).build()
    fun request(raw:String):Call? {
        val url=ResearchUrlPolicy.parse(raw)?:return null
        return runCatching{client.newCall(Request.Builder().url(url)
            .header("Accept","text/html, text/plain, application/xhtml+xml")
            .header("User-Agent","JARVIS-Research/3")
            .header("Cache-Control","no-store").get().build())}.getOrNull()
    }
    fun read(call:Call):ResearchEvidence {
        call.execute().use{r->
            require(r.isSuccessful){"HTTP ${r.code}; redirects require manual opening"}
            val body=r.body?:error("Empty response")
            val mime=body.contentType()?.toString()
            require(ResearchReadPolicy.allowedMime(mime)){"Unsupported document type"}
            require(body.contentLength()<=ResearchReadPolicy.MAX_BYTES){"Document too large"}
            val bytes=r.peekBody(ResearchReadPolicy.MAX_BYTES+1).bytes()
            require(bytes.size<=ResearchReadPolicy.MAX_BYTES){"Document too large"}
            val raw=bytes.toString(body.contentType()?.charset(Charsets.UTF_8)?:Charsets.UTF_8)
            val html=mime?.startsWith("text/plain",true)!=true
            val text=(if(html) Html.fromHtml(ResearchReadPolicy.removeActiveMarkup(raw),Html.FROM_HTML_MODE_LEGACY).toString() else raw)
                .trim().take(ResearchReadPolicy.MAX_TEXT)
            require(text.isNotBlank()){"No readable text"}
            return ResearchEvidence(r.request.url.toString(),"",text,System.currentTimeMillis(),"stateless HTTPS read")
        }
    }
}
