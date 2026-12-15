package com.example.core.storage

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.ContextCompat
import com.example.domain.model.MediaPermissionState

object MediaPermissionHelper {

    fun requiredPermissionsForApi(sdkInt: Int = Build.VERSION.SDK_INT): Array<String> = when {
        sdkInt >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE -> arrayOf(
            Manifest.permission.READ_MEDIA_IMAGES,
            Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED
        )
        sdkInt >= Build.VERSION_CODES.TIRAMISU -> arrayOf(
            Manifest.permission.READ_MEDIA_IMAGES
        )
        else -> arrayOf(
            Manifest.permission.READ_EXTERNAL_STORAGE
        )
    }

    fun resolvePermissionState(
        sdkInt: Int,
        hasReadMediaImages: Boolean,
        hasReadMediaVisualUserSelected: Boolean,
        hasReadExternalStorage: Boolean,
        hasRequestedBefore: Boolean,
        shouldShowRationale: Boolean
    ): MediaPermissionState {
        return when {
            sdkInt >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE -> when {
                hasReadMediaImages -> MediaPermissionState.GRANTED_FULL
                hasReadMediaVisualUserSelected -> MediaPermissionState.GRANTED_PARTIAL
                hasRequestedBefore && !shouldShowRationale -> MediaPermissionState.PERMANENTLY_DENIED
                else -> MediaPermissionState.DENIED
            }
            sdkInt >= Build.VERSION_CODES.TIRAMISU -> when {
                hasReadMediaImages -> MediaPermissionState.GRANTED_FULL
                hasRequestedBefore && !shouldShowRationale -> MediaPermissionState.PERMANENTLY_DENIED
                else -> MediaPermissionState.DENIED
            }
            else -> when {
                hasReadExternalStorage -> MediaPermissionState.GRANTED_FULL
                hasRequestedBefore && !shouldShowRationale -> MediaPermissionState.PERMANENTLY_DENIED
                else -> MediaPermissionState.DENIED
            }
        }
    }

    fun checkCurrentPermissionState(
        context: Context,
        hasRequestedBefore: Boolean,
        shouldShowRationale: Boolean
    ): MediaPermissionState {
        val hasReadMediaImages = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.READ_MEDIA_IMAGES
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            false
        }

        val hasPartialAccess = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            false
        }

        val hasLegacyRead = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.READ_EXTERNAL_STORAGE
        ) == PackageManager.PERMISSION_GRANTED

        return resolvePermissionState(
            sdkInt = Build.VERSION.SDK_INT,
            hasReadMediaImages = hasReadMediaImages,
            hasReadMediaVisualUserSelected = hasPartialAccess,
            hasReadExternalStorage = hasLegacyRead,
            hasRequestedBefore = hasRequestedBefore,
            shouldShowRationale = shouldShowRationale
        )
    }

    fun buildAppSettingsIntent(context: Context): Intent =
        Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.fromParts("package", context.packageName, null)
        ).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
}
