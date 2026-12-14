package com.example

import android.Manifest
import android.os.Build
import com.example.core.storage.MediaPermissionHelper
import com.example.domain.model.MediaPermissionState
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class MediaPermissionStateTest {

    @Test
    fun `maps API 26 to 32 legacy external storage permissions accurately`() {
        for (sdk in listOf(Build.VERSION_CODES.O, Build.VERSION_CODES.Q, Build.VERSION_CODES.S_V2)) {
            assertArrayEquals(
                arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE),
                MediaPermissionHelper.requiredPermissionsForApi(sdk)
            )
            assertEquals(
                MediaPermissionState.GRANTED_FULL,
                MediaPermissionHelper.resolvePermissionState(
                    sdkInt = sdk,
                    hasReadMediaImages = false,
                    hasReadMediaVisualUserSelected = false,
                    hasReadExternalStorage = true,
                    hasRequestedBefore = true,
                    shouldShowRationale = false
                )
            )
            assertEquals(
                MediaPermissionState.DENIED,
                MediaPermissionHelper.resolvePermissionState(
                    sdkInt = sdk,
                    hasReadMediaImages = false,
                    hasReadMediaVisualUserSelected = false,
                    hasReadExternalStorage = false,
                    hasRequestedBefore = false,
                    shouldShowRationale = false
                )
            )
            assertEquals(
                MediaPermissionState.PERMANENTLY_DENIED,
                MediaPermissionHelper.resolvePermissionState(
                    sdkInt = sdk,
                    hasReadMediaImages = false,
                    hasReadMediaVisualUserSelected = false,
                    hasReadExternalStorage = false,
                    hasRequestedBefore = true,
                    shouldShowRationale = false
                )
            )
        }
    }

    @Test
    fun `maps API 33 READ_MEDIA_IMAGES accurately`() {
        val sdk = Build.VERSION_CODES.TIRAMISU
        assertArrayEquals(
            arrayOf(Manifest.permission.READ_MEDIA_IMAGES),
            MediaPermissionHelper.requiredPermissionsForApi(sdk)
        )
        assertEquals(
            MediaPermissionState.GRANTED_FULL,
            MediaPermissionHelper.resolvePermissionState(
                sdkInt = sdk,
                hasReadMediaImages = true,
                hasReadMediaVisualUserSelected = false,
                hasReadExternalStorage = false,
                hasRequestedBefore = true,
                shouldShowRationale = false
            )
        )
        assertEquals(
            MediaPermissionState.DENIED,
            MediaPermissionHelper.resolvePermissionState(
                sdkInt = sdk,
                hasReadMediaImages = false,
                hasReadMediaVisualUserSelected = false,
                hasReadExternalStorage = true,
                hasRequestedBefore = true,
                shouldShowRationale = true
            )
        )
        assertEquals(
            MediaPermissionState.PERMANENTLY_DENIED,
            MediaPermissionHelper.resolvePermissionState(
                sdkInt = sdk,
                hasReadMediaImages = false,
                hasReadMediaVisualUserSelected = false,
                hasReadExternalStorage = false,
                hasRequestedBefore = true,
                shouldShowRationale = false
            )
        )
    }

    @Test
    fun `maps API 34 and 35 full access vs partial selected photos access accurately`() {
        for (sdk in listOf(Build.VERSION_CODES.UPSIDE_DOWN_CAKE, Build.VERSION_CODES.VANILLA_ICE_CREAM)) {
            assertArrayEquals(
                arrayOf(
                    Manifest.permission.READ_MEDIA_IMAGES,
                    Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED
                ),
                MediaPermissionHelper.requiredPermissionsForApi(sdk)
            )
            // Full access wins when both are granted
            assertEquals(
                MediaPermissionState.GRANTED_FULL,
                MediaPermissionHelper.resolvePermissionState(
                    sdkInt = sdk,
                    hasReadMediaImages = true,
                    hasReadMediaVisualUserSelected = true,
                    hasReadExternalStorage = false,
                    hasRequestedBefore = true,
                    shouldShowRationale = false
                )
            )
            // Partial access when only USER_SELECTED is granted
            assertEquals(
                MediaPermissionState.GRANTED_PARTIAL,
                MediaPermissionHelper.resolvePermissionState(
                    sdkInt = sdk,
                    hasReadMediaImages = false,
                    hasReadMediaVisualUserSelected = true,
                    hasReadExternalStorage = false,
                    hasRequestedBefore = true,
                    shouldShowRationale = false
                )
            )
            // Permanently denied when neither is granted after request without rationale
            assertEquals(
                MediaPermissionState.PERMANENTLY_DENIED,
                MediaPermissionHelper.resolvePermissionState(
                    sdkInt = sdk,
                    hasReadMediaImages = false,
                    hasReadMediaVisualUserSelected = false,
                    hasReadExternalStorage = false,
                    hasRequestedBefore = true,
                    shouldShowRationale = false
                )
            )
        }
    }
}
