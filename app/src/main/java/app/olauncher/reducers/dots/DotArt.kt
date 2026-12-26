// Adapted from curbox-android (GPL-3.0-or-later) for offline use in MonoLauncher.
package app.olauncher.reducers.dots

import android.content.Context

enum class DotArt(val id: String, val label: String) {
    TULIPS("ascii_hello", "Tulips"),
    LILIES("ascii_coolflower", "Lilies"),
    FLOWER("ascii_flower", "Flower"),
    LOTUS("ascii_lotus", "Lotus"),
    GOD("ascii_god", "Wings"),
    BLACK_HOLE("ascii_blackhole", "Black hole"),
    GALAXY("ascii_space", "Galaxy"),
    SATURN("ascii_saturn", "Saturn"),
    JELLYFISH("ascii_jellyfish", "Jellyfish");

    internal fun load(context: Context): DotPicture {
        fun drawing(): String = runCatching {
            context.assets.open("ascii/$id.txt").bufferedReader().use { it.readText() }
        }.getOrDefault("")

        return when (this) {
            GOD -> GodPicture(DotShape.fromBraille(drawing()))
            BLACK_HOLE -> BlackHolePicture()
            GALAXY -> GalaxyPicture(DotShape.fromBraille(drawing()))
            SATURN -> SaturnPicture()
            FLOWER -> FlowerPicture(
                DotShape.fromBraille(drawing()), cell = 2.05f, rootX = 0.6f, rootY = 1f,
                blossoms = arrayOf(floatArrayOf(0.53f, 0.56f, 34f))
            )
            LILIES -> FlowerPicture(
                DotShape.fromBraille(drawing()), cell = 2.05f, rootX = 0.5f, rootY = 1f,
                blossoms = arrayOf(
                    floatArrayOf(0.67f, 0.31f, 25f),
                    floatArrayOf(0.23f, 0.46f, 24f),
                    floatArrayOf(0.54f, 0.68f, 27f),
                )
            )
            LOTUS -> LotusPicture(DotShape.fromBraille(drawing()))
            TULIPS -> FlowerPicture(
                DotShape.bouquet(drawing()), cell = 1.95f, rootX = 0.5f, rootY = 1f,
                blossoms = arrayOf(
                    floatArrayOf(0.31f, 0.066f, 14f),
                    floatArrayOf(0.63f, 0.074f, 14f),
                    floatArrayOf(0.11f, 0.17f, 12f),
                    floatArrayOf(0.89f, 0.142f, 12f),
                )
            )
            JELLYFISH -> JellyfishPicture(DotShape.fromBraille(drawing()))
        }
    }

    companion object {
        fun find(id: String): DotArt? = entries.firstOrNull { it.id == id }
    }
}

