package id.homebase.core.ui.screens.card

import id.homebase.api.util.strictBoolean
import id.homebase.api.util.strictDouble
import id.homebase.api.util.strictLong
import id.homebase.api.util.strictString
import kotlin.math.roundToLong
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

object CardDesign {
    const val POSTER = "poster"
    const val BOARD = "board"
    const val COLLAGE = "collage"
    const val DOSSIER = "dossier"
    const val LINKS = "links"
    const val BENTO = "bento"
    const val COVER = "cover"
    const val PASS = "pass"
    const val TABS = "tabs"
    const val SPINE = "spine"
    const val MONO = "mono"
    val all = listOf(LINKS, POSTER, BOARD, COLLAGE, DOSSIER, BENTO, COVER, PASS, TABS, SPINE, MONO)

    // Mirrors odin-js BANNER_DESIGNS: they always draw a banner, so only its image source is a choice.
    val BANNER_DESIGNS = setOf(BENTO, COVER, PASS, TABS, SPINE, MONO)

    // Native copy of each page's base colour, shown until the page can be probed so the first frame already matches.
    fun baseArgb(design: String): Int = when (design) {
        POSTER -> 0xFF14120F
        COLLAGE -> 0xFFF3EADB
        DOSSIER -> 0xFF0E1013
        LINKS -> 0xFFF1F3F6
        BENTO -> 0xFFECEEE8
        COVER -> 0xFFF2EDE4
        PASS -> 0xFFD7E2EC
        TABS -> 0xFFF6EFE6
        SPINE -> 0xFFFAFAF7
        MONO -> 0xFFF4F1EA
        else -> 0xFF1F4E8C
    }.toInt()

    // The preset ink each page draws on its base colour (odin-js cards/presets.ts).
    fun inkArgb(design: String): Int = when (design) {
        POSTER -> 0xFFF4F0EA
        COLLAGE -> 0xFF3A2E22
        DOSSIER -> 0xFFE9ECF1
        LINKS -> 0xFF1B1F24
        BENTO -> 0xFF1D211C
        COVER -> 0xFF1A1714
        PASS -> 0xFF12202E
        TABS -> 0xFF2B2118
        SPINE -> 0xFF121212
        MONO -> 0xFF26221C
        else -> 0xFFFFFFFF
    }.toInt()

    /** The preset's ground, ink, surface and surface ink as `#RRGGBB`; Poster's translucent surface is flattened onto its ground. */
    fun presetColours(design: String): CardPalette = CardPalette(
        ground = argbToHex(baseArgb(design)),
        ink = argbToHex(inkArgb(design)),
        surface = when (design) {
            POSTER -> posterPresetSurface(argbToHex(baseArgb(POSTER)))
            DOSSIER -> "#22262E"
            TABS -> "#FFFDF9"
            else -> "#FFFFFF"
        },
        surfaceInk = if (design in all && design != BOARD) argbToHex(inkArgb(design)) else "#16304F",
    )
}

@Serializable
data class CardPayload(
    val design: String,
    val data: CardData,
    val audience: CardAudiencePayload? = null,
    val overrides: CardOverrides? = null,
    val visitorPreview: Boolean? = null,
)

@Serializable
data class CardAudiencePayload(val kind: String)

internal val CardAudiencePayload.isCircle: Boolean get() = kind == CIRCLE_KIND

private const val CIRCLE_KIND = "circle"

fun CardAudience.toPayload(): CardAudiencePayload = when (this) {
    CardAudience.Public -> CardAudiencePayload(kind = "public")
    is CardAudience.Circle -> CardAudiencePayload(kind = CIRCLE_KIND)
}

@Serializable
data class CardData(
    val odinId: String,
    val firstName: String? = null,
    val surName: String? = null,
    val displayName: String? = null,
    val headline: String? = null,
    val bio: String? = null,
    val photo: CardImage? = null,
    val header: CardImage? = null,
    val own: CardImage? = null,
    val links: List<CardLink> = emptyList(),
    val socials: List<CardSocial> = emptyList(),
    val posts: List<CardPost> = emptyList(),
)

@Serializable
data class CardImage(val src: String)

@Serializable
data class CardLink(
    val id: String,
    val text: String,
    val target: String,
    val style: String? = null,
    val icon: String? = null,
    val thumb: CardImage? = null,
    val featured: Boolean? = null,
)

@Serializable
data class CardSocial(val type: String, val username: String)

