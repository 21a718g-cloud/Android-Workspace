package com.androidworkspace.runtime

import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.util.concurrent.TimeUnit

data class CommandResult(
    val command: List<String>,
    val stdout: String,
    val stderr: String,
    val exitCode: Int,
    val durationMs: Long
)

class AgyProcessManager(
    private val glibcManager: GlibcSymlinkManager,
    private val bootstrapper: EnvironmentBootstrapper
) {

    companion object {
        private const val TAG = "AgyProcessManager"
        const val DEFAULT_TIMEOUT_MS = 120_000L
        private const val MAX_OUTPUT_BYTES = 4 * 1024 * 1024 // 4 MB
    }

    /**
     * Executes the glibc dynamic linker explicitly with the target agy engine.
     * Invocation: <loader> --library-path <symlinkDir> <engine> <args...>
     */
    suspend fun execute(vararg args: String): CommandResult =
        executeWithTimeout(DEFAULT_TIMEOUT_MS, *args)

    suspend fun executeWithTimeout(timeoutMs: Long, vararg args: String): CommandResult =
        executeWithTimeoutInDir(timeoutMs, null, *args)

    suspend fun executeWithTimeoutInDir(
        timeoutMs: Long,
        workingDir: File? = null,
        vararg args: String
    ): CommandResult = withContext(Dispatchers.IO) {
        val startTime = System.currentTimeMillis()

        // 1. Ensure symlinks and filesystem are staged
        glibcManager.ensureSymlinks().getOrThrow()
        bootstrapper.setupFilesystem().getOrThrow()

        val loaderPath = glibcManager.getLoaderPath()
        val libPath = glibcManager.getLibraryPath()
        val enginePath = glibcManager.getEnginePath()

        val context = bootstrapper.context
        val resolvedWorkingDir = if (workingDir != null && workingDir.exists() && workingDir.isDirectory) {
            workingDir
        } else {
            bootstrapper.homeDir
        }
        val fullCommand = ProotRunner.buildProotEngineCommand(
            context = context,
            loaderPath = loaderPath,
            libraryPath = libPath,
            enginePath = enginePath,
            engineArgs = args.toList(),
            workingDir = resolvedWorkingDir.absolutePath
        )

        val prootBin = ProotRunner.getProotBinary(context)
        val useProot = prootBin.exists() && prootBin.canExecute()

        Log.i(TAG, "Executing (proot=$useProot): ${redactCommandForLog(fullCommand)}")

        val processBuilder = ProcessBuilder(fullCommand)
        processBuilder.directory(resolvedWorkingDir)

        // Sanitize and set environment (remove hazardous clearedVars after merging env map)
        val env = processBuilder.environment()
        for ((key, value) in ProotRunner.getProotEngineEnvironment(context)) {
            env[key] = value
        }
        for (cleared in bootstrapper.clearedVars) {
            env.remove(cleared)
        }
        env["AGY_AUTO_UPDATE"] = "0"

        val process = processBuilder.start()
        var stdoutDeferred: Deferred<String>? = null
        var stderrDeferred: Deferred<String>? = null
        val cancelHandle = coroutineContext[Job]?.invokeOnCompletion { cause ->
            if (cause != null && process.isAlive) {
                process.destroyForcibly()
            }
        }

        try {
            // Close stdin immediately so non-interactive subcommands never hang on prompts
            runCatching { process.outputStream.close() }

            // Concurrently drain stdout and stderr to prevent pipe buffer deadlock (capped at MAX_OUTPUT_BYTES)
            // Wrapped with runCatching to prevent child async IOException from cancelling parent scope on destroyForcibly()
            stdoutDeferred = async(Dispatchers.IO) {
                readBoundedStream(process.inputStream, MAX_OUTPUT_BYTES)
            }
            stderrDeferred = async(Dispatchers.IO) {
                readBoundedStream(process.errorStream, MAX_OUTPUT_BYTES)
            }

            val finished = process.waitFor(timeoutMs, TimeUnit.MILLISECONDS)
            coroutineContext.ensureActive()

            if (!finished) {
                Log.w(TAG, "Process timed out after ${timeoutMs}ms, destroying forcibly")
                process.destroyForcibly()
                process.waitFor(5000, TimeUnit.MILLISECONDS)
                stdoutDeferred.cancel()
                stderrDeferred.cancel()
                val stdout = try {
                    stdoutDeferred.await()
                } catch (e: CancellationException) {
                    if (!isActive) throw e
                    ""
                } catch (_: Exception) {
                    ""
                }
                val stderr = try {
                    stderrDeferred.await()
                } catch (e: CancellationException) {
                    if (!isActive) throw e
                    "Process timed out after ${timeoutMs}ms"
                } catch (_: Exception) {
                    "Process timed out after ${timeoutMs}ms"
                }
                return@withContext CommandResult(
                    command = fullCommand,
                    stdout = stdout,
                    stderr = if (stderr.isEmpty()) "Process timed out after ${timeoutMs}ms" else stderr,
                    exitCode = -1,
                    durationMs = System.currentTimeMillis() - startTime
                )
            }

            val stdout = stdoutDeferred.await()
            val stderr = stderrDeferred.await()
            val exitCode = process.exitValue()

            val duration = System.currentTimeMillis() - startTime
            Log.i(TAG, "Command finished in ${duration}ms with exit code $exitCode")

            CommandResult(
                command = fullCommand,
                stdout = stdout,
                stderr = stderr,
                exitCode = exitCode,
                durationMs = duration
            )
        } finally {
            cancelHandle?.dispose()
            if (process.isAlive) {
                Log.w(TAG, "Destroying child process on coroutine cancellation/abort")
                process.destroyForcibly()
                runCatching { process.waitFor(5000, TimeUnit.MILLISECONDS) }
            }
            stdoutDeferred?.cancel()
            stderrDeferred?.cancel()
        }
    }

    private fun readBoundedStream(inputStream: InputStream, maxBytes: Int): String {
        return runCatching {
            inputStream.use { stream ->
                val out = ByteArrayOutputStream()
                val buf = ByteArray(8192)
                var totalStored = 0
                var truncated = false
                while (true) {
                    val n = stream.read(buf)
                    if (n < 0) break
                    if (n > 0) {
                        val remaining = maxBytes - totalStored
                        if (remaining > 0) {
                            val toWrite = minOf(n, remaining)
                            out.write(buf, 0, toWrite)
                            totalStored += toWrite
                            if (toWrite < n) {
                                truncated = true
                            }
                        } else {
                            truncated = true
                        }
                    }
                }
                val text = out.toString(Charsets.UTF_8.name())
                if (truncated) "$text\n... [output truncated at ${maxBytes / (1024 * 1024)} MB]" else text
            }
        }.getOrDefault("")
    }

    private fun redactCommandForLog(command: List<String>): String {
        val redacted = ArrayList<String>(command.size)
        var redactNext = false
        for (arg in command) {
            when {
                redactNext -> {
                    redacted.add("[REDACTED(${arg.length} chars)]")
                    redactNext = false
                }
                arg == "-p" || arg == "--prompt" -> {
                    redacted.add(arg)
                    redactNext = true
                }
                arg.startsWith("-p=") -> {
                    redacted.add("-p=[REDACTED(${arg.length - 3} chars)]")
                }
                arg.startsWith("--prompt=") -> {
                    redacted.add("--prompt=[REDACTED(${arg.length - 9} chars)]")
                }
                else -> redacted.add(arg)
            }
        }
        return redacted.joinToString(" ")
    }

    /**
     * Runs a one-shot `--print` prompt against the agy CLI, optionally scoped to [workingDir].
     */
    suspend fun runPrintPrompt(
        prompt: String,
        model: String? = null,
        conversationId: String? = null,
        workingDir: File? = null,
        timeoutMs: Long = 60_000L
    ): CommandResult {
        val args = mutableListOf(
            "--print",
            "--dangerously-skip-permissions",
            "--output-format", "text"
        )
        if (!model.isNullOrBlank()) {
            args.addAll(listOf("--model", model))
        }
        if (!conversationId.isNullOrBlank()) {
            args.addAll(listOf("--conversation", conversationId))
        }
        args.addAll(listOf("-p", prompt))
        return executeWithTimeoutInDir(timeoutMs, workingDir, *args.toTypedArray())
    }

    /**
     * Executes a command inside the Alpine PRoot micro-environment.
     */
    suspend fun executeInAlpine(context: android.content.Context, vararg args: String): CommandResult {
        val alpineManager = AlpineManager.getInstance(context)
        return alpineManager.execute(*args)
    }
}
