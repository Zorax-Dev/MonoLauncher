// Original Sanzo Wada & colorcombinations.org palette hexes preserved verbatim (CC BY 4.0 / MIT).
// Source data: bundled wada-colors skill assets/palettes.csv via scripts/palette.py.
// Note: kaki-kogecha, matcha-kinari, and sakura-wakatake are colorcombinations.org originals, not Sanzo Wada plates.
package app.olauncher.data

import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import androidx.core.graphics.ColorUtils

data class PaletteTheme(
    val id: String,
    val name: String,
    val swatches: List<String>,
    val isDark: Boolean,
    val bgHex: String,
    val fgHex: String,
    val accentHex: String,
    val cardHexOverride: String? = null,
) {
    val bg: Int by lazy { Color.parseColor(bgHex) }
    val fg: Int by lazy { Color.parseColor(fgHex) }
    val accent: Int by lazy { Color.parseColor(accentHex) }
    val card: Int by lazy {
        cardHexOverride?.let(Color::parseColor)
            ?: ColorUtils.blendARGB(bg, if (isDark) Color.WHITE else Color.BLACK, if (isDark) 0.05f else 0.035f)
    }
    val sheetSurface: Int by lazy {
        ColorUtils.blendARGB(bg, Color.WHITE, if (isDark) 0.06f else 0.45f)
    }
    // Calm muted ink tuned dynamically per plate to hit >= 4.5:1 WCAG AA wherever the plate allows.
    val fgMuted: Int by lazy {
        var step = 72
        var chosen = ColorUtils.blendARGB(card, fg, step / 100f)
        while (step < 90 && ColorUtils.calculateContrast(card, chosen) < 4.5) {
            step += 2
            chosen = ColorUtils.blendARGB(card, fg, step / 100f)
        }
        chosen
    }
    val border: Int by lazy { ColorUtils.setAlphaComponent(fg, if (isDark) 34 else 28) }
    val inverse: Int by lazy { bg }
    val badgeStrong: Int by lazy { accent }
    val badgeStrongIcon: Int by lazy {
        if (ColorUtils.calculateLuminance(accent) > 0.42) Color.parseColor("#FF151513")
        else Color.parseColor("#FFF8F6F2")
    }
    val badgeSubtle: Int by lazy { ColorUtils.blendARGB(card, fg, 0.14f) }
    val badgeSubtleIcon: Int by lazy { fg }
}

object WadaTheme {
    const val PAPER_DARK_ID = "paper_dark"
    const val PAPER_LIGHT_ID = "paper_light"