@Serializable
data class CardPost(
    val id: String,
    val href: String,
    val date: Long,
    val title: String? = null,
    val excerpt: String? = null,
    val minutes: Double? = null,
    val type: String? = null,
    val image: CardImage? = null,
)

sealed interface CardEvent {
    data object Loaded : CardEvent
    data class Ready(val layout: String, val ms: Long) : CardEvent
    data class Link(val href: String) : CardEvent
    data class Png(val base64: String, val width: Int, val height: Int) : CardEvent
    data class Error(val message: String, val unsupported: Boolean = false) : CardEvent
    data class Edges(val topArgb: Int?, val bottomArgb: Int?) : CardEvent
    data object Painted : CardEvent

    /** Where the page is scrolled to; [more] is false at its end, and when all of it fits. Never sent on web. */
    data class Scrolled(val atTop: Boolean, val more: Boolean) : CardEvent
}

internal sealed interface CardCommand {
    data class Render(val payload: CardPayload) : CardCommand
    data object ExportPng : CardCommand
    data object ProbeEdges : CardCommand
    data object RequestPaint : CardCommand
    data object ScrollToTop : CardCommand
    data object WatchScroll : CardCommand
    data object ScrollOn : CardCommand
    data class HostStyle(val topPx: Int, val bottomPx: Int) : CardCommand
}

// Optional fields are omitted rather than sent as null; empty lists are always sent.
internal val cardJson = Json {
    encodeDefaults = true
    explicitNulls = false
}

fun parseCardEvent(json: String): CardEvent? {
    val event = try {
        cardJson.parseToJsonElement(json) as? JsonObject
    } catch (e: IllegalArgumentException) {
        null
    } ?: return null
    return when (event.strictString("type")) {
        "loaded" -> CardEvent.Loaded
        "ready" -> CardEvent.Ready(
            layout = event.strictString("layout") ?: return null,
            ms = event.long("ms") ?: return null,
        )
        "link" -> CardEvent.Link(event.strictString("href") ?: return null)
        "png" -> CardEvent.Png(
            base64 = event.strictString("base64") ?: return null,
            width = event.long("width")?.toInt() ?: return null,
            height = event.long("height")?.toInt() ?: return null,
        )
        "error" -> CardEvent.Error(event.strictString("message") ?: return null)
        "hostEdges" -> CardEvent.Edges(
            topArgb = event.strictString("top")?.let(::parseCssColor),
            bottomArgb = event.strictString("bottom")?.let(::parseCssColor),
        )
        "hostPainted" -> CardEvent.Painted
        "hostScrolled" -> CardEvent.Scrolled(
            atTop = event.strictBoolean("atTop") ?: return null,
            more = event.strictBoolean("more") ?: return null,
        )
        else -> null
    }
}

internal fun CardPayload.toJson(): String = cardJson.encodeToString(CardPayload.serializer(), this)

internal fun CardCommand.script(): String = when (this) {
    is CardCommand.Render -> "window.homebaseCard.render(${payload.toJson()})"
    CardCommand.ExportPng -> "window.homebaseCard.exportPng()"
    CardCommand.ProbeEdges -> PROBE_EDGES_SCRIPT
    CardCommand.RequestPaint -> REQUEST_PAINT_SCRIPT
    CardCommand.ScrollToTop -> "window.scrollTo(0,0)"
    CardCommand.WatchScroll -> WATCH_SCROLL_SCRIPT
    CardCommand.ScrollOn -> "window.scrollBy({top:innerHeight*0.7,behavior:'smooth'})"
    is CardCommand.HostStyle -> hostStyleScript(topPx, bottomPx)
}

// The host's chrome floats over the page: no scrollbar beside it, and room at each end for what floats there.
// The room is padding inside the card (border-box), so it carries the card's ground and a card that fits never scrolls.
private fun hostStyleScript(topPx: Int, bottomPx: Int) =
    "(function(){var s=document.getElementById('hb-chrome')||document.head.appendChild(document.createElement('style'));" +
        "s.id='hb-chrome';s.textContent='html,body{scrollbar-width:none}::-webkit-scrollbar{display:none}" +
        "main>*{${if (topPx > 0) "padding-top:${topPx}px;" else ""}padding-bottom:${bottomPx}px}'})()"

