#include <jni.h>
#include <pty.h>
#include <unistd.h>
#include <stdlib.h>
#include <string.h>
#include <fcntl.h>
#include <sys/ioctl.h>
#include <sys/wait.h>
#include <signal.h>
#include <errno.h>
#include <android/log.h>

#define TAG "PtyJni"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, TAG, __VA_ARGS__)

extern char **environ;

static void free_str_array(char **arr, size_t count) {
    if (!arr) return;
    for (size_t i = 0; i < count; i++) {
        if (arr[i] != NULL) {
            free(arr[i]);
            arr[i] = NULL;
        }
    }
    free(arr);
}

static int env_entry_matches_key(const char *entry, const char *key, size_t key_len) {
    return (strncmp(entry, key, key_len) == 0 && entry[key_len] == '=');
}

JNIEXPORT jintArray JNICALL
Java_com_androidworkspace_runtime_PtyNative_forkPty(
    JNIEnv *env, jclass clazz,
    jint rows, jint cols,
    jstring jcmd,
    jobjectArray jargv,
    jobjectArray jenvp,
    jstring jcwd
) {
    (void)clazz;
    if (rows < 1 || rows > 65535 || cols < 1 || cols > 65535) {
        LOGE("forkPty: invalid geometry rows=%d cols=%d", (int)rows, (int)cols);
        return NULL;
    }
    if (jcmd == NULL) {
        LOGE("forkPty: jcmd cannot be NULL");
        return NULL;
    }

    // 1. Pre-allocate and extract all JNI strings in parent before forkpty
    const char *cmd_chars = (*env)->GetStringUTFChars(env, jcmd, NULL);
    if (!cmd_chars) {
        return NULL;
    }
    char *cmd_str = strdup(cmd_chars);
    (*env)->ReleaseStringUTFChars(env, jcmd, cmd_chars);
    if (!cmd_str) {
        return NULL;
    }

    char *child_cwd = NULL;
    if (jcwd != NULL) {
        const char *cwd_chars = (*env)->GetStringUTFChars(env, jcwd, NULL);
        if (cwd_chars) {
            child_cwd = strdup(cwd_chars);
            (*env)->ReleaseStringUTFChars(env, jcwd, cwd_chars);
        }
    }

    jsize argc = 0;
    if (jargv != NULL) {
        argc = (*env)->GetArrayLength(env, jargv);
    }
    size_t argv_cap = (size_t)(argc + 2);
    char **argv_array = calloc(argv_cap, sizeof(char *));
    if (!argv_array) {
        free(cmd_str);
        free(child_cwd);
        return NULL;
    }
    argv_array[0] = strdup(cmd_str);
    int alloc_ok = (argv_array[0] != NULL);
    for (jsize i = 0; i < argc; i++) {
        if (!alloc_ok) break;
        jstring arg = (jstring) (*env)->GetObjectArrayElement(env, jargv, i);
        if (arg != NULL) {
            const char *arg_str = (*env)->GetStringUTFChars(env, arg, NULL);
            if (arg_str) {
                argv_array[i + 1] = strdup(arg_str);
                (*env)->ReleaseStringUTFChars(env, arg, arg_str);
            } else {
                argv_array[i + 1] = strdup("");
            }
            (*env)->DeleteLocalRef(env, arg);
        } else {
            argv_array[i + 1] = strdup("");
        }
        if (!argv_array[i + 1]) {
            alloc_ok = 0;
            break;
        }
    }
    argv_array[argc + 1] = NULL;
    if (!alloc_ok) {
        free(cmd_str);
        free(child_cwd);
        free_str_array(argv_array, argv_cap);
        return NULL;
    }

    // Extract provided environment entries from jenvp
    jsize jenv_len = 0;
    if (jenvp != NULL) {
        jenv_len = (*env)->GetArrayLength(env, jenvp);
    }
    size_t jenv_cap = (size_t)(jenv_len + 1);
    char **jenv_entries = NULL;
    if (jenv_len > 0) {
        jenv_entries = calloc(jenv_cap, sizeof(char *));
        if (jenv_entries) {
            for (jsize i = 0; i < jenv_len; i++) {
                jstring entry = (jstring) (*env)->GetObjectArrayElement(env, jenvp, i);
                if (entry != NULL) {
                    const char *entry_str = (*env)->GetStringUTFChars(env, entry, NULL);
                    jenv_entries[i] = entry_str ? strdup(entry_str) : strdup("");
                    if (entry_str) (*env)->ReleaseStringUTFChars(env, entry, entry_str);
                    (*env)->DeleteLocalRef(env, entry);
                } else {
                    jenv_entries[i] = strdup("");
                }
                if (!jenv_entries[i]) {
                    alloc_ok = 0;
                    break;
                }
            }
            jenv_entries[jenv_len] = NULL;
            if (!alloc_ok) {
                free(cmd_str);
                free(child_cwd);
                free_str_array(argv_array, argv_cap);
                free_str_array(jenv_entries, jenv_cap);
                return NULL;
            }
        }
    }

    // Build sanitized child environment array
    int env_count = 0;
    if (environ) {
        while (environ[env_count]) {
            env_count++;
        }
    }
    size_t child_env_cap = (size_t)(env_count + jenv_len + 1);
    char **child_envp = calloc(child_env_cap, sizeof(char *));
    if (!child_envp) {
        free(cmd_str);
        free(child_cwd);
        free_str_array(argv_array, argv_cap);
        if (jenv_entries) free_str_array(jenv_entries, jenv_cap);
        return NULL;
    }

    int child_env_idx = 0;
    // Copy existing environ excluding preloads and overridden variables
    if (environ) {
        for (int i = 0; environ[i] != NULL; i++) {
            const char *entry = environ[i];
            // Filter preloads and hazardous loader variables
            if (strncmp(entry, "LD_PRELOAD=", 11) == 0 ||
                strncmp(entry, "LD_AUDIT=", 9) == 0 ||
                strncmp(entry, "LD_LIBRARY_PATH=", 16) == 0 ||
                strncmp(entry, "TERMUX_VERSION=", 15) == 0) {
                continue;
            }

            // Check if overridden by jenv_entries
            int overridden = 0;
            if (jenv_entries) {
                const char *eq = strchr(entry, '=');
                size_t key_len = eq ? (size_t)(eq - entry) : strlen(entry);
                for (jsize j = 0; j < jenv_len; j++) {
                    if (jenv_entries[j] && env_entry_matches_key(jenv_entries[j], entry, key_len)) {
                        overridden = 1;
                        break;
                    }
                }
            }

            if (!overridden) {
                char *copied = strdup(entry);
                if (!copied) {
                    alloc_ok = 0;
                    break;
                }
                child_envp[child_env_idx++] = copied;
            }
        }
    }

    // Append provided jenv entries (skip hazardous preload/audit/version overrides)
    if (alloc_ok && jenv_entries) {
        for (jsize j = 0; j < jenv_len; j++) {
            if (jenv_entries[j] && jenv_entries[j][0] != '\0') {
                if (strncmp(jenv_entries[j], "LD_PRELOAD=", 11) == 0 ||
                    strncmp(jenv_entries[j], "LD_AUDIT=", 9) == 0 ||
                    strncmp(jenv_entries[j], "TERMUX_VERSION=", 15) == 0) {
                    continue;
                }
                char *copied = strdup(jenv_entries[j]);
                if (!copied) {
                    alloc_ok = 0;
                    break;
                }
                child_envp[child_env_idx++] = copied;
            }
        }
    }

    if (!alloc_ok) {
        free(cmd_str);
        free(child_cwd);
        free_str_array(argv_array, argv_cap);
        if (jenv_entries) free_str_array(jenv_entries, jenv_cap);
        free_str_array(child_envp, child_env_cap);
        return NULL;
    }

    if (jenv_entries) {
        free_str_array(jenv_entries, jenv_cap);
        jenv_entries = NULL;
    }
    child_envp[child_env_idx] = NULL;

    // Terminal geometry setup
    struct winsize ws;
    memset(&ws, 0, sizeof(ws));
    ws.ws_row = (unsigned short) rows;
    ws.ws_col = (unsigned short) cols;
    ws.ws_xpixel = 0;
    ws.ws_ypixel = 0;

    long max_fd = sysconf(_SC_OPEN_MAX);
    if (max_fd <= 0 || max_fd > 65536) {
        max_fd = 65536;
    }

    int master_fd = -1;
    pid_t pid = forkpty(&master_fd, NULL, NULL, &ws);

    if (pid < 0) {
        LOGE("forkpty failed: %s", strerror(errno));
        free(cmd_str);
        free(child_cwd);
        free_str_array(argv_array, argv_cap);
        free_str_array(child_envp, child_env_cap);
        return NULL;
    }

    if (pid == 0) {
        // --- Child Process ---
        // ONLY async-signal-safe calls permitted here.
        // No JNI calls, no malloc/free/strdup, no Android logging.
        for (int fd = 3; fd < (int)max_fd; fd++) {
            close(fd);
        }

        if (child_cwd != NULL && child_cwd[0] != '\0') {
            if (chdir(child_cwd) != 0) {
                const char msg[] = "chdir failed\n";
                (void)write(2, msg, sizeof(msg) - 1);
                _exit(126);
            }
        }

        if (child_envp != NULL) {
            environ = child_envp;
        }

        execvp(cmd_str, argv_array);

        // If execvp returns, execution failed
        const char msg[] = "execvp failed\n";
        (void)write(2, msg, sizeof(msg) - 1);
        _exit(127);
    }

    // --- Parent Process ---
    // BUG-013: Set FD_CLOEXEC immediately on master_fd to prevent FD leakage into subsequent forks
    fcntl(master_fd, F_SETFD, FD_CLOEXEC);

    // Clean up temporary allocations in parent address space
    free(cmd_str);
    free(child_cwd);
    free_str_array(argv_array, argv_cap);
    free_str_array(child_envp, child_env_cap);

    // Return master fd and child pid to Kotlin
    jintArray result = (*env)->NewIntArray(env, 2);
    if (result != NULL) {
        jint vals[2] = { master_fd, (jint) pid };
        (*env)->SetIntArrayRegion(env, result, 0, 2, vals);
        LOGI("forkpty spawned child pid=%d, master_fd=%d", pid, master_fd);
    } else {
        // BUG-013: Handle JVM allocation failure: clean up master_fd and reap child process
        LOGE("forkPty: failed to allocate return jintArray");
        close(master_fd);
        kill((pid_t) pid, SIGKILL);
        kill(-(pid_t) pid, SIGKILL);
        pid_t wp;
        do {
            wp = waitpid((pid_t) pid, NULL, 0);
        } while (wp < 0 && errno == EINTR);
    }
    return result;
}

