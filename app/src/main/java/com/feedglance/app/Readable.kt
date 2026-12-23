package com.feedglance.app

import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.safety.Safelist
import java.text.DateFormat
import java.util.Date

/** Turns a story into a clean, readable page, and finds the article on a web page when a feed only sends a summary. */
object Readable {

    /** A picture in an article, for the full-screen viewer. */
    data class Picture(val url: String, val caption: String?)

    /** The page, its pictures (for the viewer) and its text in reading order (for Listen). */
    class Page(val html: String, val pictures: List<Picture>, val speech: List<String>)

    /** Colours for the page, from the app's theme, as #RRGGBB. */
    class Colours(val text: String, val muted: String, val background: String, val accent: String, val card: String,
                  val quote: String, val onQuote: String, val divider: String, val highlight: String = "#A0F2E7")

    // ---------------- Full article from the web page ----------------

    /** The article's own text from its web page, or null if it couldn't be found. */
    fun extract(html: String, url: String): String? {
        val doc = Jsoup.parse(html, url)
        doc.select("script, style, noscript, nav, footer, aside, form, button, svg, template, " +
            ".comments, #comments, .comment-list, .related, .related-posts, .share, .sharing, .social, .newsletter, " +
            ".advert, .ad, .ads, .subscribe, .paywall, [aria-hidden=true], [role=navigation], [role=complementary]").remove()
        val selectors = listOf("[itemprop=articleBody]", "article .entry-content", ".entry-content", ".post-content", ".post-body",
            ".article-content", ".article-body", ".article__body", ".story-body", ".c-entry-content", "article", "main", "#content")
        for (sel in selectors) {
            val el = doc.select(sel).maxByOrNull { it.text().length } ?: continue
            if (el.text().length > 500) return tidy(el)
        }
        // Otherwise: the block holding the most paragraph text
        val scores = HashMap<Element, Int>()
        for (p in doc.select("p")) {
            val len = p.text().length
            if (len < 40) continue
            val parent = p.parent() ?: continue
            scores[parent] = (scores[parent] ?: 0) + len
            parent.parent()?.let { scores[it] = (scores[it] ?: 0) + len / 2 }
        }
        val best = scores.maxByOrNull { it.value } ?: return null
        return if (best.value > 400) tidy(best.key) else null
    }

    private fun tidy(el: Element): String {
        el.select("header h1").remove()
        return el.html()
    }

    // ---------------- The reader page ----------------

    private val safelist: Safelist = Safelist.relaxed()
        .addTags("figure", "figcaption", "video", "source", "audio", "iframe", "hr", "mark", "s", "del", "ins",
            "section", "article", "picture", "time", "abbr")
        .addAttributes("video", "src", "poster")
        .addAttributes("source", "src", "type", "srcset")
        .addAttributes("audio", "src")
        .addAttributes("iframe", "src")
        .addAttributes("img", "srcset")
        .addProtocols("iframe", "src", "https", "http")
        .addProtocols("video", "src", "https", "http")
        .addProtocols("source", "src", "https", "http")
        .addProtocols("audio", "src", "https", "http")

    private val youtubeId = Regex("(?:youtube(?:-nocookie)?\\.com/(?:embed/|watch\\?v=|shorts/|v/)|youtu\\.be/)([A-Za-z0-9_-]{11})")
    private val vimeoId = Regex("(?:player\\.)?vimeo\\.com/(?:video/)?(\\d+)")

