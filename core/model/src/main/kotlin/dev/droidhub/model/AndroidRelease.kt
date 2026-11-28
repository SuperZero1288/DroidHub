package dev.droidhub.model

import kotlinx.serialization.Serializable

/** Static facts about an Android platform version. Says nothing about whether an image exists. */
@Serializable
data class AndroidRelease(
    val version: String,
    val codename: String?,
    val apiLevel: Int,
    /** "YYYY-MM"; null when not confirmed. */
    val released: String?,
    /** Group header in the catalog, e.g. "Android 4.x". */
    val group: String,
    val isPreview: Boolean = false,
)

/**
 * Sources: developer.android.com/tools/releases/platforms and public release announcements.
 * Update this table when a new platform ships; unknown API levels found in SDK metadata are still
 * listed through [AndroidReleases.forApi] rather than dropped.
 */
object AndroidReleases {
    val all: List<AndroidRelease> = listOf(
        AndroidRelease("1.6", "Donut", 4, "2009-09", "Android 1.6"),
        AndroidRelease("2.0", "Eclair", 5, "2009-10", "Android 2.x"),
        AndroidRelease("2.0.1", "Eclair", 6, "2009-12", "Android 2.x"),
        AndroidRelease("2.1", "Eclair", 7, "2010-01", "Android 2.x"),
        AndroidRelease("2.2", "Froyo", 8, "2010-05", "Android 2.x"),
        AndroidRelease("2.3", "Gingerbread", 9, "2010-12", "Android 2.x"),
        AndroidRelease("2.3.3", "Gingerbread", 10, "2011-02", "Android 2.x"),
        AndroidRelease("3.0", "Honeycomb", 11, "2011-02", "Android 3.x"),
        AndroidRelease("3.1", "Honeycomb", 12, "2011-05", "Android 3.x"),
        AndroidRelease("3.2", "Honeycomb", 13, "2011-07", "Android 3.x"),
        AndroidRelease("4.0", "Ice Cream Sandwich", 14, "2011-10", "Android 4.x"),
        AndroidRelease("4.0.3", "Ice Cream Sandwich", 15, "2011-12", "Android 4.x"),
        AndroidRelease("4.1", "Jelly Bean", 16, "2012-06", "Android 4.x"),
        AndroidRelease("4.2", "Jelly Bean", 17, "2012-11", "Android 4.x"),
        AndroidRelease("4.3", "Jelly Bean", 18, "2013-07", "Android 4.x"),
        AndroidRelease("4.4", "KitKat", 19, "2013-10", "Android 4.x"),
        AndroidRelease("4.4W", "KitKat Wear", 20, "2014-06", "Android 4.x"),
        AndroidRelease("5.0", "Lollipop", 21, "2014-10", "Android 5.x"),
        AndroidRelease("5.1", "Lollipop", 22, "2015-03", "Android 5.x"),
        AndroidRelease("6.0", "Marshmallow", 23, "2015-08", "Android 6.x"),
        AndroidRelease("7.0", "Nougat", 24, "2016-08", "Android 7.x"),
        AndroidRelease("7.1", "Nougat", 25, "2016-10", "Android 7.x"),
        AndroidRelease("8.0", "Oreo", 26, "2017-08", "Android 8.x"),
        AndroidRelease("8.1", "Oreo", 27, "2017-12", "Android 8.x"),
        AndroidRelease("9", "Pie", 28, "2018-08", "Android 9"),
        AndroidRelease("10", "Quince Tart", 29, "2019-09", "Android 10"),
        AndroidRelease("11", "Red Velvet Cake", 30, "2020-09", "Android 11"),
        AndroidRelease("12", "Snow Cone", 31, "2021-10", "Android 12"),
        AndroidRelease("12L", "Snow Cone v2", 32, "2022-03", "Android 12"),
        AndroidRelease("13", "Tiramisu", 33, "2022-08", "Android 13"),
        AndroidRelease("14", "Upside Down Cake", 34, "2023-10", "Android 14"),
        AndroidRelease("15", "Vanilla Ice Cream", 35, "2024-09", "Android 15"),
        AndroidRelease("16", "Baklava", 36, "2025-06", "Android 16"),
        AndroidRelease("17", "Cinnamon Bun", 37, "2026-06", "Android 17+"),
    )

    private val byApi = all.associateBy { it.apiLevel }

    fun forApi(api: Int): AndroidRelease? = byApi[api]

    /** A placeholder for API levels newer than the bundled table, so new SDK releases appear immediately. */
    fun unknownFuture(api: Int): AndroidRelease =
        AndroidRelease("API $api", null, api, null, "Android 17+", isPreview = true)

    fun versionForApi(api: Int?): String? = api?.let { byApi[it]?.version }

    /** Ordered group names for the catalog. */
    val groups: List<String> = all.map { it.group }.distinct()
}
