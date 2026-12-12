package com.moriafly.universeplayer.ui.main

import com.moriafly.universeplayer.ui.screen.settings.EqualizerPage
import com.moriafly.universeplayer.ui.screen.settings.QueuePage
import com.moriafly.universeplayer.ui.screen.settings.Setting
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.ObjectInputStream
import java.io.ObjectOutputStream
import java.util.UUID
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

    @Test
    fun settingsChoicesReturnToTheirCategoryAndThenToSettings() {
        val navigation = PlayerNavigation()
        navigation.selectTab(Destination.SETTINGS)
        val root = PlayerRoute(Destination.SETTINGS)
        for ((category, option) in listOf(
            Setting.LIBRARY to Setting.SORT,
            Setting.APPEARANCE to Setting.BACKGROUND,
            Setting.LYRICS to Setting.OVERLAY_SIZE,
            Setting.PLAYBACK to Setting.TRANSITION_STYLE,
        )) {
            navigation.openSettings(category)
            navigation.openSettings(option)
            assertEquals(PlayerRoute(Destination.SETTINGS, settingsPage = option), navigation.current)
            navigation.back()
            assertEquals(PlayerRoute(Destination.SETTINGS, settingsPage = category), navigation.current)
            navigation.back()
            assertEquals(listOf(root), navigation.routes)
        }
    }

    @Test
    fun ignoresOutgoingSettingsPagesAndResetsOnTabSelection() {
        val navigation = PlayerNavigation()
        navigation.selectTab(Destination.SETTINGS)
        navigation.openSettings(Setting.PLAYBACK)
        val playback = navigation.current
        navigation.openSettings(EqualizerPage.CONTROLS)
        navigation.openSettings(EqualizerPage.MODE)
        navigation.openSettings(Setting.SLEEP_TIMER, from = playback)
        navigation.back(from = playback)
        assertEquals(EqualizerPage.MODE, navigation.current.settingsPage)
        navigation.back()
        assertEquals(EqualizerPage.CONTROLS, navigation.current.settingsPage)
        navigation.selectTab(Destination.SETTINGS)
        assertEquals(listOf(PlayerRoute(Destination.SETTINGS)), navigation.routes)
        navigation.selectTab(Destination.LIBRARY)
        navigation.openSettings(Setting.REPLAY_GAIN, from = playback)
        assertEquals(listOf(PlayerRoute(Destination.LIBRARY)), navigation.routes)
    }

    @Test
    fun savedSettingsStackRetainsQueueIdentityAndBackPath() {
        val navigation = PlayerNavigation()
        navigation.selectTab(Destination.SETTINGS)
        navigation.openSettings(Setting.PLAYBACK)
        navigation.openSettings(QueuePage.Queues)
        val id = UUID.fromString("8d931225-f05e-42e3-9cef-c3d7901a2758")
        navigation.openSettings(QueuePage.Preview(id))

        val bytes = ByteArrayOutputStream()
        ObjectOutputStream(bytes).use { it.writeObject(navigation.routes) }
        val routes = ObjectInputStream(ByteArrayInputStream(bytes.toByteArray())).use { it.readObject() as List<*> }
        val restored = PlayerNavigation(routes.map { it as PlayerRoute })
        assertEquals(QueuePage.Preview(id), restored.current.settingsPage)
        restored.back()
        assertEquals(QueuePage.Queues, restored.current.settingsPage)
        restored.back()
        assertEquals(Setting.PLAYBACK, restored.current.settingsPage)
    }
}
