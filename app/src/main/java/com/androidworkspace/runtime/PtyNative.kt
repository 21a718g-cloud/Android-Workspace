package com.androidworkspace.runtime

/**
 * JNI wrapper interfacing with libpty_jni.so for POSIX pseudo-terminal lifecycle.
 */
object PtyNative {

    init {
        System.loadLibrary("pty_jni")
    }

    /**
     * Spawns a child process inside a allocated pseudo-terminal via forkpty().
     *
     * @param rows Initial terminal rows
     * @param cols Initial terminal columns
     * @param command Path to executable binary (or glibc loader)
     * @param argv Array of command arguments
     * @param envp Array of environment variables formatted as "KEY=VALUE"
     * @param cwd Path to working directory
     * @return IntArray of [masterFd, childPid]
     */
    external fun forkPty(
        rows: Int,
        cols: Int,
        command: String,
        argv: Array<String>,
        envp: Array<String>,
        cwd: String?
    ): IntArray?

    /**
     * Resizes the terminal window via TIOCSWINSZ ioctl on the master file descriptor.
     */
    external fun resizePty(masterFd: Int, rows: Int, cols: Int): Int

    /**
     * Blocks or waits for process termination via waitpid().
     * Returns exit status or 128 + signal.
     */
    external fun waitForProcess(pid: Int): Int

    /**
     * Dispatches a Unix signal (SIGTERM=15, SIGKILL=9, SIGINT=2) to the child process.
     */
    external fun sendSignal(pid: Int, signal: Int)
}
