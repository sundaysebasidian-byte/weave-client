package io.weave.client.ui

import io.weave.client.R

import androidx.compose.ui.res.stringResource

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.webkit.WebSettings
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.net.toUri
import io.weave.client.domain.WeaveLanguage
import io.weave.client.core.ipquality.IpAddressValidator
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicBoolean

internal data class BrowserIceCandidate(
    val type: String,
    val protocol: String,
    val address: String,
)

internal data class BrowserPrivacyResult(
    val userAgent: String,
    val platform: String,
    val languages: String,
    val timezone: String,
    val screen: String,
    val hardware: String,
    val clientHints: String,
    val privacySignals: String,
    val canvasHash: String,
    val webGl: String,
    val webrtcSupported: Boolean,
    val candidates: List<BrowserIceCandidate>,
    val error: String?,
    /** The page asked a STUN server, so finding no public address is a result and not a gap. */
    val stunAsked: Boolean = false,
    val generatedAtEpochMillis: Long = System.currentTimeMillis(),
)

@Composable
internal fun BrowserPrivacyLabDialog(
    exitProbe: IpQualityProbeState,
    onCompleted: (BrowserPrivacyResult) -> Unit = {},
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val language = LocalWeaveLanguage.current
    var webView by remember { mutableStateOf<WebView?>(null) }
    var result by remember { mutableStateOf<BrowserPrivacyResult?>(null) }
    var failure by remember { mutableStateOf<String?>(null) }
    var probeRunId by remember { mutableIntStateOf(0) }

    fun localized(source: String): String = localizeWeaveText(source, language)
    fun openExternal(url: String) {
        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, url.toUri())) }
    }

    DisposableEffect(webView) {
        // Capture the instance owned by this effect. Reading the mutable state in onDispose
        // destroys the newly created WebView when onCreated() triggers the first recomposition.
        val ownedWebView = webView
        onDispose {
            releasePrivacyProbeWebView(ownedWebView)
        }
    }

    WeaveDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(WeaveIcons.Shield, contentDescription = null) },
        title = { Text(localized("浏览器隐私实验室")) },
        text = {
            LazyColumn(
                modifier = Modifier.heightIn(max = 590.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                item {
                    Text(
                        stringResource(R.string.privacy_local_probe),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 12.sp,
                        lineHeight = 18.sp,
                    )
                }
                item {
                    key(probeRunId) {
                        PrivacyProbeWebView(
                            onCreated = { webView = it },
                            onResult = {
                                releasePrivacyProbeWebView(webView)
                                webView = null
                                failure = null
                                result = it
                                onCompleted(it)
                            },
                            onError = {
                                releasePrivacyProbeWebView(webView)
                                webView = null
                                failure = it
                            },
                        )
                    }
                }
                if (result == null && failure == null) {
                    item {
                        Row {
                            CircularProgressIndicator(
                                modifier = Modifier.height(18.dp).width(18.dp),
                                strokeWidth = 2.dp,
                            )
                            Spacer(Modifier.width(9.dp))
                            Text(localized("正在收集本机浏览器表面与 ICE 候选…"), fontSize = 12.sp)
                        }
                    }
                }
                failure?.let { message ->
                    item {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                localized(message),
                                color = MaterialTheme.colorScheme.error,
                                fontSize = 12.sp,
                            )
                            TextButton(
                                onClick = {
                                    failure = null
                                    result = null
                                    probeRunId++
                                },
                            ) {
                                Text(localized("重新检测"))
                            }
                        }
                    }
                }
                result?.let { report ->
                    item { BrowserIdentitySummary(report, language) }
                    item { WebRtcExitCrossCheck(report, exitProbe, language) }
                    item {
                        Text(
                            localized("WebRTC 候选"),
                            style = MaterialTheme.typography.titleSmall,
                        )
                    }
                    if (!report.webrtcSupported) {
                        item { Text(localized("当前 WebView 不支持 RTCPeerConnection，结果未知。"), fontSize = 12.sp) }
                    } else if (report.candidates.isEmpty()) {
                        item {
                            Text(
                                stringResource(R.string.privacy_no_candidates),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                fontSize = 12.sp,
                                lineHeight = 18.sp,
                            )
                        }
                    } else {
                        items(
                            items = report.candidates,
                            contentType = { "ice-candidate" },
                        ) { candidate ->
                            Text(
                                "${candidate.type.ifBlank { "unknown" }} · ${candidate.protocol.ifBlank { "—" }} · ${candidate.address.ifBlank { "mDNS / hidden" }}",
                                fontSize = 12.sp,
                            )
                        }
                        item {
                            Text(
                                localized("host 数字地址会暴露本地网络表面；srflx 通常是当前 WebRTC 公网出口，必须与 VPN 出口对照后才能判断泄漏。"),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                style = MaterialTheme.typography.bodySmall,
                                lineHeight = 17.sp,
                            )
                        }
                    }
                    report.error?.let { message ->
                        item { Text(message, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                    }
                }
                item {
                    Text(
                        localized("在真实浏览器中复核"),
                        style = MaterialTheme.typography.titleSmall,
                    )
                }
                item {
                    Text(
                        stringResource(R.string.privacy_external_browser),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall,
                        lineHeight = 17.sp,
                    )
                }
                item {
                    Text(
                        stringResource(R.string.privacy_dns_external),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall,
                        lineHeight = 17.sp,
                    )
                }
                item {
                    Text(
                        stringResource(R.string.privacy_external_route_scope),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall,
                        translate = false,
                    )
                }
                items(
                    items = listOf(
                        "DNS 泄漏测试" to "https://www.dnsleaktest.com/",
                        "WebRTC 泄漏测试" to "https://browserleaks.com/webrtc",
                        "浏览器身份表面" to "https://browserleaks.com/javascript",
                    ),
                    key = { it.second },
                    contentType = { "external-privacy-test" },
                ) { (label, url) ->
                    TextButton(
                        onClick = { openExternal(url) },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(localized(label), modifier = Modifier.weight(1f))
                        Icon(Icons.Rounded.ChevronRight, modifier = Modifier.mirrorInRtl(), contentDescription = null)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(localized("完成")) } },
    )
}

@Composable
internal fun BrowserIdentitySummary(result: BrowserPrivacyResult, language: WeaveLanguage) {
    fun l(source: String) = localizeWeaveText(source, language)
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(l("浏览器身份表面"), style = MaterialTheme.typography.titleSmall)
        Text("UA  ${result.userAgent}", style = MaterialTheme.typography.bodySmall, maxLines = 3)
        Text("${l("平台")}  ${result.platform} · ${result.languages}", style = MaterialTheme.typography.bodySmall)
        Text("${l("时区 / 屏幕")}  ${result.timezone} · ${result.screen}", style = MaterialTheme.typography.bodySmall)
        Text("${l("硬件提示")}  ${result.hardware}", style = MaterialTheme.typography.bodySmall)
        Text("${l("客户端提示")}  ${result.clientHints}", style = MaterialTheme.typography.bodySmall, maxLines = 2)
        Text("${l("隐私信号")}  ${result.privacySignals}", style = MaterialTheme.typography.bodySmall, maxLines = 2)
        Text("Canvas  ${result.canvasHash} · WebGL  ${result.webGl}", style = MaterialTheme.typography.bodySmall, maxLines = 2)
        Text(
            l("这些字段组合后可能用于跨站指纹识别；本页只在本机展示，不保存唯一标识。"),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodySmall,
            lineHeight = 17.sp,
        )
    }
}

