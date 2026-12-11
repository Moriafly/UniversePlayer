package com.moriafly.universeplayer.ui.main

import org.junit.Assert.assertEquals
import org.junit.Test

class PlayerNavigationTest {
    @Test
    fun returnsThroughEveryAlbumPageFromARipLogDocument() {
        val navigation = PlayerNavigation()
        val album = "albums:37e57fdc-ed34-4f83-a275-f83d7a01484c"
        val logs = "$album:rip-logs"
        val document = "$logs:content%3A%2F%2Fexample%2Falbum.log"
        navigation.openCollection(document)

        for (collection in listOf(document, logs, album, "albums", null)) {
            assertEquals(PlayerRoute(Destination.LIBRARY, collection), navigation.current)
            navigation.back()
        }
        assertEquals(listOf(PlayerRoute(Destination.LIBRARY)), navigation.routes)
    }

    @Test
    fun searchResultUsesTheLibraryPlaylistHierarchy() {
        val navigation = PlayerNavigation()
        navigation.selectTab(Destination.SEARCH)
        navigation.openCollection("playlists:8d931225-f05e-42e3-9cef-c3d7901a2758")
        navigation.back()
        assertEquals(PlayerRoute(Destination.LIBRARY, "playlists"), navigation.current)
        navigation.back()
        assertEquals(PlayerRoute(Destination.LIBRARY), navigation.current)
    }

    @Test
    fun ignoresDelayedNavigationFromAnOutgoingPage() {
        val navigation = PlayerNavigation()
        val library = navigation.current
        navigation.openCollection("folders:Audio:Live", from = library)
        navigation.openCollection("albums", from = library)
        navigation.back(from = library)
        assertEquals(PlayerRoute(Destination.LIBRARY, "folders:Audio:Live"), navigation.current)

        navigation.selectTab(Destination.SETTINGS)
        assertEquals(listOf(PlayerRoute(Destination.SETTINGS)), navigation.routes)
    }
}
