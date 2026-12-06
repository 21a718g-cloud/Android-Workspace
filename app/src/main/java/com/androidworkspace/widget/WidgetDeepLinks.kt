package com.androidworkspace.widget

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.glance.GlanceId
import androidx.glance.action.Action
import androidx.glance.action.ActionParameters
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.action.actionStartActivity
import com.androidworkspace.MainActivity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Canonical deep-link routes and ActionCallbacks for the Android WorkSpace Quota & Daily Tokens widget.
 */
sealed class WidgetRequest {
    data object OpenChat : WidgetRequest()
    data object NewChat : WidgetRequest()
    data object OpenVoice : WidgetRequest()
    data object OpenSwarm : WidgetRequest()
    data object StartSwarm : WidgetRequest()
    data object OpenUsage : WidgetRequest()
    data object OpenWorkspaces : WidgetRequest()
    data object OpenTerminal : WidgetRequest()
    data object OpenSetup : WidgetRequest()
    data class SwitchWorkspace(val path: String) : WidgetRequest()
}

object WidgetDeepLinkRouter {
    const val SCHEME = "androidworkspace"
    const val HOST = "widget"

    private val _pendingRequest = MutableStateFlow<WidgetRequest?>(null)
    val pendingRequest: StateFlow<WidgetRequest?> = _pendingRequest.asStateFlow()

    fun enqueueFromIntent(intent: Intent?) {
        val data = intent?.data ?: return
        if (data.scheme != SCHEME || data.host != HOST) return
        val req = when (data.path) {
            "/chat" -> WidgetRequest.OpenChat
            "/usage" -> WidgetRequest.OpenUsage
            "/setup" -> WidgetRequest.OpenSetup
            else -> null
        }
        if (req != null) {
            _pendingRequest.value = req
        }
    }

    fun consume(request: WidgetRequest) {
        if (_pendingRequest.value == request) {
            _pendingRequest.value = null
        }
    }

    fun buildIntent(context: Context, path: String): Intent {
        val uri = Uri.Builder()
            .scheme(SCHEME)
            .authority(HOST)
            .path(path)
            .build()
        return Intent(context, MainActivity::class.java).apply {
            action = Intent.ACTION_VIEW
            data = uri
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
    }

    fun activityAction(context: Context, path: String): Action =
        actionStartActivity(buildIntent(context, path))
}

/**
 * Triggers a manual quota refresh on WidgetSyncManager's supervisor scope and returns
 * immediately so BroadcastReceiver.goAsync() never hits an ANR timeout.
 */
class RefreshQuotaActionCallback : ActionCallback {
    override suspend fun onAction(
        context: Context,
        glanceId: GlanceId,
        parameters: ActionParameters
    ) {
        WidgetSyncManager.requestManualRefresh(context.applicationContext)
    }
}

fun refreshQuotaAction(): Action = actionRunCallback<RefreshQuotaActionCallback>()
