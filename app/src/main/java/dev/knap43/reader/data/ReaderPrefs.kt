package dev.knap43.reader.data

import android.content.Context
import android.content.pm.ActivityInfo
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.readium.r2.navigator.epub.EpubPreferences
import org.readium.r2.navigator.preferences.FontFamily
import org.readium.r2.navigator.preferences.Theme
import org.readium.r2.navigator.preferences.Color as ReadiumColor

enum class PageTheme(val label: String, val background: Long, val text: Long, val isLight: Boolean) {
    DUSK("Dusk", 0xFF16130F, 0xFFE4D9CA, false),
    NIGHT("Night", 0xFF000000, 0xFFC9C4BD, false),
    SEPIA("Sepia", 0xFFF3EAD7, 0xFF5B4636, true),
    PAPER("Paper", 0xFFFBFAF7, 0xFF1C1B19, true),
}

enum class FontChoice(val label: String, val family: String?) {
    ORIGINAL("Original", null),
    SERIF("Serif", "serif"),
    SANS("Sans", "sans-serif"),
}

enum class Spacing(val label: String, val lineHeight: Double?) {
    ORIGINAL("Original", null),
    COMPACT("Compact", 1.3),
    COMFORT("Comfort", 1.55),
    AIRY("Airy", 1.85),
}

/** How an EPUB page gives way to the next on a tap or key. */
enum class PageTurn(val label: String) {
    INSTANT("Instant"),
    SLIDE("Slide"),
    FADE("Fade"),
    EINK("E-ink"),
}

/** Which way up a book is read: one choice for all EPUBs, and one remembered for each PDF. */
enum class ScreenOrientation(val label: String, val activityValue: Int) {
    AUTO("Auto-rotate", ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED),
    PORTRAIT("Portrait", ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT),
    LANDSCAPE("Landscape", ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);

    fun next(): ScreenOrientation = entries[(ordinal + 1) % entries.size]
}

data class ReadingSettings(
    val theme: PageTheme = PageTheme.DUSK,
    val fontScale: Float = 1f,
    val font: FontChoice = FontChoice.ORIGINAL,
    val spacing: Spacing = Spacing.ORIGINAL,
    val pdfNight: Boolean = true,
    /** Hide the status and navigation bars while reading. */
    val hideSystemBars: Boolean = false,
    val pageTurn: PageTurn = PageTurn.EINK,
    /** Scroll through an EPUB's chapters instead of turning pages. */
    val scroll: Boolean = false,
    /** Which way up EPUBs are read; each PDF remembers its own. */
    val epubOrientation: ScreenOrientation = ScreenOrientation.AUTO,
    /** Cover the status bar and camera cutout with a black bar while reading. */
    val cameraBar: Boolean = true,
    /** Radius in dp of the page's corners under the black bar; null follows the screen's own. */
    val cornerRadius: Int? = null,
    /** Show how far along the book is as a percentage rather than a page number. */
    val showPercent: Boolean = false,
    /** Break long words across lines in EPUBs, in the book's own language. */
    val hyphenate: Boolean = false,
    /** Space beside an EPUB's text, in dp on a phone; Readium widens it in proportion on larger screens. */
    val sideMargin: Int = DEFAULT_SIDE_MARGIN,
    /** Space above and below an EPUB's text, in dp; halved with the phone on its side. */
    val verticalMargin: Int = DEFAULT_VERTICAL_MARGIN,
) {
    /** Choices that only take effect once the book's own styling is relaxed. */
    val overridesPublisherStyles get() = font != FontChoice.ORIGINAL || spacing != Spacing.ORIGINAL || hyphenate

    fun toEpubPreferences(): EpubPreferences {
        val custom = overridesPublisherStyles
        return EpubPreferences(
            theme = if (theme.isLight) (if (theme == PageTheme.SEPIA) Theme.SEPIA else Theme.LIGHT) else Theme.DARK,
            backgroundColor = ReadiumColor(theme.background.toInt()),
            textColor = ReadiumColor(theme.text.toInt()),
            fontSize = fontScale.toDouble(),
            fontFamily = font.family?.let { FontFamily(it) },
            lineHeight = spacing.lineHeight,
            hyphens = if (hyphenate) true else null,
            pageMargins = sideMargin.toDouble() / DEFAULT_SIDE_MARGIN,
            scroll = scroll,
            // Line height, font and hyphenation overrides only apply once publisher styles are off.
            publisherStyles = !custom,
        )
    }

    companion object {
        /** ReadiumCSS's own side margin on a phone, which its margin setting multiplies. */
        const val DEFAULT_SIDE_MARGIN = 20
        const val DEFAULT_VERTICAL_MARGIN = 40
    }
}

