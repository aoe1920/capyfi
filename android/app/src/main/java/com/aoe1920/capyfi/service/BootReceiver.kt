package com.aoe1920.capyfi.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.aoe1920.capyfi.data.PreferencesStore

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        val prefs = PreferencesStore(context)
        if (!prefs.autoStart || prefs.paused) return
        CapyFiService.startOrAction(context, CapyFiService.ACTION_START)
    }
}
