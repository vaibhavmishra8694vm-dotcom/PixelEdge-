package com.example

import com.example.ui.navigation.PixelEdgeNavPolicy
import com.example.ui.navigation.PixelEdgeRoutes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = android.app.Application::class)
class NavigationPolicyTest {

    @Test
    fun startDestinationIsHome() {
        assertEquals(PixelEdgeRoutes.ROUTE_HOME, PixelEdgeNavPolicy.START_ROUTE)
    }

    @Test
    fun bottomBarVisibleOnlyOnThreeTopLevelTabs() {
        assertTrue(PixelEdgeNavPolicy.shouldShowBottomBar(PixelEdgeRoutes.ROUTE_HOME))
        assertTrue(PixelEdgeNavPolicy.shouldShowBottomBar(PixelEdgeRoutes.ROUTE_GALLERY))
        assertTrue(PixelEdgeNavPolicy.shouldShowBottomBar(PixelEdgeRoutes.ROUTE_PIXELEDGE))

        assertFalse(PixelEdgeNavPolicy.shouldShowBottomBar(PixelEdgeRoutes.ROUTE_SETTINGS))
        assertFalse(PixelEdgeNavPolicy.shouldShowBottomBar(PixelEdgeRoutes.ROUTE_EDITOR_PATTERN))
        assertFalse(PixelEdgeNavPolicy.shouldShowBottomBar(PixelEdgeRoutes.ROUTE_EXPORT_VIEWER_PATTERN))
        assertFalse(PixelEdgeNavPolicy.shouldShowBottomBar(null))
    }

    @Test
    fun backFromGalleryAndPixelEdgeTargetsHomeAndHomeExits() {
        assertEquals(PixelEdgeRoutes.ROUTE_HOME, PixelEdgeNavPolicy.resolveBackTarget(PixelEdgeRoutes.ROUTE_GALLERY))
        assertEquals(PixelEdgeRoutes.ROUTE_HOME, PixelEdgeNavPolicy.resolveBackTarget(PixelEdgeRoutes.ROUTE_PIXELEDGE))
        assertNull(PixelEdgeNavPolicy.resolveBackTarget(PixelEdgeRoutes.ROUTE_HOME))
        assertNull(PixelEdgeNavPolicy.resolveBackTarget(PixelEdgeRoutes.ROUTE_SETTINGS))
    }

    @Test
    fun externalViewAndSendIntentsRouteDirectlyToEditor() {
        val rawUri = "content://media/external/images/media/42"
        val route = PixelEdgeNavPolicy.resolveExternalIntentRoute(rawUri)
        assertTrue(route.startsWith("editor?uri="))
        assertTrue(route.contains("media%2F42"))
    }
}
