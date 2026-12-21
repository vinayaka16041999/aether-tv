package com.aethertv.core.tvinput

import android.content.Context
import android.net.Uri
import android.util.Log

/** Snapshot returned by Xiaomi LiveTV's exported status ContentProvider. */
data class LiveTvStatus(
    val isPlaying: Boolean,
    val isHdmi: Boolean,
    val isComposite: Boolean,
    val isTv: Boolean,
    val inputId: String?,
    val inputLabel: String?
)

/**
 * Queries `content://com.mitv.livetv/status` to determine whether an external HDMI/AV/TV
 * input is currently active and which hardware input ID is tuned.
 */
object LiveTvStatusClient {
    private const val TAG = "LiveTvStatusClient"
    private val STATUS_URI = Uri.parse("content://com.mitv.livetv/status")

    fun query(context: Context): LiveTvStatus? {
        return try {
            context.contentResolver.query(STATUS_URI, null, null, null, null)?.use { cursor ->
                if (!cursor.moveToFirst()) return null
                fun boolCol(name: String): Boolean {
                    val idx = cursor.getColumnIndex(name)
                    return idx >= 0 && cursor.getString(idx).equals("true", ignoreCase = true)
                }
                fun strCol(name: String): String? {
                    val idx = cursor.getColumnIndex(name)
                    return if (idx >= 0) cursor.getString(idx)?.takeIf { it.isNotBlank() && it != "NULL" } else null
                }
                LiveTvStatus(
                    isPlaying = boolCol("is_playing"),
                    isHdmi = boolCol("is_hdmi"),
                    isComposite = boolCol("is_composite"),
                    isTv = boolCol("is_tv"),
                    inputId = strCol("input_id"),
                    inputLabel = strCol("input_label")
                )
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Unable to query LiveTvStatusProvider", t)
            null
        }
    }
}
