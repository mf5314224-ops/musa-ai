package com.musa.ai.pip

import android.app.Activity
import android.app.PictureInPictureParams
import android.content.pm.PackageManager
import android.os.Build
import android.util.Rational

// Gemini Batch4: single PiP entry point. No new permission/library.
// PiP only from a screen that opted in (live window); never auto-enter
// from chat/settings. Failure is honest: returns false, caller keeps
// the full UI — PiP is never claimed when the system refused it.
object MusaPipController {

    fun isSupported(activity: Activity): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            activity.packageManager.hasSystemFeature(
                PackageManager.FEATURE_PICTURE_IN_PICTURE,
            )

    fun params(): PictureInPictureParams =
        PictureInPictureParams.Builder()
            .setAspectRatio(Rational(16, 9))
            .build()

    /** Returns true only if the system accepted PiP entry. */
    fun enter(activity: Activity, optedIn: Boolean): Boolean {
        if (!optedIn || !isSupported(activity)) return false
        if (activity.isInPictureInPictureMode) return true
        return runCatching {
            activity.enterPictureInPictureMode(params())
        }.getOrDefault(false)
    }

    fun onUserLeaveHint(activity: Activity, optedIn: Boolean): Boolean =
        enter(activity, optedIn)
}
