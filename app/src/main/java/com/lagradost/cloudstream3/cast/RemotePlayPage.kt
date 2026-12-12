package com.lagradost.cloudstream3.cast

/**
 * The page served at `/play/<token>` to a TV browser.
 *
 * Playback still goes through [CastProxyServer]: the page only asks the TV to open a `<video>`
 * pointing back at the same LAN server, so headers, redirects and HLS rewriting keep working.
 * Android types stay out of this object so the markup, escaping and route builders are
 * JVM-tested; the proxy owns sockets, sessions and upstream requests.
 */
internal object RemotePlayPage {
    enum class Mode {
        /** A progressive file the browser can fetch with Range requests. */
        DIRECT,

        /** An HLS playlist. Only browsers with native HLS (Tizen, webOS, Safari) can play it. */
        HLS,

        /** A manifest a browser cannot play without a player library, currently DASH. */
        UNSUPPORTED,
    }

    data class SubtitleTrack(
        val label: String,
        val language: String?,
        val path: String,
    )

    data class PageSpec(
        val title: String,
        val source: String = "",
        val streamPath: String,
        val mimeType: String,
        val mode: Mode = Mode.DIRECT,
        val subtitles: List<SubtitleTrack> = emptyList(),
    )

    private val PLAYABLE_EXTENSIONS = setOf(
        "mp4", "m4v", "mkv", "webm", "ts", "m2ts", "mov", "avi", "flv", "mpg", "mpeg",
        "wmv", "3gp", "ogv",
    )

    fun playPath(token: String): String = "/play/$token"

    fun streamPath(token: String, extension: String): String {
        val clean = extension.trim().lowercase()
        val safe = if (clean in PLAYABLE_EXTENSIONS) clean else "mp4"
        return "/stream/$token/video.$safe"
    }

    fun hlsPath(token: String): String = "/hls/$token/playlist.m3u8"

    fun subtitlePath(token: String, index: Int, format: String = "vtt"): String {
        val ext = if (format.equals("srt", ignoreCase = true)) "srt" else "vtt"
        return "/sub/$token/$index.$ext"
    }

    fun build(spec: PageSpec): String {
        val title = spec.title.trim().ifBlank { "CloudStream" }
        val escapedTitle = escapeHtml(title)
        val escapedSource = escapeHtml(spec.source.trim())
        val noticeShown = spec.mode == Mode.UNSUPPORTED
        val sourceTag = if (spec.mode == Mode.UNSUPPORTED) {
            ""
        } else {
            "<source src=\"${escapeHtml(spec.streamPath)}\" type=\"${escapeHtml(spec.mimeType)}\">"
        }
        val tracks = spec.subtitles.joinToString("") { track ->
            buildString {
                append("<track kind=\"subtitles\" label=\"")
                append(escapeHtml(track.label.trim().ifBlank { "Subtitle" }))
                append('"')
                val lang = track.language?.trim().orEmpty()
                if (lang.isNotEmpty()) {
                    append(" srclang=\"")
                    append(escapeHtml(lang))
                    append('"')
                }
                append(" src=\"")
                append(escapeHtml(track.path))
                append("\">")
            }
        }
        val noticeText = when (spec.mode) {
            Mode.UNSUPPORTED ->
                "This source is a DASH manifest, which a TV browser cannot play on its own. " +
                    "Pick an MP4 or HLS mirror in the app and scan again."
            Mode.HLS ->
                "This browser cannot play HLS directly. Pick an MP4 mirror in the app, " +
                    "or cast from the phone instead."
            Mode.DIRECT ->
                "The browser refused the stream. Check that the phone is still on the same " +
                    "Wi-Fi, then reload this page."
        }
        val hlsFlag = if (spec.mode == Mode.HLS) "1" else "0"

        return buildString {
            append("<!doctype html>\n")
            append("<html lang=\"en\">\n<head>\n")
            append("<meta charset=\"utf-8\">\n")
            append("<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">\n")
            append("<title>").append(escapedTitle).append(" - CloudStream</title>\n")
            append("<style>\n")
            append(":root{color-scheme:dark;}\n")
            append("*{box-sizing:border-box;}\n")
            append("html,body{margin:0;height:100%;background:#08080c;color:#f5f5f7;")
            append("font-family:-apple-system,\"Segoe UI\",Roboto,sans-serif;}\n")
            append("#stage{position:fixed;inset:0;display:flex;flex-direction:column;}\n")
            append("header{display:flex;align-items:center;gap:12px;padding:14px 20px;")
            append("background:linear-gradient(180deg,rgba(0,0,0,.8),rgba(0,0,0,0));}\n")
            append("header h1{font-size:15px;font-weight:600;margin:0;overflow:hidden;")
            append("text-overflow:ellipsis;white-space:nowrap;}\n")
            append("header span{color:#9b9ba4;font-size:12px;white-space:nowrap;}\n")
            append("#player{flex:1;position:relative;background:#000;}\n")
            append("video{width:100%;height:100%;background:#000;}\n")
            append("#notice{position:absolute;inset:0;display:none;flex-direction:column;")
            append("align-items:center;justify-content:center;gap:12px;padding:28px;")
            append("text-align:center;background:rgba(8,8,12,.94);}\n")
            append("#notice.show{display:flex;}\n")
            append("#notice p{margin:0;max-width:540px;color:#d4d4dc;line-height:1.55;}\n")
            append("#notice code{font-size:12px;color:#9b9ba4;word-break:break-all;}\n")
            append("</style>\n</head>\n<body>\n<div id=\"stage\">\n")
            append("<header><h1>").append(escapedTitle).append("</h1>")
            if (escapedSource.isNotEmpty()) {
                append("<span>").append(escapedSource).append("</span>")
            }
            append("</header>\n")
            append("<div id=\"player\">\n")
            append("<video id=\"v\" controls playsinline autoplay preload=\"metadata\" ")
            append("data-hls=\"").append(hlsFlag).append("\" data-unsupported=\"")
            append(if (noticeShown) "1" else "0").append("\" aria-label=\"")
            append(escapedTitle).append("\">\n")
            append(sourceTag).append('\n')
            append(tracks).append('\n')
            append("Your TV browser cannot play this stream.\n")
            append("</video>\n")
            append("<div id=\"notice\"")
            if (noticeShown) append(" class=\"show\"")
            append(" role=\"status\">\n")
            append("<p><strong>").append(escapeHtml(noticeText)).append("</strong></p>\n")
            if (spec.mode != Mode.UNSUPPORTED) {
                append("<code>").append(escapeHtml(spec.streamPath)).append("</code>\n")
            }
            append("</div>\n</div>\n</div>\n")
            append("<script>\n")
            append("(function(){")
            append("var v=document.getElementById('v'),n=document.getElementById('notice');")
            append("function show(){n.classList.add('show');}")
            append("if(v.dataset.unsupported==='1'){show();return;}")
            append("if(v.dataset.hls==='1'&&!v.canPlayType('application/vnd.apple.mpegurl')){show();}")
            append("v.addEventListener('error',show);")
            append("var p=v.play();if(p&&p.catch){p.catch(function(){});}")
            append("})();\n")
            append("</script>\n</body>\n</html>\n")
        }
    }

    fun escapeHtml(value: String): String = buildString(value.length + 16) {
        for (ch in value) {
            when (ch) {
                '&' -> append("&amp;")
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                '"' -> append("&quot;")
                '\'' -> append("&#39;")
                else -> append(ch)
            }
        }
    }
}
