package com.androidworkspace.service

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.androidworkspace.MainActivity
import com.androidworkspace.chat.StreamJsonManager
import com.androidworkspace.runtime.EnvironmentBootstrapper
import com.androidworkspace.runtime.GlibcSymlinkManager
import com.androidworkspace.runtime.ProotRunner
import com.androidworkspace.runtime.PtyNative
import com.androidworkspace.runtime.PtySession
import com.androidworkspace.ui.terminal.TerminalSessionManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.dropWhile
import kotlinx.coroutines.launch
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Foreground Service guaranteeing that active PTY and terminal sessions
 * survive app backgrounding, screen locks, and system task switching.
 *
 * AUD-010: Actively manages a PowerManager.WakeLock (PARTIAL_WAKE_LOCK), tracks active sessions,
 * integrates with session lifecycle, and supports ACTION_STOP / kill-all intent to safely
 * terminate active sessions and release system resources.
 */
class AgySessionService : Service() {

    companion object {
        private const val TAG = "AgySessionService"
        const val CHANNEL_ID = "agyo_sessions_channel"
        const val NOTIFICATION_ID = 1001

        const val ACTION_START = "com.androidworkspace.action.START"
        const val ACTION_STOP = "com.androidworkspace.action.STOP"
        const val ACTION_KILL_ALL = "com.androidworkspace.action.KILL_ALL"
        const val ACTION_SESSION_STARTED = "com.androidworkspace.action.SESSION_STARTED"
        const val ACTION_SESSION_STOPPED = "com.androidworkspace.action.SESSION_STOPPED"
        const val EXTRA_SESSION_ID = "extra_session_id"
        const val EXTRA_SESSION_NAME = "extra_session_name"

        @Volatile
        private var instance: AgySessionService? = null

        fun isRunning(): Boolean = instance != null

        fun getActiveSessionCount(): Int {
            return instance?.getTotalSessionCount() ?: 0
        }

        fun startService(context: Context) {
            val intent = Intent(context, AgySessionService::class.java).apply {
                action = ACTION_START
            }
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            } catch (e: Exception) {
                Log.w(TAG, "Cannot start foreground service: ${e.message}")
            }
        }

        fun stopService(context: Context) {
            val intent = Intent(context, AgySessionService::class.java).apply {
                action = ACTION_STOP
            }
            context.startService(intent)
        }

        fun registerSession(context: Context, sessionId: String, name: String = "Session") {
            instance?.registerInternalSession(sessionId, name) ?: run {
                val intent = Intent(context, AgySessionService::class.java).apply {
                    action = ACTION_SESSION_STARTED
                    putExtra(EXTRA_SESSION_ID, sessionId)
                    putExtra(EXTRA_SESSION_NAME, name)
                }
                try {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        context.startForegroundService(intent)
                    } else {
                        context.startService(intent)
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Cannot start foreground service for session $sessionId: ${e.message}")
                }
            }
        }

        fun unregisterSession(context: Context, sessionId: String) {
            instance?.unregisterInternalSession(sessionId)
        }

        @Volatile
        private var onStopAllCallback: (() -> Unit)? = null

        fun setOnStopAllCallback(callback: (() -> Unit)?) {
            onStopAllCallback = callback
        }

