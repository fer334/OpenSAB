package com.opensab.app.source.nav

import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import androidx.core.content.pm.PackageInfoCompat
import androidx.core.graphics.createBitmap
import androidx.core.graphics.drawable.toBitmap
import com.opensab.domain.nav.ArrowBits
import com.opensab.domain.nav.NavigationApp
import com.opensab.domain.nav.NavigationReaders
import com.opensab.logging.Log

/**
 * The reference arrows, drawn from each installed navigation app.
 * **Owner of the reference tables**: built on first use and rebuilt when the app's version changes.
 * Called only from the notification listener's main thread.
 */
class MapsArrowCatalog(private val context: Context) {

    private data class References(val version: Long, val arrows: Map<String, ArrowBits>)

    private val byPackage = mutableMapOf<String, References>()

    fun references(packageName: String): Map<String, ArrowBits> {
        val reader = NavigationReaders.readerFor(packageName) ?: return emptyMap()
        val packageManager = context.packageManager
        try {
            val info = packageManager.getPackageInfo(packageName, 0)
            val version = PackageInfoCompat.getLongVersionCode(info)
            byPackage[packageName]?.takeIf { it.version == version }?.let { return it.arrows }
            val arrows = build(packageName, info.versionName.orEmpty(), reader.arrowDrawables)
            byPackage[packageName] = References(version, arrows)
            return arrows
        } catch (_: PackageManager.NameNotFoundException) {
            byPackage.remove(packageName)
            return emptyMap()
        }
    }

    /** The same rasterisation as the references: a 126×126 ARGB canvas. */
    fun arrowOf(drawable: Drawable): ArrowBits? {
        val bitmap = createBitmap(SIZE, SIZE)
        drawable.setBounds(0, 0, SIZE, SIZE)
        drawable.draw(Canvas(bitmap))
        val pixels = IntArray(SIZE * SIZE)
        bitmap.getPixels(pixels, 0, SIZE, 0, 0, SIZE, SIZE)
        return ArrowBits.of(SIZE, SIZE, pixels)
    }

    private fun build(packageName: String, versionName: String, names: Set<String>): Map<String, ArrowBits> {
        val resources = context.packageManager.getResourcesForApplication(packageName)
        val label = labelFor(packageName)
        val missing = mutableListOf<String>()
        val built = names.sorted().mapNotNull { name ->
            @Suppress("DiscouragedApi")
            val id = resources.getIdentifier(name, "drawable", packageName)
            val bits = if (id == 0) null else try {
                val drawable = resources.getDrawable(id, null)
                // Organic Maps and CoMaps rasterize their drawable before posting it.
                val reference = if (packageName != NavigationApp.GOOGLE_MAPS.packageName && drawable !is BitmapDrawable) {
                    val bitmap = drawable.toBitmap(
                        width = drawable.intrinsicWidth.coerceAtLeast(1),
                        height = drawable.intrinsicHeight.coerceAtLeast(1)
                    )
                    BitmapDrawable(resources, bitmap)
                } else {
                    drawable
                }
                arrowOf(reference)
            } catch (e: Exception) {
                Log.w(e, "%s arrow %s could not be drawn", label, name)
                null
            }
            if (bits == null) missing += name
            bits?.let { name to it }
        }.toMap()
        Log.i(
            "%s arrow catalog: %d/%d drawables (%s %s)",
            label,
            built.size,
            names.size,
            label,
            versionName
        )
        if (missing.isNotEmpty()) Log.w("%s arrow missing: %s", label, missing.joinToString())
        return built
    }

    companion object {
        fun labelFor(packageName: String): String =
            if (packageName == NavigationApp.GOOGLE_MAPS.packageName) "Maps" else packageName

        private const val SIZE = 126
    }
}
