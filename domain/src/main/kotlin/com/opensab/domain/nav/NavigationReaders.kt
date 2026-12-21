package com.opensab.domain.nav

/**
 * **Owner of the reader list** for the notification router and arrow catalog.
 */
object NavigationReaders {

    val all: List<NavigationReader> = listOf(GoogleMapsReader, OrganicMapsReader)

    fun readerFor(packageName: String): NavigationReader? = all.firstOrNull { packageName in it.packageNames }
}
