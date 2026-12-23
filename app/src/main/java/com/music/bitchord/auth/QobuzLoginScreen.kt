package com.music.bitchord.auth

import android.annotation.SuppressLint
import android.net.Uri
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.music.bitchord.R
import com.music.bitchord.data.web.QuietWebChromeClient
import java.util.Locale

private const val QOBUZ_LOGIN_URL = "https://play.qobuz.com/login"

private const val QOBUZ_DESKTOP_USER_AGENT =
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

private const val VIEWPORT_DESKTOP_JS = """
(function(){
  try {
    var m = document.querySelector('meta[name="viewport"]');
    if (!m && document.head) {
      m = document.createElement('meta');
      m.name = 'viewport';
      document.head.appendChild(m);
    }
    if (m) {
      m.setAttribute('content', 'width=1280, initial-scale=0.35, minimum-scale=0.2, maximum-scale=3.0, user-scalable=yes');
    }
  } catch (e) {}
})()
"""

private val QOBUZ_COOKIE_URLS = listOf(
    "https://play.qobuz.com",
    "https://www.qobuz.com",
    "https://qobuz.com",
)

private val QOBUZ_LOGIN_HOST_SUFFIXES = listOf(
    "qobuz.com",
    "google.com",
    "gstatic.com",
    "googleapis.com",
    "apple.com",
    "facebook.com",
    "fbcdn.net",
    "recaptcha.net",
    "cloudflare.com",
    "hcaptcha.com",
)

private fun isQobuzLoginHost(uri: Uri?): Boolean {
    if (uri?.scheme != "https") return false
    val host = uri.host?.lowercase(Locale.ROOT) ?: return false
    return QOBUZ_LOGIN_HOST_SUFFIXES.any { host == it || host.endsWith(".$it") }
}

internal fun isQobuzGeoBlockedUrl(url: String?): Boolean {
    if (url.isNullOrBlank()) return false
    val lower = url.lowercase(Locale.ROOT)
    return lower.contains("/unavailable") ||
        lower.contains("not-available") ||
        lower.contains("country-not-supported") ||
        lower.contains("geo-block")
}

private fun isQobuzApiRequest(uri: Uri?): Boolean {
    if (uri?.scheme != "https") return false
    val host = uri.host?.lowercase(Locale.ROOT) ?: return false
    val path = uri.path?.lowercase(Locale.ROOT).orEmpty()
    return (host == "qobuz.com" || host.endsWith(".qobuz.com")) && path.contains("/api.json/")
}

/**
 * Signs the login WebView out of Qobuz without touching YouTube Music, Spotify,
 * or Discord cookies in the shared WebView jar.
 */
fun clearQobuzWebSession() {
    val cookies = CookieManager.getInstance()
    for (url in QOBUZ_COOKIE_URLS) {
        val names = cookies.getCookie(url)?.split(";")
            ?.map { it.substringBefore("=").trim() }
            ?.filter { it.isNotEmpty() }
            .orEmpty()
        for (name in names) {
            val expired = "$name=; Max-Age=0; Expires=Thu, 01 Jan 1970 00:00:00 GMT; Path=/"
            cookies.setCookie(url, expired)
            cookies.setCookie(url, "$expired; Domain=.qobuz.com")
        }
    }
    cookies.flush()
    runCatching {
        val storage = WebStorage.getInstance()
        QOBUZ_COOKIE_URLS.forEach { storage.deleteOrigin(it) }
    }
}