    fun build(story: Story, body: String?, picturesOn: Boolean, videosInline: Boolean, autoplay: Boolean, serif: Boolean, c: Colours,
              lineHeight: Double = 1.65, margin: Int = 20): Page {
        val base = story.url ?: "https://example.com/"
        val prepared = Jsoup.parseBodyFragment(body ?: "", base)
        // Lazy-loading pictures keep their real address elsewhere
        for (img in prepared.select("img")) {
            val src = img.attr("src")
            val lazy = listOf("data-src", "data-lazy-src", "data-original", "data-url").map { img.attr(it) }.firstOrNull { it.isNotBlank() }
            if ((src.isBlank() || src.startsWith("data:")) && lazy != null) img.attr("src", lazy)
            if (img.attr("src").isBlank() && img.hasAttr("srcset")) img.attr("src", img.attr("srcset").split(",").last().trim().substringBefore(" "))
            if (img.attr("src").isBlank()) {
                // <picture>: take the first source
                val source = img.parent()?.select("source[srcset]")?.firstOrNull()
                if (source != null) img.attr("src", source.attr("srcset").split(",").last().trim().substringBefore(" "))
            }
        }
        val cleaned = Jsoup.clean(prepared.body().html(), base, safelist, Document.OutputSettings().prettyPrint(false))
        val doc = Jsoup.parseBodyFragment(cleaned, base)
        val root = doc.body()

        // Tracking pixels and empty paragraphs
        for (img in root.select("img")) {
            val w = img.attr("width").toIntOrNull(); val h = img.attr("height").toIntOrNull()
            if ((w != null && w <= 2) || (h != null && h <= 2) || img.attr("src").isBlank()) img.remove()
            else { img.removeAttr("width"); img.removeAttr("height"); img.removeAttr("srcset") }
        }
        root.select("source").remove()
        root.select("p:matchesOwn(^\\s*$)").filter { it.children().isEmpty() }.forEach { it.remove() }

        // Embedded videos become a picture with a play button; other embedded frames become a link
        var hasVideo = false
        for (frame in root.select("iframe")) {
            val src = frame.absUrl("src")
            val yt = youtubeId.find(src)?.groupValues?.get(1)
            val vm = vimeoId.find(src)?.groupValues?.get(1)
            when {
                yt != null -> { frame.replaceWith(videoBlock(yt, null, picturesOn)); hasVideo = true }
                vm != null -> { frame.replaceWith(videoBlock(null, vm, picturesOn)); hasVideo = true }
                src.isNotBlank() -> frame.replaceWith(Element("p").appendChild(Element("a").attr("href", src).text("Open the embedded content")))
                else -> frame.remove()
            }
        }
        for (v in root.select("video")) {
            v.attr("controls", "").attr("preload", "none").attr("playsinline", "")
            if (!picturesOn) v.removeAttr("poster")
            hasVideo = true
        }
        root.select("audio").forEach { it.attr("controls", "").attr("preload", "none") }

        // A lead picture or video from the feed that the text doesn't already show
        val leadParts = StringBuilder()
        val storyVideoYt = story.videoUrl?.let { youtubeId.find(it)?.groupValues?.get(1) }
        if (!hasVideo && storyVideoYt != null) {
            leadParts.append(videoBlock(storyVideoYt, null, picturesOn).outerHtml())
        } else if (!hasVideo && story.videoUrl != null && story.videoUrl.endsWith(".mp4", true)) {
            leadParts.append("<video controls preload=\"none\" playsinline src=\"${attr(story.videoUrl)}\"></video>")
        }
        val img = story.imageUrl
        if (img != null && leadParts.isEmpty() && root.select("img").none { sameImage(it.absUrl("src"), img) }) {
            leadParts.append("<figure class=\"lead\"><img src=\"${attr(img)}\" alt=\"\"></figure>")
        }
        if (leadParts.isNotEmpty()) root.prepend(leadParts.toString())

        // Number the pictures for the viewer, and hold them back when pictures are off
        val pictures = mutableListOf<Picture>()
        for (el in root.select("img")) {
            if (el.hasClass("poster")) continue
            val src = el.absUrl("src").ifBlank { el.attr("src") }
            val caption = el.closest("figure")?.selectFirst("figcaption")?.text()?.ifBlank { null } ?: el.attr("alt").ifBlank { null }
            val i = pictures.size
            pictures += Picture(src, caption)
            if (picturesOn) el.attr("data-i", i.toString()).attr("loading", "lazy")
            else el.replaceWith(Element("button").addClass("imgoff").attr("data-src", src).attr("data-i", i.toString()).text("Tap to load picture"))
        }

        // Blocks of text in reading order, for Listen; each is marked so it can be highlighted while it's read
        val speech = mutableListOf(story.title)
        val blockTags = setOf("p", "h2", "h3", "h4", "li", "blockquote", "figcaption", "pre")
        for (el in root.select("p, h2, h3, h4, li, blockquote, figcaption, pre")) {
            if (el.parents().any { it.tagName() in blockTags }) continue
            val text = el.text().trim()
            if (text.length < 2) continue
            el.attr("data-tts", speech.size.toString())
            speech += text
        }

        val date = if (story.published > 0) DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(story.published)) else ""
        val words = root.text().split(Regex("\\s+")).size
        val minutes = maxOf(1, words / 230)
        val meta = listOfNotNull(story.author, date.ifBlank { null }, "$minutes min read").joinToString(" · ")
        val font = if (serif) "'Noto Serif', 'Source Serif Pro', Georgia, serif" else "Roboto, 'Google Sans', sans-serif"
        val html = """<!doctype html><html><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<style>
:root { color-scheme: light dark; }
html, body { margin: 0; padding: 0; background: ${c.background}; color: ${c.text}; }
body { padding: 8px ${margin}px 240px; font-family: $font; font-size: 17px; line-height: $lineHeight; overflow-wrap: break-word; animation: arrive .35s ease-out; }
@keyframes arrive { from { opacity: 0; transform: translateY(12px); } }
@media (prefers-reduced-motion: reduce) { body { animation: none; } }
.speaking { background: ${c.highlight}; border-radius: 8px; box-decoration-break: clone; -webkit-box-decoration-break: clone; transition: background .2s; }
.src { font-family: Roboto, sans-serif; font-size: 14px; font-weight: 500; color: ${c.text}; margin: 6px 0 2px; }
.also { font-weight: 400; color: ${c.muted}; }
.meta { font-family: Roboto, sans-serif; font-size: 13px; color: ${c.muted}; }
h1.title { font-family: Roboto, sans-serif; font-size: 28px; line-height: 1.22; font-weight: 500; margin: 14px 0 16px; }
h1, h2, h3, h4 { font-family: Roboto, sans-serif; font-weight: 500; line-height: 1.3; }
h2 { font-size: 22px; } h3 { font-size: 19px; }
a { color: ${c.accent}; text-decoration-thickness: 1px; text-underline-offset: 2px; }
img { max-width: 100%; height: auto; border-radius: 20px; display: block; margin: 8px auto; background: ${c.card}; }
figure { margin: 18px 0; } figure img { margin: 0; }
figcaption { font-family: Roboto, sans-serif; font-size: 13px; line-height: 1.4; color: ${c.muted}; margin: 8px 4px 0; }
blockquote { margin: 18px 0; padding: 14px 18px; border-radius: 20px; background: ${c.quote}; color: ${c.onQuote}; font-family: Roboto, sans-serif; font-size: 18px; line-height: 1.4; font-weight: 500; }
blockquote p { margin: 0.3em 0; }
pre, code { font-family: 'Roboto Mono', monospace; font-size: 14px; }
pre { background: ${c.card}; padding: 12px 14px; border-radius: 14px; overflow-x: auto; }
hr { border: 0; height: 1px; background: ${c.divider}; margin: 24px 0; }
table { border-collapse: collapse; display: block; overflow-x: auto; font-size: 15px; }
td, th { border-bottom: 1px solid ${c.divider}; padding: 6px 10px; text-align: left; }
video, audio { width: 100%; border-radius: 20px; margin: 12px 0; background: #000; }
.video { position: relative; width: 100%; aspect-ratio: 16 / 9; border-radius: 24px; overflow: hidden; background: #1E302E; margin: 16px 0; }
.video img.poster { width: 100%; height: 100%; object-fit: cover; border-radius: 0; margin: 0; }
.video iframe { position: absolute; inset: 0; width: 100%; height: 100%; border: 0; }
.video .play { position: absolute; left: 50%; top: 50%; width: 64px; height: 64px; margin: -32px 0 0 -32px; border-radius: 32px; background: ${c.background}; box-shadow: 0 4px 14px rgba(0,0,0,.3); }
.video .play::after { content: ""; position: absolute; left: 26px; top: 20px; border-style: solid; border-width: 12px 0 12px 19px; border-color: transparent transparent transparent ${c.accent}; }
.video .tag { position: absolute; left: 12px; top: 12px; padding: 4px 10px; border-radius: 8px; background: rgba(12,18,17,.65); color: #fff; font: 600 12px Roboto, sans-serif; }
.imgoff { display: block; width: 100%; padding: 22px; margin: 12px 0; border: 1px dashed ${c.divider}; border-radius: 20px; background: ${c.card}; color: ${c.muted}; font: 500 14px Roboto, sans-serif; }
.lead img { border-radius: 24px; }
/* Wide screens: text stays about 70 characters a line; the lead picture can go a little wider */
@media (min-width: 720px) { body { max-width: 660px; margin: 0 auto; } }
@media (min-width: 920px) { .lead { margin-left: -90px; margin-right: -90px; } }
</style></head><body>
<div class="src">${esc(story.feedTitle)}${if (story.alsoIn.isNotEmpty()) "<span class=\"also\"> · also in " + esc(story.alsoIn.joinToString(" and ")) + "</span>" else ""}</div>
<div class="meta">${esc(meta)}</div>
<h1 class="title" data-tts="0">${esc(story.title)}</h1>
${root.html()}
<script>
var VIDEOS_INLINE = ${if (videosInline) "true" else "false"};
document.addEventListener('click', function (e) {
  var t = e.target;
  var img = t.closest('img[data-i]');
  if (img && !img.closest('a')) {
    e.preventDefault();
    var r = img.getBoundingClientRect();
    location.href = 'feedglance://picture/' + img.dataset.i + '?x=' + Math.round(r.left) + '&y=' + Math.round(r.top) + '&w=' + Math.round(r.width) + '&h=' + Math.round(r.height);
    return;
  }
  var off = t.closest('.imgoff');
  if (off) { e.preventDefault(); var n = document.createElement('img'); n.src = off.dataset.src; n.dataset.i = off.dataset.i; off.replaceWith(n); return; }
  var v = t.closest('.video');
  if (v) { e.preventDefault(); if (v.dataset.playing) return; if (VIDEOS_INLINE) play(v, false); else location.href = v.dataset.watch; return; }
});
function play(v, muted) {
  v.dataset.playing = '1';
  v.innerHTML = '<iframe src="' + v.dataset.embed + (muted ? '&mute=1' : '') + '" allow="autoplay; fullscreen; encrypted-media; picture-in-picture" allowfullscreen></iframe>';
}
function speaking(i) {
  document.querySelectorAll('.speaking').forEach(function (el) { el.classList.remove('speaking'); });
  if (i < 0) return;
  var el = document.querySelector('[data-tts="' + i + '"]');
  if (el) { el.classList.add('speaking'); el.scrollIntoView({ behavior: 'smooth', block: 'center' }); }
}
${if (autoplay && videosInline) "var first = document.querySelector('.video'); if (first) play(first, true);" else ""}
</script>
</body></html>"""
        return Page(html, pictures, speech)
    }

    private fun videoBlock(youtube: String?, vimeo: String?, picturesOn: Boolean): Element {
        val div = Element("div").addClass("video")
        if (youtube != null) {
            div.attr("data-embed", "https://www.youtube-nocookie.com/embed/$youtube?autoplay=1&playsinline=1")
            div.attr("data-watch", "https://www.youtube.com/watch?v=$youtube")
            if (picturesOn) div.appendChild(Element("img").addClass("poster").attr("src", "https://i.ytimg.com/vi/$youtube/hqdefault.jpg").attr("alt", ""))
        } else {
            div.attr("data-embed", "https://player.vimeo.com/video/$vimeo?autoplay=1")
            div.attr("data-watch", "https://vimeo.com/$vimeo")
        }
        div.appendChild(Element("span").addClass("play"))
        div.appendChild(Element("span").addClass("tag").text("Video"))
        return div
    }

    private fun sameImage(a: String, b: String): Boolean {
        fun key(u: String) = u.substringBefore('?').substringAfterLast('/').substringBeforeLast('.').take(40)
        return a == b || (key(a).length > 6 && key(a) == key(b))
    }

    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
    private fun attr(s: String) = esc(s).replace("\"", "&quot;")

    /** Rough length of the readable text, to decide whether a feed sent only a summary. */
    fun textLength(html: String?): Int = if (html.isNullOrBlank()) 0 else Jsoup.parse(html).text().length
}