JNIEXPORT jint JNICALL
Java_com_androidworkspace_runtime_PtyNative_resizePty(
    JNIEnv *env, jclass clazz,
    jint master_fd, jint rows, jint cols
) {
    (void)env;
    (void)clazz;
    if (master_fd < 0 || rows < 1 || rows > 65535 || cols < 1 || cols > 65535) {
        LOGE("resizePty: invalid args master_fd=%d rows=%d cols=%d", (int)master_fd, (int)rows, (int)cols);
        return -1;
    }
    struct winsize ws;
    memset(&ws, 0, sizeof(ws));
    ws.ws_row = (unsigned short) rows;
    ws.ws_col = (unsigned short) cols;
    ws.ws_xpixel = 0;
    ws.ws_ypixel = 0;
    return ioctl(master_fd, TIOCSWINSZ, &ws);
}

JNIEXPORT jint JNICALL
Java_com_androidworkspace_runtime_PtyNative_waitForProcess(
    JNIEnv *env, jclass clazz, jint pid
) {
    (void)env;
    (void)clazz;
    if (pid <= 0) {
        LOGE("waitForProcess: invalid pid=%d", (int)pid);
        return -1;
    }
    int status = 0;
    pid_t result;
    // BUG-013: Handle EINTR signal interruption gracefully in waitpid loop
    do {
        result = waitpid((pid_t) pid, &status, 0);
    } while (result < 0 && errno == EINTR);

    if (result < 0) {
        LOGE("waitpid error: %s", strerror(errno));
        return -1;
    }
    if (WIFEXITED(status)) {
        return WEXITSTATUS(status);
    } else if (WIFSIGNALED(status)) {
        return 128 + WTERMSIG(status);
    }
    return 0;
}

JNIEXPORT void JNICALL
Java_com_androidworkspace_runtime_PtyNative_sendSignal(
    JNIEnv *env, jclass clazz, jint pid, jint signal
) {
    (void)env;
    (void)clazz;
    if (pid <= 1) {
        LOGE("sendSignal: refusing invalid pid=%d", (int)pid);
        return;
    }
    switch (signal) {
        case SIGINT:
        case SIGTERM:
        case SIGKILL:
        case SIGHUP:
        case SIGWINCH:
        case SIGCONT:
        case SIGSTOP:
        case SIGTSTP:
            break;
        default:
            LOGE("sendSignal: refusing disallowed signal=%d for pid=%d", (int)signal, (int)pid);
            return;
    }
    // BUG-013: Signal both the session leader and the child process group to terminate subshells
    kill((pid_t) pid, signal);
    kill(-(pid_t) pid, signal);
}