        fun setLiveVoiceActive(context: Context, active: Boolean) {
            if (active) {
                val hasRecordAudio = ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.RECORD_AUDIO
                ) == PackageManager.PERMISSION_GRANTED
                if (!hasRecordAudio) return
                registerSession(context, "live_voice_session", "Live Voice Session Active")
            } else {
                unregisterSession(context, "live_voice_session")
            }
        }
    }

    private val binder = SessionBinder()
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val activeSessions = ConcurrentHashMap<String, PtySession>()
    private val activeSessionTags = ConcurrentHashMap<String, String>()
    private var wakeLock: PowerManager.WakeLock? = null

    @Volatile
    private var isStopping = false

    @Volatile
    private var isForegroundActive = false

    private lateinit var glibcManager: GlibcSymlinkManager
    private lateinit var bootstrapper: EnvironmentBootstrapper

    inner class SessionBinder : Binder() {
        fun getService(): AgySessionService = this@AgySessionService
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
        isStopping = false
        glibcManager = GlibcSymlinkManager(this)
        bootstrapper = EnvironmentBootstrapper(this)

        createNotificationChannel()
        startForegroundWithResolvedType(
            buildForegroundNotification("Android Workspace Runtime Ready", 0),
            includeMicrophone = false
        )

        val powerManager = getSystemService(Context.POWER_SERVICE) as? PowerManager
        wakeLock = powerManager?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "agya:session_wakelock")?.apply {
            setReferenceCounted(false)
        }

        // AUD-010: Automatically observe terminal session lifecycle
        serviceScope.launch {
            TerminalSessionManager.isRunningFlow.dropWhile { !it }.collect { isRunning ->
                if (isRunning) {
                    if (!isStopping) {
                        registerInternalSession("termux_terminal_session", "Terminal Session")
                    }
                } else if (!isStopping) {
                    unregisterInternalSession("termux_terminal_session")
                }
            }
        }

        // Observe StreamJsonManager generation state to maintain foreground execution & wakelock
        serviceScope.launch {
            StreamJsonManager.getInstance(this@AgySessionService).isGenerating.dropWhile { !it }.collect { isGenerating ->
                if (isGenerating) {
                    if (!isStopping) {
                        registerInternalSession("chat_stream_session", "Generating Antigravity Response")
                    }
                } else if (!isStopping) {
                    unregisterInternalSession("chat_stream_session")
                }
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP, ACTION_KILL_ALL -> {
                Log.i(TAG, "Received ${intent.action}: terminating all sessions and stopping service")
                isStopping = true
                killAllSessions()
                return START_NOT_STICKY
            }
            ACTION_START -> {
                isStopping = false
                if (!isForegroundActive) {
                    startForegroundWithResolvedType(
                        buildCurrentForegroundNotification(),
                        includeMicrophone = activeSessionTags.containsKey("live_voice_session")
                    )
                }
                updateNotification()
                acquireWakeLockIfNeeded()
            }
            ACTION_SESSION_STARTED -> {
                isStopping = false
                val id = intent.getStringExtra(EXTRA_SESSION_ID) ?: UUID.randomUUID().toString()
                val name = intent.getStringExtra(EXTRA_SESSION_NAME) ?: "Session"
                registerInternalSession(id, name)
            }
            ACTION_SESSION_STOPPED -> {
                val id = intent.getStringExtra(EXTRA_SESSION_ID)
                if (id != null && !isStopping) {
                    unregisterInternalSession(id)
                }
            }
            else -> {
                if (!isStopping) {
                    if (!isForegroundActive) {
                        startForegroundWithResolvedType(
                            buildCurrentForegroundNotification(),
                            includeMicrophone = activeSessionTags.containsKey("live_voice_session")
                        )
                    }
                    updateNotification()
                    acquireWakeLockIfNeeded()
                }
            }
        }
        return if (!isStopping && getTotalSessionCount() > 0) START_STICKY else START_NOT_STICKY
    }

    fun getTotalSessionCount(): Int = activeSessions.size + activeSessionTags.size

    fun registerInternalSession(sessionId: String, name: String) {
        isStopping = false
        activeSessionTags[sessionId] = name
        acquireWakeLockIfNeeded()
        if (!isForegroundActive || sessionId == "live_voice_session") {
            val started = startForegroundWithResolvedType(
                buildCurrentForegroundNotification(),
                includeMicrophone = activeSessionTags.containsKey("live_voice_session")
            )
            if (!started && sessionId == "live_voice_session") {
                activeSessionTags.remove(sessionId)
                releaseWakeLockIfIdle()
                return
            }
        }
        updateNotification()
        Log.i(TAG, "Registered session: $name ($sessionId), total active: ${getTotalSessionCount()}")
    }

    fun unregisterInternalSession(sessionId: String) {
        val removed = activeSessionTags.remove(sessionId) ?: return
        Log.i(TAG, "Unregistered session: $removed ($sessionId), remaining: ${getTotalSessionCount()}")
        if (isStopping) return
        if (sessionId == "live_voice_session" && getTotalSessionCount() > 0) {
            updateForegroundType(includeMicrophone = false)
        }
        updateNotification()
        releaseWakeLockIfIdle()
        checkAndStopIfIdle()
    }

    /**
     * Spawns an interactive Antigravity CLI process inside a newly allocated PTY.
     */
    fun spawnAgySession(
        args: List<String> = emptyList(),
        rows: Int = 24,
        cols: Int = 80,
        cwd: String? = null
    ): Result<PtySession> = runCatching {
        isStopping = false
        // 1. Ensure staging is ready
        glibcManager.ensureSymlinks().getOrThrow()
        bootstrapper.setupFilesystem().getOrThrow()

        val loaderPath = glibcManager.getLoaderPath()
        val libPath = glibcManager.getLibraryPath()
        val enginePath = glibcManager.getEnginePath()

        val workingDir = cwd ?: bootstrapper.homeDir.absolutePath
        val fullCommand = ProotRunner.buildProotEngineCommand(
            context = this,
            loaderPath = loaderPath,
            libraryPath = libPath,
            enginePath = enginePath,
            engineArgs = args,
            workingDir = workingDir
        )

        val targetCommand = fullCommand[0]
        val fullArgs = fullCommand.drop(1)

        val envMap = ProotRunner.getProotEngineEnvironment(this)
        val envList = envMap.map { "${it.key}=${it.value}" }.toTypedArray()

        val sessionId = UUID.randomUUID().toString()
        val ptyResult = PtyNative.forkPty(
            rows = rows,
            cols = cols,
            command = targetCommand,
            argv = fullArgs.toTypedArray(),
            envp = envList,
            cwd = workingDir
        ) ?: throw IllegalStateException("PtyNative.forkPty returned null (errno allocation failure)")

        val masterFd = ptyResult[0]
        val childPid = ptyResult[1]

        val session = PtySession(
            sessionId = sessionId,
            masterFd = masterFd,
            pid = childPid,
            scope = serviceScope,
            onExit = { code ->
                onSessionExited(sessionId, code)
            }
        )

        activeSessions[sessionId] = session
        if (!isForegroundActive) {
            startForegroundWithResolvedType(
                buildCurrentForegroundNotification(),
                includeMicrophone = activeSessionTags.containsKey("live_voice_session")
            )
        }
        updateNotification()
        acquireWakeLockIfNeeded()

        Log.i(TAG, "Spawned session $sessionId (pid $childPid, fd $masterFd)")
        session
    }

    fun getSession(sessionId: String): PtySession? = activeSessions[sessionId]

    fun getAllSessions(): List<PtySession> = activeSessions.values.toList()

    private fun onSessionExited(sessionId: String, exitCode: Int) {
        activeSessions.remove(sessionId)
        activeSessionTags.remove(sessionId)
        if (isStopping) return
        updateNotification()
        releaseWakeLockIfIdle()
        checkAndStopIfIdle()
    }

    /**
     * AUD-010: Stops all active sessions (both PtySession and TerminalSessionManager),
     * releases the wake lock, removes the notification, and stops the foreground service.
     */
    fun killAllSessions() {
        Log.i(TAG, "Terminating all active sessions")
        isStopping = true
        try {
            for ((id, session) in activeSessions) {
                try {
                    session.terminate()
                } catch (e: Exception) {
                    Log.w(TAG, "Error terminating session $id: ${e.message}")
                }
            }
            activeSessions.clear()
            activeSessionTags.clear()

            try {
                TerminalSessionManager.killAllSessions()
            } catch (e: Exception) {
                Log.w(TAG, "Error killing TerminalSessionManager: ${e.message}")
            }

            try {
                onStopAllCallback?.invoke()
            } catch (e: Exception) {
                Log.w(TAG, "Error invoking stop-all callback: ${e.message}")
            }

            try {
                StreamJsonManager.getInstance(this).stopSession()
            } catch (e: Exception) {
                Log.w(TAG, "Error stopping StreamJsonManager: ${e.message}")
            }

            releaseWakeLockIfIdle()
            stopForeground(STOP_FOREGROUND_REMOVE)
            isForegroundActive = false
            (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancel(NOTIFICATION_ID)
            stopSelf()
        } finally {
            isStopping = false
        }
    }

    private fun checkAndStopIfIdle() {
        if (getTotalSessionCount() == 0) {
            Log.i(TAG, "All sessions finished and service is idle; stopping foreground service")
            releaseWakeLockIfIdle()
            stopForeground(STOP_FOREGROUND_REMOVE)
            isForegroundActive = false
            (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancel(NOTIFICATION_ID)
            stopSelf()
        }
    }

    private fun startForegroundWithResolvedType(notification: Notification, includeMicrophone: Boolean): Boolean {
        val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val hasMic = includeMicrophone && ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.RECORD_AUDIO
            ) == PackageManager.PERMISSION_GRANTED
            if (hasMic) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            } else {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            }
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            if (includeMicrophone) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            } else {
                0
            }
        } else {
            0
        }
        return try {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, fgsType)
            isForegroundActive = true
            true
        } catch (e: SecurityException) {
            Log.w(TAG, "Falling back to SPECIAL_USE foreground service type: ${e.message}")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                try {
                    ServiceCompat.startForeground(
                        this,
                        NOTIFICATION_ID,
                        notification,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                    )
                    isForegroundActive = true
                    !includeMicrophone
                } catch (fallbackEx: Exception) {
                    Log.w(TAG, "Unable to start foreground service with SPECIAL_USE fallback: ${fallbackEx.message}")
                    false
                }
            } else {
                false
            }
        } catch (e: Exception) {
            Log.w(TAG, "Unable to start foreground service: ${e.message}")
            false
        }
    }

    internal fun updateForegroundType(includeMicrophone: Boolean) {
        startForegroundWithResolvedType(
            buildCurrentForegroundNotification(),
            includeMicrophone = includeMicrophone
        )
    }

    private fun updateNotification() {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val count = getTotalSessionCount()
        if (isStopping || count == 0) {
            manager.cancel(NOTIFICATION_ID)
            return
        }
        manager.notify(NOTIFICATION_ID, buildCurrentForegroundNotification())
    }

    private fun buildCurrentForegroundNotification(): Notification {
        val count = getTotalSessionCount()
        val streamTag = activeSessionTags["chat_stream_session"]
        val text = when {
            activeSessionTags.containsKey("live_voice_session") -> "Live Voice Session Active"
            streamTag != null && count == 1 -> streamTag
            count > 0 -> "$count active session(s) running"
            else -> "Android Workspace Runtime Ready"
        }
        return buildForegroundNotification(text, count)
    }

    private fun buildForegroundNotification(contentText: String, activeCount: Int): Notification {
        val launchIntent = Intent(this, MainActivity::class.java)
        val pendingIntent = PendingIntent.getActivity(
            this, 0, launchIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val stopIntent = Intent(this, AgySessionService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPendingIntent = PendingIntent.getService(
            this, 1, stopIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Android Workspace")
            .setContentText(contentText)
            .setSmallIcon(android.R.drawable.stat_notify_sync_noanim)
            .setContentIntent(pendingIntent)
            .setOngoing(activeCount > 0)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Stop All", stopPendingIntent)
            .build()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Android Workspace Active Sessions",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Maintains persistent Antigravity CLI execution in background"
            }
            val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            manager.createNotificationChannel(channel)
        }
    }

    @Synchronized
    private fun acquireWakeLockIfNeeded() {
        val total = getTotalSessionCount()
        if (total > 0 && wakeLock?.isHeld != true) {
            try {
                wakeLock?.acquire(30 * 60 * 1000L) // 30 min max safety timeout
                Log.d(TAG, "Acquired WakeLock for $total active session(s)")
            } catch (e: Exception) {
                Log.e(TAG, "Failed to acquire WakeLock: ${e.message}", e)
            }
        }
    }

    @Synchronized
    private fun releaseWakeLockIfIdle() {
        if (getTotalSessionCount() == 0 && wakeLock?.isHeld == true) {
            try {
                wakeLock?.release()
                Log.d(TAG, "Released WakeLock as all sessions are idle")
            } catch (e: Exception) {
                Log.e(TAG, "Failed to release WakeLock: ${e.message}", e)
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        instance = null
        serviceScope.cancel()
        if (isForegroundActive) {
            try {
                stopForeground(STOP_FOREGROUND_REMOVE)
            } catch (_: Exception) {}
        }
        isForegroundActive = false
        if (wakeLock?.isHeld == true) {
            try {
                wakeLock?.release()
                Log.d(TAG, "Released WakeLock in onDestroy")
            } catch (_: Exception) {}
        }
        for ((_, session) in activeSessions) {
            try {
                session.terminate()
            } catch (_: Exception) {}
        }
        activeSessions.clear()
        activeSessionTags.clear()
    }
}
