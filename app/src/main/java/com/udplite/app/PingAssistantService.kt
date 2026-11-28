package com.udplite.app

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.service.voice.VoiceInteractionService
import android.service.voice.VoiceInteractionSession
import android.service.voice.VoiceInteractionSessionService

class PingAssistantService : VoiceInteractionService() {
    override fun onReady() {
        super.onReady()
        isAssistantReady = true
        instance = this
    }

    override fun onShutdown() {
        isAssistantReady = false
        if (instance === this) instance = null
        super.onShutdown()
    }

    fun triggerAssistToggle(): Boolean {
        return try {
            showSession(Bundle().apply { putBoolean("toggle_airplane", true) }, 0)
            true
        } catch (_: Exception) {
            false
        }
    }

    companion object {
        @Volatile var isAssistantReady: Boolean = false
        @Volatile var instance: PingAssistantService? = null

        fun openAssistantSettings(ctx: Context) {
            val intent = Intent(Settings.ACTION_VOICE_INPUT_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            try {
                ctx.startActivity(intent)
            } catch (_: Exception) {
                ctx.startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
        }
    }
}

class PingAssistantSessionService : VoiceInteractionSessionService() {
    override fun onNewSession(args: Bundle?): VoiceInteractionSession {
        return PingAssistantSession(this)
    }
}

class PingAssistantSession(context: Context) : VoiceInteractionSession(context) {
    override fun onShow(args: Bundle?, showFlags: Int) {
        super.onShow(args, showFlags)
        try {
            val intent = Intent(Settings.ACTION_AIRPLANE_MODE_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        } catch (_: Exception) {
        } finally {
            hide()
        }
    }
}
