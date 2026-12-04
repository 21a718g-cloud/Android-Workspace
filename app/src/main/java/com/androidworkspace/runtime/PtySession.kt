package com.androidworkspace.runtime

import android.os.ParcelFileDescriptor
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Manages an active interactive PTY session attached to the child process.
 */
class PtySession(
    val sessionId: String,
    val masterFd: Int,
    val pid: Int,
    private val scope: CoroutineScope,
    val onExit: ((Int) -> Unit)? = null
) {
    companion object {
        private const val TAG = "PtySession"
        private const val READ_BUFFER_SIZE = 4096
    }

    private val pfd = ParcelFileDescriptor.adoptFd(masterFd)
    val inputStream: InputStream = FileInputStream(pfd.fileDescriptor)
    val outputStream: OutputStream = FileOutputStream(pfd.fileDescriptor)

    private val _outputFlow = MutableSharedFlow<String>(replay = 50, extraBufferCapacity = 100)
    val outputFlow: SharedFlow<String> = _outputFlow.asSharedFlow()

    private val _exitCode = MutableStateFlow<Int?>(null)
    val exitCode: StateFlow<Int?> = _exitCode.asStateFlow()

    val isAlive: Boolean
        get() = _exitCode.value == null

    private var readerJob: Job? = null
    private var writerJob: Job? = null
    private var waitJob: Job? = null
    private var terminationJob: Job? = null
    private val descriptorsClosed = AtomicBoolean(false)
    private val processReaped = AtomicBoolean(false)
    private val fdLock = Any()
    private val writeChannel = Channel<ByteArray>(Channel.UNLIMITED)

    init {
        startPtyIoLoops()
    }

    private fun startPtyIoLoops() {
        // 1. Reading loop from PTY master stream (drains until EOF/EIO or descriptor close)
        readerJob = scope.launch(Dispatchers.IO) {
            val buffer = ByteArray(READ_BUFFER_SIZE)
            try {
                while (isActive && !descriptorsClosed.get()) {
                    val bytesRead = inputStream.read(buffer)
                    if (bytesRead > 0) {
                        val text = String(buffer, 0, bytesRead, StandardCharsets.UTF_8)
                        _outputFlow.emit(text)
                    } else if (bytesRead < 0) {
                        break
                    }
                }
            } catch (e: Exception) {
                if (isActive && !descriptorsClosed.get()) {
                    Log.d(TAG, "PTY stream closed or EOF: ${e.message}")
                }
            }
        }

        // 2. Serialized FIFO writer loop for child stdin
        writerJob = scope.launch(Dispatchers.IO) {
            try {
                for (bytes in writeChannel) {
                    if (descriptorsClosed.get()) break
                    try {
                        outputStream.write(bytes)
                        outputStream.flush()
                    } catch (e: Exception) {
                        if (!descriptorsClosed.get()) {
                            Log.e(TAG, "Failed writing to PTY: ${e.message}")
                        }
                        break
                    }
                }
            } finally {
                writeChannel.close()
            }
        }

        // 3. Process exit monitoring loop (bounded reader drain before closing FDs and notifying exit)
        waitJob = scope.launch(Dispatchers.IO) {
            val code = PtyNative.waitForProcess(pid)
            processReaped.set(true)
            Log.i(TAG, "Process pid=$pid exited with code $code")
            withTimeoutOrNull(250L) {
                readerJob?.join()
            }
            closeDescriptors()
            _exitCode.value = code
            onExit?.invoke(code)
        }
    }

    /**
     * Resizes the pseudo-terminal window geometry.
     */
    fun resize(rows: Int, cols: Int) {
        if (rows <= 0 || cols <= 0) return
        synchronized(fdLock) {
            if (isAlive && !descriptorsClosed.get()) {
                PtyNative.resizePty(masterFd, rows, cols)
            }
        }
    }

    /**
     * Writes raw bytes or characters to the child process standard input.
     */
    fun write(text: String) {
        write(text.toByteArray(StandardCharsets.UTF_8))
    }

    fun write(bytes: ByteArray) {
        if (!isAlive || descriptorsClosed.get() || bytes.isEmpty()) return
        val result = writeChannel.trySend(bytes.copyOf())
        if (result.isFailure && !descriptorsClosed.get()) {
            Log.w(TAG, "Failed queueing PTY write (${bytes.size} bytes): channel closed")
        }
    }

    /**
     * Sends SIGINT (Ctrl+C).
     */
    fun sendInterrupt() {
        if (isAlive && !descriptorsClosed.get()) {
            write(byteArrayOf(3)) // ETX / ASCII 3 is Ctrl+C
        }
    }

    /**
     * Sends SIGTERM, allows a graceful shutdown window, and escalates to SIGKILL if still alive.
     * Descriptors are guarded and closed idempotently once the process terminates.
     */
    fun terminate(gracePeriodMs: Long = 2000L) {
        if (!isAlive || processReaped.get()) {
            closeDescriptors()
            return
        }

        synchronized(this) {
            if (terminationJob != null) return
            terminationJob = scope.launch(Dispatchers.IO) {
                try {
                    if (isAlive && !processReaped.get()) {
                        Log.i(TAG, "Sending SIGTERM to process pid=$pid")
                        PtyNative.sendSignal(pid, 15) // SIGTERM
                    }

                    val deadline = System.currentTimeMillis() + gracePeriodMs
                    while (isAlive && !processReaped.get() && System.currentTimeMillis() < deadline) {
                        kotlinx.coroutines.delay(100L)
                    }

                    if (isAlive && !processReaped.get()) {
                        Log.w(TAG, "Process pid=$pid did not exit after ${gracePeriodMs}ms; escalating to SIGKILL")
                        PtyNative.sendSignal(pid, 9) // SIGKILL
                        val killDeadline = System.currentTimeMillis() + 1000L
                        while (isAlive && !processReaped.get() && System.currentTimeMillis() < killDeadline) {
                            kotlinx.coroutines.delay(100L)
                        }
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "Error terminating PTY process pid=$pid: ${e.message}")
                } finally {
                    closeDescriptors()
                }
            }
        }
    }

    private fun closeDescriptors() {
        if (descriptorsClosed.compareAndSet(false, true)) {
            writeChannel.close()
            try { writerJob?.cancel() } catch (_: Exception) {}
            try { readerJob?.cancel() } catch (_: Exception) {}
            synchronized(fdLock) {
                // Close only pfd: it owns the adopted masterFd shared with inputStream/outputStream.
                try { pfd.close() } catch (_: Exception) {}
            }
        }
    }
}