@Composable
internal fun WebRtcExitCrossCheck(
    result: BrowserPrivacyResult,
    exitProbe: IpQualityProbeState,
    language: WeaveLanguage,
) {
    fun l(source: String) = localizeWeaveText(source, language)
    val check = webRtcCrossCheck(
        result = result,
        browserRunning = false,
        exitAddresses = exitProbe.webRtcExitAddresses(),
        exitRunning = exitProbe.running,
    )
    val scheme = MaterialTheme.colorScheme
    val (message, color) = when (check.verdict) {
        WebRtcVerdict.RUNNING -> l("正在读取 HTTPS 代理出口…") to scheme.onSurfaceVariant
        WebRtcVerdict.HOST_EXPOSED -> stringResource(R.string.privacy_webrtc_host_exposed) to scheme.error
        WebRtcVerdict.MISMATCH -> l("WebRTC 公网候选与 HTTPS 代理出口不一致，请检查分流或泄漏。") to scheme.error
        WebRtcVerdict.MATCHES_EXIT -> l("WebRTC 公网候选与 HTTPS 代理出口一致。") to scheme.secondary
        WebRtcVerdict.EXIT_UNKNOWN -> l("未取得可比对的 HTTPS 代理出口，WebRTC 结果保持未知。") to scheme.tertiary
        WebRtcVerdict.UNAVAILABLE -> l(
            if (!result.webrtcSupported) "当前 WebView 不支持 RTCPeerConnection，结果未知。"
            else "浏览器检测已中断，请重新检测",
        ) to scheme.tertiary
        WebRtcVerdict.HIDDEN -> stringResource(R.string.privacy_webrtc_hidden_detail) to scheme.secondary
        WebRtcVerdict.NO_PUBLIC_CANDIDATE, WebRtcVerdict.NOT_TESTED ->
            l("未取得可比对的 WebRTC 公网候选，不作无泄漏结论。") to scheme.tertiary
    }
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(l("出口交叉验证"), style = MaterialTheme.typography.titleSmall)
        Text(message, color = color, fontSize = 13.sp, lineHeight = 18.sp, translate = false)
        if (check.exit.isNotEmpty()) {
            Text("HTTPS  ${check.exit.joinToString()}", fontSize = 12.sp, translate = false)
        }
        if (check.reflected.isNotEmpty()) {
            Text("WebRTC  ${check.reflected.joinToString()}", fontSize = 12.sp, translate = false)
        }
        if (check.exposedHosts.isNotEmpty()) {
            Text("host  ${check.exposedHosts.joinToString()}", color = scheme.error, fontSize = 12.sp, translate = false)
        }
        if (check.unmatchedHosts.isNotEmpty()) {
            Text(stringResource(R.string.privacy_webrtc_unmatched_host), color = scheme.error, fontSize = 12.sp, translate = false)
            Text("host  ${check.unmatchedHosts.joinToString()}", color = scheme.error, fontSize = 12.sp, translate = false)
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
internal fun PrivacyProbeWebView(
    canStart: () -> Boolean = { true },
    onCreated: (WebView) -> Unit,
    onResult: (BrowserPrivacyResult) -> Unit,
    onError: (String) -> Unit,
) {
    AndroidView(
        // A one-pixel-high page that takes no room. Without the clip its renderer paints over the
        // whole area above it, hiding the screen's header while the check runs.
        modifier = Modifier.layout { measurable, constraints ->
            val placeable = measurable.measure(constraints.copy(minHeight = 1, maxHeight = 1))
            layout(placeable.width, 0) { placeable.place(0, 0) }
        }.clipToBounds().fillMaxWidth(),
        factory = { context ->
            PrivacyProbeHostWebView(context).apply {
                setBackgroundColor(android.graphics.Color.TRANSPARENT)
                settings.javaScriptEnabled = true
                settings.allowFileAccess = false
                settings.allowContentAccess = false
                settings.domStorageEnabled = false
                settings.setGeolocationEnabled(false)
                settings.mediaPlaybackRequiresUserGesture = true
                settings.blockNetworkImage = true
                settings.blockNetworkLoads = true
                settings.cacheMode = WebSettings.LOAD_NO_CACHE
                settings.setSupportMultipleWindows(false)
                settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                settings.safeBrowsingEnabled = true
                android.webkit.CookieManager.getInstance().setAcceptThirdPartyCookies(this, false)
                val client = PrivacyProbeClient(
                    onResult = onResult,
                    onError = onError,
                )
                probeClient = client
                webViewClient = client
                // Publish the instance before loading HTML. A very fast WebView callback must
                // still be owned by the current composition so it can be cancelled safely.
                onCreated(this)
                if (canStart()) {
                    client.armLoadDeadline(this)
                    loadDataWithBaseURL("https://weave.invalid/", PRIVACY_PROBE_HTML, "text/html", "UTF-8", null)
                } else {
                    post { onError("网络尚未就绪，请连接并等待恢复后重试") }
                }
            }
        },
        onRelease = ::releasePrivacyProbeWebView,
    )
}

/**
 * WebView callbacks can outlive a Compose item by a few frames. Always cancel the client before
 * destroying the view; otherwise a delayed evaluateJavascript/postDelayed callback can touch a
 * destroyed Chromium instance and crash the process on some Android WebView releases.
 */
internal fun releasePrivacyProbeWebView(view: WebView?) {
    view ?: return
    val host = view as? PrivacyProbeHostWebView
    if (host != null && host.released.compareAndSet(false, true)) {
        host.probeClient?.cancel(view)
    } else if (host != null) {
        return
    }
    runCatching { view.stopLoading() }
    runCatching { view.webViewClient = WebViewClient() }
    runCatching { view.loadUrl("about:blank") }
    runCatching { view.removeAllViews() }
    runCatching { view.destroy() }
}

internal class PrivacyProbeHostWebView(context: Context) : WebView(context) {
    val released = AtomicBoolean(false)
    var probeClient: PrivacyProbeClient? = null
}

internal class PrivacyProbeClient(
    private val onResult: (BrowserPrivacyResult) -> Unit,
    private val onError: (String) -> Unit,
) : WebViewClient() {
    private val cancelled = AtomicBoolean(false)
    private val reportDelivered = AtomicBoolean(false)
    private var pollingStarted = false
    private var pendingPoll: Runnable? = null
    private var loadDeadline: Runnable? = null

    fun armLoadDeadline(view: WebView) {
        val guard = Runnable {
            loadDeadline = null
            if (!pollingStarted && isActive(view)) {
                deliverError(view, "浏览器检测超时，请重新检测")
            }
        }
        loadDeadline = guard
        runCatching { view.postDelayed(guard, PROBE_LOAD_DEADLINE_MS) }
    }

    fun cancel(view: WebView) {
        cancelled.set(true)
        reportDelivered.set(true)
        pendingPoll?.let { view.removeCallbacks(it) }
        pendingPoll = null
        loadDeadline?.let { view.removeCallbacks(it) }
        loadDeadline = null
    }

    override fun shouldOverrideUrlLoading(
        view: WebView,
        request: WebResourceRequest,
    ): Boolean = true

    override fun onPageFinished(view: WebView, url: String) {
        loadDeadline?.let { view.removeCallbacks(it) }
        loadDeadline = null
        if (pollingStarted || !isActive(view)) return
        pollingStarted = true
        pollReport(view, attempt = 0)
    }

    override fun onRenderProcessGone(view: WebView, detail: android.webkit.RenderProcessGoneDetail): Boolean {
        // Handle both a renderer crash and a low-memory kill without crashing the VPN process.
        pendingPoll?.let { view.removeCallbacks(it) }
        loadDeadline?.let { view.removeCallbacks(it) }
        loadDeadline = null
        deliverError(view, "浏览器检测已中断，请重新检测")
        releasePrivacyProbeWebView(view)
        return true
    }

    private fun isActive(view: WebView): Boolean =
        // Android's public WebView API does not expose a portable destroyed-state query in all
        // SDK stubs. releasePrivacyProbeWebView() flips this flag before calling destroy(), which
        // is the race we need to close here.
        !cancelled.get() && !reportDelivered.get()

    private fun deliverError(view: WebView, message: String) {
        if (!cancelled.get() && reportDelivered.compareAndSet(false, true)) {
            pendingPoll = null
            loadDeadline = null
            onError(message)
        }
    }

    private fun pollReport(view: WebView, attempt: Int) {
        if (!isActive(view)) return
        try {
            view.evaluateJavascript(
                "(window.__weaveReport ? JSON.stringify(window.__weaveReport) : null)",
            ) { encoded ->
                if (!isActive(view)) return@evaluateJavascript
                val parsed = if (encoded == "null" || encoded.isNullOrBlank()) null
                    else runCatching { parseBrowserResult(encoded) }.getOrNull()
                if (parsed != null) {
                    if (reportDelivered.compareAndSet(false, true)) {
                        pendingPoll = null
                        onResult(parsed)
                    }
                } else if (attempt + 1 < PROBE_MAX_ATTEMPTS) {
                    val next = Runnable {
                        pendingPoll = null
                        pollReport(view, attempt + 1)
                    }
                    pendingPoll = next
                    runCatching {
                        if (!view.postDelayed(next, probePollDelayMillis(attempt))) {
                            pendingPoll = null
                            deliverError(view, "浏览器检测无法调度，请重新检测")
                        }
                    }.onFailure {
                        pendingPoll = null
                        deliverError(view, "浏览器检测无法调度，请重新检测")
                    }
                } else {
                    deliverError(view, "浏览器检测超时，请重新检测")
                }
            }
        } catch (_: RuntimeException) {
            deliverError(view, "浏览器检测已中断，请重新检测")
        }
    }
}

private fun parseBrowserResult(encoded: String): BrowserPrivacyResult {
    require(encoded != "null") { "probe incomplete" }
    val raw = JSONArray("[$encoded]").getString(0)
    val json = JSONObject(raw)
    val candidateJson = json.optJSONArray("candidates") ?: JSONArray()
    val candidates = buildList {
        for (index in 0 until candidateJson.length()) {
            val value = candidateJson.optJSONObject(index) ?: continue
            add(
                BrowserIceCandidate(
                    type = value.optString("type"),
                    protocol = value.optString("protocol"),
                    address = value.optString("address"),
                ),
            )
        }
    }.distinct()
    return BrowserPrivacyResult(
        userAgent = json.optString("userAgent", "—"),
        platform = json.optString("platform", "—"),
        languages = json.optString("languages", "—"),
        timezone = json.optString("timezone", "—"),
        screen = json.optString("screen", "—"),
        hardware = json.optString("hardware", "—"),
        clientHints = json.optString("clientHints", "—"),
        privacySignals = json.optString("privacySignals", "—"),
        canvasHash = json.optString("canvasHash", "—"),
        webGl = json.optString("webGl", "—"),
        webrtcSupported = json.optBoolean("webrtcSupported", false),
        candidates = candidates,
        error = json.optString("error").takeIf(String::isNotBlank),
        stunAsked = json.optBoolean("stunAsked", false),
    )
}

internal fun probePollDelayMillis(attempt: Int): Long = when {
    attempt < 2 -> 50L
    attempt < 4 -> 80L
    attempt < 6 -> 120L
    attempt < 9 -> 200L
    else -> 350L
}

private const val PROBE_MAX_ATTEMPTS = 40
private const val PROBE_LOAD_DEADLINE_MS = 12_000L

private val PRIVACY_PROBE_HTML = """
<!doctype html><meta charset="utf-8"><script>
(async () => {
  const r = {
    userAgent: navigator.userAgent || '',
    platform: navigator.platform || '',
    languages: (navigator.languages || []).join(', '),
    timezone: Intl.DateTimeFormat().resolvedOptions().timeZone || '',
    screen: screen.width + '×' + screen.height + '×' + screen.colorDepth,
    hardware: (navigator.hardwareConcurrency || '?') + ' cores · ' + (navigator.deviceMemory || '?') + ' GB · ' + (navigator.maxTouchPoints || 0) + ' touch',
    clientHints: 'unavailable', privacySignals: 'unavailable',
    canvasHash: 'unavailable', webGl: 'unavailable', webrtcSupported: false, stunAsked: false,
    candidates: [], error: ''
  };
  const hintsTask = (async () => {
    try {
      const uad = navigator.userAgentData;
      if (uad) {
        const hi = await uad.getHighEntropyValues(['architecture','bitness','mobile','model','platform','platformVersion','uaFullVersion']);
        r.clientHints = [hi.platform, hi.platformVersion, hi.architecture, hi.bitness, hi.model, hi.mobile ? 'mobile' : 'desktop'].filter(Boolean).join(' · ');
      }
    } catch (e) { r.clientHints = 'blocked'; }
  })();
  const webrtcTask = (async () => {
    try {
      if (!window.RTCPeerConnection) throw new Error('RTCPeerConnection unavailable');
      r.webrtcSupported = true;
      // Ask like a web page would. Without a server only local addresses can show up.
      const pc = new RTCPeerConnection({iceServers:[{urls:'stun:stun.cloudflare.com:3478'}]});
      r.stunAsked = true;
      try {
        pc.createDataChannel('audit');
        let finishGather;
        const gathered = new Promise(resolve => { finishGather = resolve; });
        pc.onicegatheringstatechange = () => { if (pc.iceGatheringState === 'complete') finishGather(true); };
        pc.onicecandidate = e => {
          if (!e.candidate) { finishGather(true); return; }
          const c = e.candidate;
          const raw = (c.candidate || '').trim().split(/\s+/);
          const typ = raw.indexOf('typ');
          r.candidates.push({
            type: c.type || (typ >= 0 ? raw[typ + 1] : ''),
            protocol: c.protocol || raw[2] || '',
            address: c.address || raw[4] || ''
          });
        };
        await pc.setLocalDescription(await pc.createOffer());
        if (pc.iceGatheringState !== 'complete')
          await Promise.race([gathered, new Promise(resolve => setTimeout(() => resolve(false), 5000))]);
        // A server that stays silent keeps ICE waiting. By now any address would have shown up.
      } finally {
        pc.close();
      }
    } catch (e) { r.error = String(e && e.message ? e.message : e); }
  })();
  try {
    r.privacySignals = [
      'cookies=' + (navigator.cookieEnabled ? 'on' : 'off'),
      'DNT=' + (navigator.doNotTrack || 'unset'),
      'automation=' + (navigator.webdriver ? 'yes' : 'no'),
      'DPR=' + (window.devicePixelRatio || 1),
      'scheme=' + (matchMedia('(prefers-color-scheme: dark)').matches ? 'dark' : 'light')
    ].join(' · ');
  } catch (e) { r.privacySignals = 'blocked'; }
  try {
    const c = document.createElement('canvas'); c.width = 240; c.height = 40;
    const x = c.getContext('2d'); x.textBaseline = 'top'; x.font = '16px sans-serif';
    x.fillStyle = '#16a76c'; x.fillRect(3, 3, 96, 24); x.fillStyle = '#13231d';
    x.fillText('Weave privacy 𝛑', 7, 7);
    const s = c.toDataURL(); let h = 2166136261;
    for (let i = 0; i < s.length; i++) { h ^= s.charCodeAt(i); h = Math.imul(h, 16777619); }
    r.canvasHash = (h >>> 0).toString(16).padStart(8, '0');
  } catch (e) { r.canvasHash = 'blocked'; }
  try {
    const g = document.createElement('canvas').getContext('webgl');
    const d = g && g.getExtension('WEBGL_debug_renderer_info');
    r.webGl = d ? (g.getParameter(d.UNMASKED_VENDOR_WEBGL) + ' / ' + g.getParameter(d.UNMASKED_RENDERER_WEBGL)) : 'masked';
  } catch (e) { r.webGl = 'blocked'; }
  await Promise.all([hintsTask, webrtcTask]);
  window.__weaveReport = r;
})();
</script>
""".trimIndent()
