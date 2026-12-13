package com.dimas.videodownloader

import android.annotation.SuppressLint
import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayInputStream

private val AD_HINTS = listOf(
    "doubleclick", "googlesyndication", "googleadservices", "adservice",
    "popads", "popcash", "propeller", "exoclick", "adsterra",
    "wpadmngr", "ragtagscanella", "clickadu", "juicyads"
)

private val EMBED_PATTERN = Regex("""https?://[^/]+/e/[A-Za-z0-9_-]+""")

/** Router: jalur cepat HTTP untuk pola /e/{id}, selain itu pakai WebView tersembunyi. */
suspend fun resolveAnyAdLink(context: Context, url: String): ExtractedStream? {
    val path = url.substringBefore('?').lowercase()
    if (path.endsWith(".mp4") || path.endsWith(".m3u8")) {
        return ExtractedStream(sanitizeFileName(path.substringAfterLast('/')), url, url)
    }
    if (EMBED_PATTERN.containsMatchIn(url)) {
        extractVidoyStream(url).getOrNull()?.let { return it }
    }
    return sniffVideoWithWebView(context, url)
}

/** Jalur 1: /e/{id} -> iframe videq_iframe -> /ip129jk -> playerPath (stream.php). */
suspend fun extractVidoyStream(embedUrl: String): Result<ExtractedStream> =
    withContext(Dispatchers.IO) {
        runCatching {
            val mainHtml = httpGet(embedUrl, referer = "https://x.com/")

            val rawTitle = Regex("""<title>(.*?)</title>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
                .find(mainHtml)?.groupValues?.get(1)?.trim().orEmpty()
            val fileName = sanitizeFileName(unescapeHtml(rawTitle))

            fun meta(name: String): String? =
                Regex("""<meta[^>]+(?:property|name)=["']$name["'][^>]+content=["']([^"']+)["']""", RegexOption.IGNORE_CASE)
                    .find(mainHtml)?.groupValues?.get(1)
                    ?: Regex("""<meta[^>]+content=["']([^"']+)["'][^>]+(?:property|name)=["']$name["']""", RegexOption.IGNORE_CASE)
                        .find(mainHtml)?.groupValues?.get(1)
            val thumb = Regex("""<img[^>]*thumbnail[^>]*>""", RegexOption.IGNORE_CASE).find(mainHtml)?.value
                ?.let { tag -> Regex("""(?:data-src|src)=["']([^"']+)["']""").find(tag)?.groupValues?.get(1) }
                ?: meta("og:image") ?: meta("twitter:image")
                ?: Regex("""poster=["']([^"']+)["']""", RegexOption.IGNORE_CASE).find(mainHtml)?.groupValues?.get(1)
            val thumbnailUrl = thumb?.let { runCatching { resolveUrl(embedUrl, unescapeHtml(it)) }.getOrNull() }

            val iframeTag = Regex("""<iframe[^>]*id=["']videq_iframe["'][^>]*>""", RegexOption.IGNORE_CASE)
                .find(mainHtml)?.value ?: error("Iframe videq_iframe tidak ditemukan")
            val iframeSrc = Regex("""src=["']([^"']+)["']""").find(iframeTag)?.groupValues?.get(1)
                ?: error("Atribut src iframe tidak ditemukan")
            val iframeUrl = resolveUrl(embedUrl, unescapeHtml(iframeSrc))

            val iframeHtml = httpGet(iframeUrl, referer = embedUrl)
            val playerPath =
                Regex("""const\s+playerPath\s*=\s*["']([^"']+)["']""").find(iframeHtml)?.groupValues?.get(1)
                    ?: Regex("""<link[^>]+rel=["']prefetch["'][^>]+href=["']([^"']+)["']""")
                        .find(iframeHtml)?.groupValues?.get(1)
                    ?: error("playerPath / stream.php tidak ditemukan")

            ExtractedStream(
                fileName = fileName,
                streamUrl = resolveUrl(iframeUrl, unescapeUnicodeAndHtml(playerPath)),
                referer = iframeUrl,
                thumbnailUrl = thumbnailUrl
            )
        }
    }

private fun rootDomain(host: String) = host.split('.').takeLast(2).joinToString(".")

private val SKIP_ASSET = Regex("""\.(?:jpe?g|png|gif|webp|svg|css|js|ico|woff2?|json|html?)(?:\?|$)""", RegexOption.IGNORE_CASE)

private fun looksLikeMedia(url: String, ignoreStreamPhp: Boolean = false): Boolean {
    val lower = url.lowercase()
    if (AD_HINTS.any { lower.contains(it) }) return false
    val path = lower.substringBefore('?')
    return path.endsWith(".mp4") || path.endsWith(".m3u8") || path.endsWith(".webm") ||
            (!ignoreStreamPhp && lower.contains("stream.php"))
}

private const val PAGE_META_JS = """
(function(){
  function m(p){var e=document.querySelector('meta[property="'+p+'"],meta[name="'+p+'"]');return e&&e.content?e.content:'';}
  var v=document.querySelector('video');
  var i=document.querySelector('img.thumbnail, .video-link img');
  var poster=m('og:image')||m('twitter:image')||(v&&v.poster)||(i&&(i.currentSrc||i.src))||'';
  var h=document.querySelector('h1');
  var title=document.title||m('og:title')||m('twitter:title')||(h&&h.textContent)||'';
  return JSON.stringify({title:title,poster:poster});
})()
"""

/** Baca judul & URL poster dari halaman yang sedang terbuka di WebView. */
private suspend fun readPageMeta(webView: WebView): Pair<String, String> {
    val out = CompletableDeferred<String?>()
    webView.evaluateJavascript(PAGE_META_JS) { out.complete(it) }
    val raw = out.await() ?: return "" to ""
    return try {
        val json = (org.json.JSONTokener(raw).nextValue() as? String)?.let { org.json.JSONObject(it) }
        (json?.optString("title").orEmpty().trim()) to (json?.optString("poster").orEmpty().trim())
    } catch (e: Exception) {
        "" to ""
    }
}

/** Jalur 2: WebView tersembunyi yang memblokir pop-up/iklan lalu mencegat request video. */
@SuppressLint("SetJavaScriptEnabled")
suspend fun sniffVideoWithWebView(
    context: Context,
    targetUrl: String,
    timeoutMs: Long = 30_000L,
    ignoreStreamPhp: Boolean = false,
    /** Abaikan request halaman utama (mis. link .mp4 yang dibuka langsung); tangkap hanya media yang dimuat pemutarnya. */
    ignoreMainFrame: Boolean = false
): ExtractedStream? = withContext(Dispatchers.Main) {
    val found = CompletableDeferred<ExtractedStream?>()
    val handler = Handler(Looper.getMainLooper())
    val targetRoot = rootDomain(Uri.parse(targetUrl).host.orEmpty())
    var pageTitle = ""
    val thumb = java.util.concurrent.atomic.AtomicReference<String?>(null)
    val pageDone = CompletableDeferred<Unit>()

    val webView = WebView(context)
    webView.settings.apply {
        javaScriptEnabled = true
        domStorageEnabled = true
        mediaPlaybackRequiresUserGesture = false
        setSupportMultipleWindows(false)
        javaScriptCanOpenWindowsAutomatically = false
        userAgentString = USER_AGENT
    }
    CookieManager.getInstance().setAcceptCookie(true)

    webView.webChromeClient = object : WebChromeClient() {
        // Tolak semua pop-up / tab baru
        override fun onCreateWindow(
            view: WebView?, isDialog: Boolean, isUserGesture: Boolean, resultMsg: Message?
        ): Boolean = false
    }

    val clickJs = """
        (function(){
          ['.video-link','#btn-get-link','.play-button','.vjs-big-play-button','button.play','video']
            .forEach(function(s){ var e=document.querySelector(s); if(e){ try{ e.click(); }catch(x){} } });
        })();
    """.trimIndent()

    webView.webViewClient = object : WebViewClient() {
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            // Blokir redirect halaman utama ke domain lain (iklan)
            return request.isForMainFrame &&
                    rootDomain(request.url.host.orEmpty()) != targetRoot
        }

        override fun shouldInterceptRequest(
            view: WebView?, request: WebResourceRequest?
        ): WebResourceResponse? {
            val reqUrl = request?.url?.toString() ?: return null
            val lower = reqUrl.lowercase()

            if (AD_HINTS.any { lower.contains(it) }) {
                return WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
            }
            if (ignoreMainFrame && request.isForMainFrame) return null

            // Elemen <video> memuat media dengan header Range / Sec-Fetch-Dest: video
            val byHeader = request.requestHeaders.any {
                it.key.equals("Range", true) ||
                        (it.key.equals("Sec-Fetch-Dest", true) && it.value.equals("video", true))
            } && !SKIP_ASSET.containsMatchIn(lower)
            if ((looksLikeMedia(reqUrl, ignoreStreamPhp) || byHeader) && !found.isCompleted) {
                val referer = request.requestHeaders["Referer"] ?: targetUrl
                found.complete(
                    ExtractedStream(
                        fileName = sanitizeFileName(pageTitle),
                        streamUrl = reqUrl,
                        referer = referer,
                        cookie = CookieManager.getInstance().getCookie(reqUrl),
                        thumbnailUrl = thumb.get()
                    )
                )
            }
            return null
        }

        override fun onPageFinished(view: WebView?, url: String?) {
            pageTitle = view?.title?.trim().orEmpty()
            pageDone.complete(Unit)
            view?.evaluateJavascript(
                """
                (function(){
                  var m=document.querySelector('meta[property="og:image"]'); if(m&&m.content) return m.content;
                  var v=document.querySelector('video'); if(v&&v.poster) return v.poster;
                  var i=document.querySelector('img.thumbnail, .video-link img'); return i?i.src:'';
                })()
                """.trimIndent()
            ) { v ->
                val u = v?.trim('"')?.replace("\\/", "/")
                if (!u.isNullOrBlank() && u.startsWith("http")) thumb.set(u)
            }
            // Klik berulang: tombol play kadang baru muncul setelah skrip halaman jalan
            listOf(500L, 2_000L, 5_000L, 9_000L).forEach { delay ->
                handler.postDelayed({ view?.evaluateJavascript(clickJs, null) }, delay)
            }
        }
    }

    try {
        webView.loadUrl(targetUrl)
        val stream = withTimeoutOrNull(timeoutMs) { found.await() } ?: return@withContext null

        // Request video biasanya tertangkap SEBELUM halaman selesai dimuat, jadi judul & poster
        // belum sempat terbaca. Ambil langsung dari halaman sekarang, sebelum WebView dihancurkan.
        // Tunggu halaman selesai dimuat (maks 3 dtk), lalu baca; ulangi sebentar bila judul masih kosong.
        withTimeoutOrNull(3_000L) { pageDone.await() }
        var meta = withTimeoutOrNull(2_000L) { readPageMeta(webView) } ?: ("" to "")
        repeat(3) {
            if (meta.first.isBlank() && pageTitle.isBlank()) {
                delay(500)
                val again = withTimeoutOrNull(2_000L) { readPageMeta(webView) }
                if (again != null) meta = again.first to again.second.ifBlank { meta.second }
            }
        }

        var result = stream
        val bestTitle = pageTitle.ifBlank { meta.first }
        if (bestTitle.isNotBlank() && isFallbackName(result.fileName)) {
            result = result.copy(fileName = sanitizeFileName(bestTitle))
        }
        if (result.thumbnailUrl == null && meta.second.isNotBlank()) {
            val abs = runCatching { resolveUrl(targetUrl, unescapeHtml(meta.second)) }.getOrNull()
            if (abs != null && abs.startsWith("http")) result = result.copy(thumbnailUrl = abs)
        }
        result
    } finally {
        handler.removeCallbacksAndMessages(null)
        webView.stopLoading()
        webView.destroy()
    }
}