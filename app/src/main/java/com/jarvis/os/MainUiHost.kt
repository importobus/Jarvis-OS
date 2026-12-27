package com.jarvis.os

import android.content.Intent
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.IntentSenderRequest
import androidx.appcompat.app.AppCompatActivity

/**
 * Shared ActivityResultLauncher bundle kept in MainActivity (registered before STARTED).
 */
class ActivityLaunchers(
    val notifPerm: ActivityResultLauncher<String>,
    val voiceActivity: ActivityResultLauncher<Intent>,
    val deployZipPicker: ActivityResultLauncher<Array<String>>,
    val micPerm: ActivityResultLauncher<String>,
    val mediaPerm: ActivityResultLauncher<String>,
    val trash: ActivityResultLauncher<IntentSenderRequest>,
    val callPerms: ActivityResultLauncher<Array<String>>,
    val twinFolderPicker: ActivityResultLauncher<android.net.Uri?>,
    val campaignMediaPicker: ActivityResultLauncher<Array<String>>,
    val importProfilePicker: ActivityResultLauncher<Array<String>>,
    val restorePicker: ActivityResultLauncher<Array<String>>
)

/**
 * Clean contract decoupling tab controllers from MainActivity internals.
 */
interface MainUiHost {
    val activity: AppCompatActivity
    val launchers: ActivityLaunchers

    fun runUiSafe(block: () -> Unit)
    fun toast(msg: String)
    fun selectTab(index: Int)
    fun refreshDashboard()
    fun showResultBanner(msg: String)
    fun showResponse(res: CommandResponse)
    fun runCommandText(cmd: String)
    fun getBackupPassphrase(): String
    fun setPendingUpdateApk(file: java.io.File?)
    fun getPendingUpdateApk(): java.io.File?
}