// Posts arriving, a font or a rotation can change the height without a scroll. Asked again, it answers again.
private const val WATCH_SCROLL_SCRIPT =
    "(function(){if(window.hbScrolled){window.hbScrolled(1);return}var last;function s(again){var d=document.scrollingElement," +
        "m=JSON.stringify({type:'hostScrolled',atTop:d.scrollTop<8,more:d.scrollHeight-d.clientHeight-d.scrollTop>24});" +
        "if(m===last&&again!==1)return;last=m;window.homebaseCardHost.post(m)}" +
        "window.hbScrolled=s;addEventListener('scroll',s,{passive:true});addEventListener('resize',s);" +
        "var o=new ResizeObserver(s),n=document.querySelector('main');while(n){o.observe(n);n=n.firstElementChild}s()})()"

// Marks an element whose background the host painted (a frame's backdrop), which is not the page's colour.
internal const val HOST_BACKDROP_ATTR = "data-hb-backdrop"

// Host-side only: reads the colour of the full-width surface at the page's top and bottom edges (not a card that happens to sit there), so native chrome can continue it.
private const val PROBE_EDGES_SCRIPT =
    "(function(){function c(y){var e=document.elementsFromPoint(innerWidth/2,y);" +
        "for(var i=0;i<e.length;i++){if(e[i].hasAttribute('$HOST_BACKDROP_ATTR'))continue;var b=getComputedStyle(e[i]).backgroundColor;" +
        "if(e[i].getBoundingClientRect().width<innerWidth-1)continue;" +
        "if(b&&b!=='transparent'&&!/^rgba\\(.*,\\s*0\\)${'$'}/.test(b))return b}return null}" +
        "window.homebaseCardHost.post(JSON.stringify({type:'hostEdges',top:c(1),bottom:c(innerHeight-1)}))})()"

// Two animation frames: the first commits pending layout, the second runs after it has been drawn.
private const val REQUEST_PAINT_SCRIPT =
    "requestAnimationFrame(function(){requestAnimationFrame(function(){" +
        "window.homebaseCardHost.post(JSON.stringify({type:'hostPainted'}))})})"

private val CSS_RGB = Regex("""rgba?\(\s*(\d+),\s*(\d+),\s*(\d+)(?:,\s*([\d.]+))?\s*\)""")

internal fun parseCssColor(css: String): Int? {
    val match = CSS_RGB.matchEntire(css.trim()) ?: return null
    val alpha = match.groupValues[4].takeIf { it.isNotEmpty() }?.toDoubleOrNull() ?: 1.0
    if (alpha < 1.0) return null
    val (r, g, b) = match.groupValues.subList(1, 4).map { it.toInt().coerceIn(0, 255) }
    return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
}

// Installed before any page script runs, so the page's boot-time `loaded` isn't lost.
internal fun bridgeShim(postMessageFunction: String): String =
    "window.homebaseCardHost=window.homebaseCardHost||{post:function(m){$postMessageFunction(m)}};$UNSCALED_SNAPSHOT_SCRIPT"

// WebKit misdraws box-shadows (unblurred, unrounded, cut off) in an SVG foreignObject drawn scaled, which exportPng does at
// max(2, 1080/width); this lays the snapshot SVG out at that output size with CSS zoom instead, so it is drawn 1:1.
private const val UNSCALED_SNAPSHOT_SCRIPT =
    "(function(){var p=HTMLImageElement.prototype,d=Object.getOwnPropertyDescriptor(p,'src');" +
        "function f(u){var i=u.indexOf(','),h=u.slice(0,i+1);if(h.indexOf('base64')>=0)return u;" +
        "var s=new DOMParser().parseFromString(decodeURIComponent(u.slice(i+1)),'image/svg+xml').documentElement," +
        "o=s.firstElementChild,r=o&&o.firstElementChild,w=+s.getAttribute('width'),t=+s.getAttribute('height');" +
        "if(s.localName!=='svg'||!r||o.localName!=='foreignObject'||!(w>0&&t>0))return u;" +
        "var k=Math.max(2,1080/w);s.setAttribute('width',w*k);s.setAttribute('height',t*k);s.removeAttribute('viewBox');" +
        "r.style.zoom=k;return h+encodeURIComponent(new XMLSerializer().serializeToString(s))}" +
        "Object.defineProperty(p,'src',{configurable:true,enumerable:d.enumerable,get:d.get,set:function(v){" +
        "d.set.call(this,typeof v==='string'&&v.lastIndexOf('data:image/svg+xml',0)===0?f(v):v)}})})();"

// performance.now() deltas arrive fractional.
private fun JsonObject.long(key: String): Long? = strictLong(key) ?: strictDouble(key)?.roundToLong()