class ReaderPrefs(context: Context) {
    private val sp = context.getSharedPreferences("reading", Context.MODE_PRIVATE)

    private val _settings = MutableStateFlow(load())
    val settings: StateFlow<ReadingSettings> = _settings.asStateFlow()

    /** The book left open in a reader, reopened on the next launch; cleared when the reader is closed. */
    var resumeBookId: String?
        get() = sp.getString("resumeBook", null)
        set(value) = sp.edit().putString("resumeBook", value).apply()

    /** The tree URI of the folder the library is scanned from. */
    var bookFolder: String?
        get() = sp.getString("bookFolder", null)
        set(value) = sp.edit().putString("bookFolder", value).apply()

    /** URIs of folder documents removed from the shelf, so later scans skip them. */
    var hiddenDocuments: Set<String>
        get() = sp.getStringSet("hiddenDocuments", null)?.toSet() ?: emptySet()
        set(value) = sp.edit().putStringSet("hiddenDocuments", value).apply()

    fun pdfOrientation(bookId: String): ScreenOrientation =
        enumOr(sp.getString("pdfOrientation:$bookId", null), ScreenOrientation.AUTO)

    fun setPdfOrientation(bookId: String, orientation: ScreenOrientation) {
        sp.edit().apply {
            if (orientation == ScreenOrientation.AUTO) remove("pdfOrientation:$bookId")
            else putString("pdfOrientation:$bookId", orientation.name)
        }.apply()
    }

    /** Drops per-document settings for a book removed from the library. */
    fun forgetBook(bookId: String) {
        sp.edit().remove("pdfOrientation:$bookId").apply()
    }

    fun update(change: (ReadingSettings) -> ReadingSettings) {
        val next = change(_settings.value)
        _settings.value = next
        sp.edit()
            .putString("theme", next.theme.name)
            .putFloat("fontScale", next.fontScale)
            .putString("font", next.font.name)
            .putString("spacing", next.spacing.name)
            .putBoolean("pdfNight", next.pdfNight)
            .putBoolean("hideSystemBars", next.hideSystemBars)
            .putString("pageTurn", next.pageTurn.name)
            .putBoolean("scroll", next.scroll)
            .putString("epubOrientation", next.epubOrientation.name)
            .putBoolean("cameraBar", next.cameraBar)
            .putInt("cornerRadius", next.cornerRadius ?: -1)
            .putBoolean("showPercent", next.showPercent)
            .putBoolean("hyphenate", next.hyphenate)
            .putInt("sideMargin", next.sideMargin)
            .putInt("verticalMargin", next.verticalMargin)
            .apply()
    }

    private fun load() = ReadingSettings(
        theme = enumOr(sp.getString("theme", null), PageTheme.DUSK),
        fontScale = sp.getFloat("fontScale", 1f),
        font = enumOr(sp.getString("font", null), FontChoice.ORIGINAL),
        spacing = enumOr(sp.getString("spacing", null), Spacing.ORIGINAL),
        pdfNight = sp.getBoolean("pdfNight", true),
        hideSystemBars = sp.getBoolean("hideSystemBars", false),
        pageTurn = enumOr(sp.getString("pageTurn", null), PageTurn.EINK),
        scroll = sp.getBoolean("scroll", false),
        epubOrientation = enumOr(sp.getString("epubOrientation", null), ScreenOrientation.AUTO),
        cameraBar = sp.getBoolean("cameraBar", true),
        cornerRadius = sp.getInt("cornerRadius", -1).takeIf { it >= 0 },
        showPercent = sp.getBoolean("showPercent", false),
        hyphenate = sp.getBoolean("hyphenate", false),
        sideMargin = sp.getInt("sideMargin", ReadingSettings.DEFAULT_SIDE_MARGIN),
        verticalMargin = sp.getInt("verticalMargin", ReadingSettings.DEFAULT_VERTICAL_MARGIN),
    )

    private inline fun <reified E : Enum<E>> enumOr(name: String?, default: E): E =
        name?.let { n -> enumValues<E>().firstOrNull { it.name == n } } ?: default
}
