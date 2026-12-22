package com.originsnow.xposed

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.originsnow.config.ConfigKeys

class DebugCommandReceiver(
    private val onDumpTree: () -> Unit,
    private val onRefreshShelves: () -> Unit,
    private val onClearSnow: () -> Unit
) : BroadcastReceiver() {

    override fun onReceive(context: Context?, intent: Intent?) {
        val action = intent?.action ?: return
        try {
            when (action) {
                ConfigKeys.ACTION_DUMP_VIEW_TREE -> onDumpTree()
                ConfigKeys.ACTION_REFRESH_SHELVES -> onRefreshShelves()
                ConfigKeys.ACTION_CLEAR_SNOW -> onClearSnow()
            }
        } catch (t: Throwable) {
            Log.w(ConfigKeys.LOG_TAG, "DebugCommandReceiver failed for action=$action", t)
        }
    }
}