    val all: List<PaletteTheme> = listOf(
        // Classic matte paper modes
        PaletteTheme(
            id = PAPER_DARK_ID, name = "Paper Dark",
            swatches = listOf("#111110", "#EAE6DF"),
            isDark = true, bgHex = "#111110", fgHex = "#EAE6DF", accentHex = "#7D7B75",
            cardHexOverride = "#1B1A18",
        ),
        PaletteTheme(
            id = PAPER_LIGHT_ID, name = "Paper Light",
            swatches = listOf("#F6F4EF", "#1F1E1B"),
            isDark = false, bgHex = "#F6F4EF", fgHex = "#1F1E1B", accentHex = "#1F1E1B",
            cardHexOverride = "#EEECE5",
        ),
        // 2-color Sanzo Wada plates (hexes verbatim from palette.py)
        PaletteTheme(
            id = "wada_sulpher_black", name = "Sulpher & Black",
            swatches = listOf("#111314", "#f5ecc2"),
            isDark = true, bgHex = "#111314", fgHex = "#f5ecc2", accentHex = "#f5ecc2",
        ),
        PaletteTheme(
            id = "wada_warm_gray_black", name = "Warm Gray & Black",
            swatches = listOf("#111314", "#a1a39a"),
            isDark = true, bgHex = "#111314", fgHex = "#a1a39a", accentHex = "#a1a39a",
        ),
        PaletteTheme(
            id = "wada_seashell_slate", name = "Seashell & Slate Green",
            swatches = listOf("#112f2c", "#fdd4bd"),
            isDark = true, bgHex = "#112f2c", fgHex = "#fdd4bd", accentHex = "#fdd4bd",
        ),
        PaletteTheme(
            id = "wada_glaucous_tyrian", name = "Glaucous & Tyrian",
            swatches = listOf("#a5c8d1", "#12354e"),
            isDark = false, bgHex = "#a5c8d1", fgHex = "#12354e", accentHex = "#12354e",
        ),
        PaletteTheme(
            id = "wada_lemon_tyrian", name = "Lemon & Tyrian",
            swatches = listOf("#ffefae", "#12354e"),
            isDark = false, bgHex = "#ffefae", fgHex = "#12354e", accentHex = "#12354e",
        ),
        PaletteTheme(
            id = "wada_grenadine_indigo", name = "Grenadine & Indigo",
            swatches = listOf("#051230", "#f48067"),
            isDark = true, bgHex = "#051230", fgHex = "#f48067", accentHex = "#f48067",
        ),
        PaletteTheme(
            id = "wada_corinthian_slate", name = "Corinthian & Slate",
            swatches = listOf("#34454c", "#f8b6ba"),
            isDark = true, bgHex = "#34454c", fgHex = "#f8b6ba", accentHex = "#f8b6ba",
        ),
        // 3-color combinations (hexes verbatim from palette.py)
        PaletteTheme(
            id = "kaki_kogecha", name = "Persimmon & Cedar",
            swatches = listOf("#E8D8B7", "#4B2E20", "#D66B37"),
            isDark = false, bgHex = "#E8D8B7", fgHex = "#4B2E20", accentHex = "#D66B37",
        ),
        PaletteTheme(
            id = "matcha_kinari", name = "Matcha & Raw Silk",
            swatches = listOf("#F3EBDA", "#6C5A3C", "#A7B86B"),
            isDark = false, bgHex = "#F3EBDA", fgHex = "#6C5A3C", accentHex = "#A7B86B",
        ),
        PaletteTheme(
            id = "wada_cream_vandyke", name = "Cream & Vandyke",
            swatches = listOf("#4b3317", "#70727c", "#fdbf68"),
            isDark = true, bgHex = "#4b3317", fgHex = "#fdbf68", accentHex = "#fdbf68",
        ),
        PaletteTheme(
            id = "wada_sulpher_teal", name = "Sulpher & Green Blue",
            swatches = listOf("#f5ecc2", "#007190", "#099197"),
            isDark = false, bgHex = "#f5ecc2", fgHex = "#007190", accentHex = "#099197",
        ),
        PaletteTheme(
            id = "wada_ecru_kings", name = "Ecru & King's Blue",
            swatches = listOf("#a7d4e4", "#c2ae93", "#064f6e"),
            isDark = false, bgHex = "#a7d4e4", fgHex = "#064f6e", accentHex = "#064f6e",
        ),
        // 4-color combinations (hexes verbatim from palette.py)
        PaletteTheme(
            id = "sakura_wakatake", name = "Sakura & Bamboo",
            swatches = listOf("#F8F4E9", "#F9D5E0", "#A3C293", "#4C5D3F"),
            isDark = false, bgHex = "#F8F4E9", fgHex = "#4C5D3F", accentHex = "#4C5D3F",
        ),
        PaletteTheme(
            id = "wada_drab_sulpher", name = "Olive & Sulpher",
            swatches = listOf("#f5ecc2", "#253122", "#97acc8", "#b59392"),
            isDark = false, bgHex = "#f5ecc2", fgHex = "#253122", accentHex = "#253122",
        ),
        PaletteTheme(
            id = "wada_corinthian_olive", name = "Pink & Deep Olive",
            swatches = listOf("#253122", "#f8b6ba", "#fdbf68", "#986f2d"),
            isDark = true, bgHex = "#253122", fgHex = "#f8b6ba", accentHex = "#fdbf68",
        ),
        PaletteTheme(
            id = "wada_vistoris_laelia", name = "Lake & Laelia Pink",
            swatches = listOf("#111314", "#6d4145", "#ca92a8", "#713b4c"),
            isDark = true, bgHex = "#111314", fgHex = "#ca92a8", accentHex = "#ca92a8",
        ),
        PaletteTheme(
            id = "wada_raw_sienna", name = "Raw Sienna & Tyrian",
            swatches = listOf("#c2ae93", "#12354e", "#eea78c", "#bb7125"),
            isDark = false, bgHex = "#c2ae93", fgHex = "#12354e", accentHex = "#bb7125",
        ),
    )

    private val byId: Map<String, PaletteTheme> by lazy { all.associateBy { it.id } }

    fun find(id: String): PaletteTheme? = byId[id]

    fun active(context: Context): PaletteTheme {
        val savedId = Prefs(context).wadaThemeId
        find(savedId)?.let { return it }
        val night = (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        return if (night) all[0] else all[1]
    }
}