/**
 * In-app Qobuz WebView sign-in.
 *
 * Lets Qobuz's official web login handle Email/Password, Google/Apple SSO, and
 * 2FA, then captures `X-User-Auth-Token` (and `X-App-Id` if present) from the
 * first authenticated API request made by `play.qobuz.com`.
 *
 * Must be hosted as a root overlay (like [SpotifyLoginScreen] and
 * [DiscordLoginScreen]), never inside `hazeSource`.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun QobuzLoginScreen(
    onConnected: (userAuthToken: String, appId: String?) -> Unit,
    modifier: Modifier = Modifier,
) {
    var webView by remember { mutableStateOf<WebView?>(null) }
    var canGoBack by remember { mutableStateOf(false) }
    var geoBlocked by remember { mutableStateOf(false) }

    BackHandler(enabled = canGoBack) {
        webView?.goBack()
    }

    DisposableEffect(Unit) {
        onDispose {
            webView?.apply {
                stopLoading()
                destroy()
            }
            webView = null
        }
    }

    Column(modifier = modifier.fillMaxSize()) {
        if (geoBlocked) {
            Text(
                text = stringResource(R.string.qobuz_geo_blocked_banner),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onErrorContainer,
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.errorContainer)
                    .padding(horizontal = 16.dp, vertical = 10.dp),
            )
        }
        AndroidView(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            factory = { context ->
                WebView(context).apply {
                    layoutParams = ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT,
                    )
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    // Qobuz's web player requires >= 1024px viewport width and rejects mobile UAs.
                    settings.userAgentString = QOBUZ_DESKTOP_USER_AGENT
                    settings.useWideViewPort = true
                    settings.loadWithOverviewMode = true
                    settings.setSupportZoom(true)
                    settings.builtInZoomControls = true
                    settings.displayZoomControls = false
                    setInitialScale(35)
                    setBackgroundColor(0xFF121212.toInt())
                    CookieManager.getInstance().setAcceptCookie(true)
                    CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)

                    webChromeClient = QuietWebChromeClient()
                    val delivered = java.util.concurrent.atomic.AtomicBoolean(false)
                    val reloadedForWidth = java.util.concurrent.atomic.AtomicBoolean(false)

                    webViewClient = object : WebViewClient() {
                        override fun shouldOverrideUrlLoading(
                            view: WebView,
                            request: WebResourceRequest,
                        ): Boolean {
                            val url = request.url
                            if (isQobuzGeoBlockedUrl(url?.toString())) {
                                post { geoBlocked = true }
                            }
                            return !isQobuzLoginHost(url)
                        }

                        override fun onPageStarted(
                            view: WebView,
                            url: String?,
                            favicon: android.graphics.Bitmap?,
                        ) {
                            if (url != null && url.contains("qobuz.com", ignoreCase = true)) {
                                view.evaluateJavascript(VIEWPORT_DESKTOP_JS, null)
                            }
                        }

                        override fun shouldInterceptRequest(
                            view: WebView,
                            request: WebResourceRequest,
                        ): WebResourceResponse? {
                            if (!delivered.get() && isQobuzApiRequest(request.url)) {
                                val headers = request.requestHeaders
                                val rawToken = headers.entries.firstOrNull {
                                    it.key.equals("X-User-Auth-Token", ignoreCase = true)
                                }?.value ?: request.url.getQueryParameter("user_auth_token")
                                val token = com.music.bitchord.data.sources.qobuz.QobuzClient.normalizeAuthToken(rawToken)
                                if (token != null && delivered.compareAndSet(false, true)) {
                                    val appId = headers.entries.firstOrNull {
                                        it.key.equals("X-App-Id", ignoreCase = true)
                                    }?.value?.trim()?.takeIf { it.isNotEmpty() }
                                        ?: request.url.getQueryParameter("app_id")?.trim()?.takeIf { it.isNotEmpty() }
                                    post { onConnected(token, appId) }
                                }
                            }
                            return super.shouldInterceptRequest(view, request)
                        }

                        override fun onPageFinished(view: WebView, url: String?) {
                            canGoBack = view.canGoBack()
                            if (isQobuzGeoBlockedUrl(url)) {
                                geoBlocked = true
                            }
                            if (url != null && url.contains("qobuz.com", ignoreCase = true)) {
                                view.evaluateJavascript(VIEWPORT_DESKTOP_JS, null)
                            }
                            // Detect country-unavailable copy, 1024px desktop gate, or captured API token on play.qobuz.com
                            if (!delivered.get() && url != null && url.contains("qobuz.com", ignoreCase = true)) {
                                view.evaluateJavascript(
                                    """
                                    (function(){
                                      try {
                                        if (!window.__rechordQobuzHooked) {
                                          window.__rechordQobuzHooked = true;
                                          var origFetch = window.fetch;
                                          if (origFetch) {
                                            window.fetch = function(input, init) {
                                              try {
                                                var h = init && init.headers;
                                                if (h) {
                                                  var tok = h['X-User-Auth-Token'] || h['x-user-auth-token'] || (h.get && h.get('X-User-Auth-Token'));
                                                  var aid = h['X-App-Id'] || h['x-app-id'] || (h.get && h.get('X-App-Id'));
                                                  if (tok) window.__rechordQobuzToken = tok;
                                                  if (aid) window.__rechordQobuzAppId = aid;
                                                }
                                              } catch (e) {}
                                              return origFetch.apply(this, arguments);
                                            };
                                          }
                                          var origSetHeader = XMLHttpRequest.prototype.setRequestHeader;
                                          XMLHttpRequest.prototype.setRequestHeader = function(name, value) {
                                            try {
                                              var k = String(name || '').toLowerCase();
                                              if (k === 'x-user-auth-token' && value) window.__rechordQobuzToken = value;
                                              if (k === 'x-app-id' && value) window.__rechordQobuzAppId = value;
                                            } catch (e) {}
                                            return origSetHeader.apply(this, arguments);
                                          };
                                        }
                                        var txt = (document.body && document.body.innerText || '').toLowerCase();
                                        if (txt.indexOf('not available in your country') !== -1 ||
                                            txt.indexOf('unavailable in your country') !== -1 ||
                                            txt.indexOf('not yet available in your country') !== -1) {
                                          return 'geo_blocked';
                                        }
                                        if (txt.indexOf('1024 pixels wide') !== -1) {
                                          return 'too_narrow';
                                        }
                                        var token = window.__rechordQobuzToken || (window.localStorage && (
                                          localStorage.getItem('user_auth_token') ||
                                          localStorage.getItem('qobuz_token')
                                        ));
                                        var appId = window.__rechordQobuzAppId || '';
                                        if (token) return 'token:' + appId + '|' + token;
                                      } catch (e) {}
                                      return '';
                                    })()
                                    """.trimIndent(),
                                ) { raw ->
                                    val cleaned = raw?.trim()?.removeSurrounding("\"") ?: return@evaluateJavascript
                                    when {
                                        cleaned == "geo_blocked" -> geoBlocked = true
                                        cleaned == "too_narrow" && reloadedForWidth.compareAndSet(false, true) -> {
                                            view.setInitialScale(30)
                                            view.evaluateJavascript(VIEWPORT_DESKTOP_JS, null)
                                            view.loadUrl(QOBUZ_LOGIN_URL)
                                        }
                                        cleaned.startsWith("token:") -> {
                                            val payload = cleaned.removePrefix("token:")
                                            val appId = payload.substringBefore('|', "").trim().takeIf { it.isNotEmpty() }
                                            val rawToken = payload.substringAfter('|', payload)
                                            val token = com.music.bitchord.data.sources.qobuz.QobuzClient.normalizeAuthToken(rawToken)
                                            if (token != null && delivered.compareAndSet(false, true)) {
                                                onConnected(token, appId)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    webView = this
                    loadUrl(QOBUZ_LOGIN_URL)
                }
            },
        )
    }
}
