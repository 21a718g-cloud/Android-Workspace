#include <stdio.h>
#include <stdlib.h>
#include <stdarg.h>
#include <string.h>
#include <unistd.h>
#include <errno.h>
#include <sys/stat.h>
#include <libgen.h>
#include <android/log.h>

#define TAG "AgyaProotBridge"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, TAG, __VA_ARGS__)

extern char **environ;

// Use lstat() so that guest symlinks like /bin/sh -> /bin/busybox are properly detected
static int path_exists(const char *path) {
    struct stat st;
    return (lstat(path, &st) == 0);
}

// Check if a readable regular file exists (ensures proot never fails to sanitize bindings)
static int regular_file_exists(const char *path) {
    struct stat st;
    return (stat(path, &st) == 0 && S_ISREG(st.st_mode));
}

static int checked_snprintf(char *buf, size_t size, const char *fmt, ...) {
    if (!buf || size == 0) return 0;
    va_list ap;
    va_start(ap, fmt);
    int n = vsnprintf(buf, size, fmt, ap);
    va_end(ap);
    return (n >= 0 && (size_t)n < size);
}

static int is_bash_invocation(int argc, char **argv) {
    if (argc <= 0 || argv == NULL || argv[0] == NULL) {
        return 0;
    }
    char *argv0_copy = strdup(argv[0]);
    if (!argv0_copy) {
        return 0;
    }
    const char *base = basename(argv0_copy);
    int is_bash = (base != NULL && strcmp(base, "bash") == 0);
    free(argv0_copy);
    return is_bash;
}

static int path_contains_dir(const char *path_env, const char *target_dir) {
    if (!path_env || !target_dir) return 0;
    size_t target_len = strlen(target_dir);
    const char *p = path_env;
    while (*p != '\0') {
        const char *colon = strchr(p, ':');
        size_t seg_len = colon ? (size_t)(colon - p) : strlen(p);
        if (seg_len == target_len && strncmp(p, target_dir, target_len) == 0) {
            return 1;
        }
        if (!colon) break;
        p = colon + 1;
    }
    return 0;
}

static int env_matches_key(const char *entry, const char *key, size_t key_len) {
    return (strncmp(entry, key, key_len) == 0 && entry[key_len] == '=');
}

static void free_env_array(char **envp) {
    if (!envp) return;
    for (size_t i = 0; envp[i] != NULL; i++) {
        free(envp[i]);
    }
    free(envp);
}

static void unset_env_in_array(char **envp, size_t *count, const char *key) {
    size_t key_len = strlen(key);
    size_t i = 0;
    while (i < *count) {
        if (envp[i] && env_matches_key(envp[i], key, key_len)) {
            free(envp[i]);
            for (size_t j = i; j + 1 < *count; j++) {
                envp[j] = envp[j + 1];
            }
            (*count)--;
            envp[*count] = NULL;
        } else {
            i++;
        }
    }
}

static int set_env_in_array(char **envp, size_t *count, size_t cap, const char *key, const char *val, int overwrite) {
    size_t key_len = strlen(key);
    for (size_t i = 0; i < *count; i++) {
        if (envp[i] && env_matches_key(envp[i], key, key_len)) {
            if (!overwrite) {
                return 1;
            }
            size_t needed = key_len + 1 + strlen(val) + 1;
            char *entry = malloc(needed);
            if (!entry) return 0;
            if (!checked_snprintf(entry, needed, "%s=%s", key, val)) {
                free(entry);
                return 0;
            }
            free(envp[i]);
            envp[i] = entry;
            return 1;
        }
    }
    if (*count + 1 >= cap) return 0;
    size_t needed = key_len + 1 + strlen(val) + 1;
    char *entry = malloc(needed);
    if (!entry) return 0;
    if (!checked_snprintf(entry, needed, "%s=%s", key, val)) {
        free(entry);
        return 0;
    }
    envp[(*count)++] = entry;
    envp[*count] = NULL;
    return 1;
}

int main(int argc, char **argv, char **envp) {
    (void)envp;
    const char *use_alpine = getenv("AGYA_USE_ALPINE");
    const char *alpine_dir = getenv("AGYA_ALPINE_DIR");
    const char *native_dir = getenv("AGYA_NATIVE_DIR");
    const char *app_dir = getenv("AGYA_APP_DIR");

    // Auto-detect native_dir from /proc/self/exe if not set
    char self_path[1024];
    char detected_native_dir[1024];
    if (!native_dir || strlen(native_dir) == 0) {
        ssize_t len = readlink("/proc/self/exe", self_path, sizeof(self_path) - 1);
        if (len > 0) {
            self_path[len] = '\0';
            char *dir = dirname(self_path);
            strncpy(detected_native_dir, dir, sizeof(detected_native_dir) - 1);
            detected_native_dir[sizeof(detected_native_dir) - 1] = '\0';
            native_dir = detected_native_dir;
        }
    }

    // Default use_alpine is enabled if not explicitly disabled ("0")
    int should_use_alpine = 1;
    if (use_alpine && strcmp(use_alpine, "0") == 0) {
        should_use_alpine = 0;
    }

    // AUD-030: Check if we are already executing inside a PRoot environment.
    // When executing inside an existing PRoot container, NEVER invoke proot again!
    // Nested PRoot triggers Linux kernel ptrace collisions and crashes child processes with:
    // "proot info: vpid 1: terminated with signal 11".
    // Instead, directly execute the container shell (/bin/bash, /bin/sh, or /bin/ash), or fallback to Android /system/bin/sh.
    const char *in_proot = getenv("AGYA_IN_PROOT");
    const char *proot_tmp_env = getenv("PROOT_TMP_DIR");
    if ((in_proot && strcmp(in_proot, "1") == 0) || proot_tmp_env != NULL) {
        LOGI("libproot_bridge: Running inside PRoot container. Bypassing nested proot execution.");
        if (is_bash_invocation(argc, argv) && path_exists("/bin/bash")) {
            execve("/bin/bash", argv, environ);
        }
        if (path_exists("/bin/sh")) {
            execve("/bin/sh", argv, environ);
        }
        if (path_exists("/bin/ash")) {
            execve("/bin/ash", argv, environ);
        }
        // If /bin/sh is missing in current root, check Alpine guest rootfs before dropping to Android system shell
        if (alpine_dir && strlen(alpine_dir) > 0) {
            char alpine_sh[1024];
            if (checked_snprintf(alpine_sh, sizeof(alpine_sh), "%s/bin/sh", alpine_dir) && path_exists(alpine_sh)) {
                execve(alpine_sh, argv, environ);
            }
        }
        execve("/system/bin/sh", argv, environ);
        LOGE("libproot_bridge: Container shell execve failed (%d: %s)", errno, strerror(errno));
        return 127;
    }

    char proot_bin[1024];
    char proot_loader[1024];
    char proot_loader32[1024];
    char alpine_sh[1024];
    char alpine_busybox[1024];
    char proot_tmp[1024];
    char l2s_dir[1024];
    char resolv_bind[1056];
    char home_bind[1056];
    char glibc_bind[1024];
    char fake_stat[1024], fake_stat_bind[1056];
    char fake_loadavg[1024], fake_loadavg_bind[1056];
    char fake_uptime[1024], fake_uptime_bind[1056];
    char fake_version[1024], fake_version_bind[1056];

    if (should_use_alpine && alpine_dir && native_dir) {
        int paths_ok =
            checked_snprintf(proot_bin, sizeof(proot_bin), "%s/libproot.so", native_dir) &&
            checked_snprintf(proot_loader, sizeof(proot_loader), "%s/libproot-loader.so", native_dir) &&
            checked_snprintf(alpine_sh, sizeof(alpine_sh), "%s/bin/sh", alpine_dir) &&
            checked_snprintf(alpine_busybox, sizeof(alpine_busybox), "%s/bin/busybox", alpine_dir) &&
            checked_snprintf(l2s_dir, sizeof(l2s_dir), "%s/.l2s", alpine_dir);

        int has_loader32 = checked_snprintf(proot_loader32, sizeof(proot_loader32), "%s/libproot-loader32.so", native_dir);

        if (app_dir) {
            paths_ok = paths_ok && checked_snprintf(proot_tmp, sizeof(proot_tmp), "%s/cache/proot_tmp", app_dir);
            char resolv_file[1024];
            if (checked_snprintf(resolv_file, sizeof(resolv_file), "%s/files/glibc-rt/etc/resolv.conf", app_dir) &&
                regular_file_exists(resolv_file)) {
                if (!checked_snprintf(resolv_bind, sizeof(resolv_bind), "%s:/etc/resolv.conf", resolv_file)) {
                    resolv_bind[0] = '\0';
                }
            } else {
                resolv_bind[0] = '\0';
            }
            if (!checked_snprintf(home_bind, sizeof(home_bind), "%s/files/home:/root/workspace", app_dir)) {
                home_bind[0] = '\0';
            }
        } else {
            paths_ok = paths_ok && checked_snprintf(proot_tmp, sizeof(proot_tmp), "%s/tmp", alpine_dir);
            resolv_bind[0] = '\0';
            home_bind[0] = '\0';
        }

        // Verify proot binary and Alpine rootfs exist (checking sh symlink or busybox binary)
        if (paths_ok && path_exists(proot_bin) && (path_exists(alpine_sh) || path_exists(alpine_busybox))) {
            // Ensure temp directory and link2symlink directory exist
            mkdir(proot_tmp, 0755);
            mkdir(l2s_dir, 0755);

            // Build isolated proot environment without mutating global environ prior to execve()
            size_t env_count = 0;
            if (environ) {
                while (environ[env_count] != NULL) {
                    env_count++;
                }
            }
            size_t env_cap = env_count + 16;
            char **proot_envp = calloc(env_cap, sizeof(char *));
            size_t proot_env_count = 0;
            int env_ok = (proot_envp != NULL);
            if (env_ok && environ) {
                for (size_t i = 0; i < env_count; i++) {
                    proot_envp[i] = strdup(environ[i]);
                    if (!proot_envp[i]) {
                        env_ok = 0;
                        break;
                    }
                    proot_env_count++;
                }
                if (env_ok) {
                    proot_envp[proot_env_count] = NULL;
                }
            }

            if (env_ok) {
                // Unset LD_PRELOAD to prevent host bionic libraries from corrupting guest musl binaries
                unset_env_in_array(proot_envp, &proot_env_count, "LD_PRELOAD");

                env_ok = env_ok && set_env_in_array(proot_envp, &proot_env_count, env_cap, "PROOT_LOADER", proot_loader, 1);
                if (env_ok && has_loader32 && path_exists(proot_loader32)) {
                    env_ok = set_env_in_array(proot_envp, &proot_env_count, env_cap, "PROOT_LOADER_32", proot_loader32, 1);
                }
                env_ok = env_ok && set_env_in_array(proot_envp, &proot_env_count, env_cap, "PROOT_TMP_DIR", proot_tmp, 1);
                env_ok = env_ok && set_env_in_array(proot_envp, &proot_env_count, env_cap, "PROOT_NO_SECCOMP", "1", 1);
                env_ok = env_ok && set_env_in_array(proot_envp, &proot_env_count, env_cap, "PROOT_L2S_DIR", l2s_dir, 1);
                env_ok = env_ok && set_env_in_array(proot_envp, &proot_env_count, env_cap, "AGYA_IN_PROOT", "1", 1);
                env_ok = env_ok && set_env_in_array(proot_envp, &proot_env_count, env_cap, "HOME", "/root", 1);
                env_ok = env_ok && set_env_in_array(proot_envp, &proot_env_count, env_cap, "TERM", "xterm-256color", 0);
                env_ok = env_ok && set_env_in_array(proot_envp, &proot_env_count, env_cap, "COLORTERM", "truecolor", 0);
                env_ok = env_ok && set_env_in_array(proot_envp, &proot_env_count, env_cap, "LANG", "C.UTF-8", 1);
                env_ok = env_ok && set_env_in_array(proot_envp, &proot_env_count, env_cap, "SSL_CERT_FILE", "/etc/ssl/cert.pem", 1);

                // Ensure guest utilities (/usr/local/bin, /usr/bin, /bin, /sbin) are available in PATH
                if (env_ok) {
                    const char *existing_path = getenv("PATH");
                    if (existing_path && existing_path[0] != '\0') {
                        if (!path_contains_dir(existing_path, "/usr/bin")) {
                            const char *prefix = "/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin:";
                            size_t path_len = strlen(prefix) + strlen(existing_path) + 1;
                            char *new_path = malloc(path_len);
                            if (!new_path) {
                                env_ok = 0;
                            } else {
                                if (!checked_snprintf(new_path, path_len, "%s%s", prefix, existing_path) ||
                                    !set_env_in_array(proot_envp, &proot_env_count, env_cap, "PATH", new_path, 1)) {
                                    env_ok = 0;
                                }
                                free(new_path);
                            }
                        }
                    } else {
                        env_ok = set_env_in_array(
                            proot_envp, &proot_env_count, env_cap,
                            "PATH", "/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin:/system/bin", 1
                        );
                    }
                }
            }

            // Get current working directory and translate host path to guest rootfs path
            char cwd[1024];
            const char *work_dir = getcwd(cwd, sizeof(cwd));
            char guest_work_dir[1024];

            char host_home[1024];
            host_home[0] = '\0';
            if (app_dir) {
                if (!checked_snprintf(host_home, sizeof(host_home), "%s/files/home", app_dir)) {
                    host_home[0] = '\0';
                }
            }

            if (work_dir) {
                size_t home_len = strlen(host_home);
                if (home_len > 0 && strcmp(work_dir, host_home) == 0) {
                    checked_snprintf(guest_work_dir, sizeof(guest_work_dir), "/root/workspace");
                } else if (home_len > 0 && strncmp(work_dir, host_home, home_len) == 0 && work_dir[home_len] == '/') {
                    if (!checked_snprintf(guest_work_dir, sizeof(guest_work_dir), "/root/workspace%s", work_dir + home_len)) {
                        checked_snprintf(guest_work_dir, sizeof(guest_work_dir), "/root/workspace");
                    }
                } else if (strncmp(work_dir, "/storage", 8) == 0 || strncmp(work_dir, "/sdcard", 7) == 0) {
                    if (!checked_snprintf(guest_work_dir, sizeof(guest_work_dir), "%s", work_dir)) {
                        checked_snprintf(guest_work_dir, sizeof(guest_work_dir), "/root");
                    }
                } else {
                    // Outside guest mounts - fallback to mapped workspace or guest root
                    if (home_bind[0] != '\0') {
                        checked_snprintf(guest_work_dir, sizeof(guest_work_dir), "/root/workspace");
                    } else {
                        checked_snprintf(guest_work_dir, sizeof(guest_work_dir), "/root");
                    }
                }
            } else {
                if (home_bind[0] != '\0') {
                    checked_snprintf(guest_work_dir, sizeof(guest_work_dir), "/root/workspace");
                } else {
                    checked_snprintf(guest_work_dir, sizeof(guest_work_dir), "/root");
                }
            }

            // Build proot argv
            // Base capacity: 48 fixed/conditional flags + argc
            int safe_argc = argc > 0 ? argc : 0;
            char **new_argv = env_ok ? malloc((size_t)(safe_argc + 64) * sizeof(char *)) : NULL;
            if (new_argv) {
                int idx = 0;
                new_argv[idx++] = proot_bin;
                new_argv[idx++] = "-0";
                new_argv[idx++] = "-L";
                new_argv[idx++] = "-r";
                new_argv[idx++] = (char *)alpine_dir;
                new_argv[idx++] = "-w";
                new_argv[idx++] = guest_work_dir;
                new_argv[idx++] = "--link2symlink";
                new_argv[idx++] = "--sysvipc";
                new_argv[idx++] = "--kill-on-exit";
                new_argv[idx++] = "-b";
                new_argv[idx++] = "/dev";
                new_argv[idx++] = "-b";
                new_argv[idx++] = "/proc";

                // Bind fallback fake /proc files if available (must be mounted after base /proc)
                if (checked_snprintf(fake_stat, sizeof(fake_stat), "%s/proc/.fake/.stat", alpine_dir) &&
                    regular_file_exists(fake_stat) &&
                    checked_snprintf(fake_stat_bind, sizeof(fake_stat_bind), "%s:/proc/stat", fake_stat)) {
                    new_argv[idx++] = "-b";
                    new_argv[idx++] = fake_stat_bind;
                }
                if (checked_snprintf(fake_loadavg, sizeof(fake_loadavg), "%s/proc/.fake/.loadavg", alpine_dir) &&
                    regular_file_exists(fake_loadavg) &&
                    checked_snprintf(fake_loadavg_bind, sizeof(fake_loadavg_bind), "%s:/proc/loadavg", fake_loadavg)) {
                    new_argv[idx++] = "-b";
                    new_argv[idx++] = fake_loadavg_bind;
                }
                if (checked_snprintf(fake_uptime, sizeof(fake_uptime), "%s/proc/.fake/.uptime", alpine_dir) &&
                    regular_file_exists(fake_uptime) &&
                    checked_snprintf(fake_uptime_bind, sizeof(fake_uptime_bind), "%s:/proc/uptime", fake_uptime)) {
                    new_argv[idx++] = "-b";
                    new_argv[idx++] = fake_uptime_bind;
                }
                if (checked_snprintf(fake_version, sizeof(fake_version), "%s/proc/.fake/.version", alpine_dir) &&
                    regular_file_exists(fake_version) &&
                    checked_snprintf(fake_version_bind, sizeof(fake_version_bind), "%s:/proc/version", fake_version)) {
                    new_argv[idx++] = "-b";
                    new_argv[idx++] = fake_version_bind;
                }

                new_argv[idx++] = "-b";
                new_argv[idx++] = "/sys";
                new_argv[idx++] = "-b";
                new_argv[idx++] = "/system";
                // BUG-010: Bind only native binaries and glibc runtime instead of exposing entire /data partition
                new_argv[idx++] = "-b";
                new_argv[idx++] = (char *)native_dir;
                if (app_dir &&
                    checked_snprintf(glibc_bind, sizeof(glibc_bind), "%s/files/glibc-rt", app_dir) &&
                    path_exists(glibc_bind)) {
                    new_argv[idx++] = "-b";
                    new_argv[idx++] = glibc_bind;
                }
                new_argv[idx++] = "-b";
                new_argv[idx++] = "/apex";
                new_argv[idx++] = "-b";
                new_argv[idx++] = "/storage";
                new_argv[idx++] = "-b";
                new_argv[idx++] = "/sdcard";

                if (resolv_bind[0] != '\0') {
                    new_argv[idx++] = "-b";
                    new_argv[idx++] = resolv_bind;
                }
                if (home_bind[0] != '\0') {
                    new_argv[idx++] = "-b";
                    new_argv[idx++] = home_bind;
                }

                // BUG-010: Run /bin/bash if caller requested bash and it exists in rootfs
                char guest_bash[1024];
                if (is_bash_invocation(argc, argv) &&
                    checked_snprintf(guest_bash, sizeof(guest_bash), "%s/bin/bash", alpine_dir) &&
                    path_exists(guest_bash)) {
                    new_argv[idx++] = "/bin/bash";
                } else {
                    new_argv[idx++] = "/bin/sh";
                }

                // Pass along all caller arguments (skipping argv[0] which was sh or bash)
                for (int i = 1; i < safe_argc; i++) {
                    new_argv[idx++] = argv[i];
                }
                new_argv[idx] = NULL;

                execve(proot_bin, new_argv, proot_envp);
                LOGW("execve proot failed (%d: %s), falling back to /system/bin/sh", errno, strerror(errno));
                free(new_argv);
            }
            free_env_array(proot_envp);
        }
    }

    // Direct fallback to Android system shell
    execve("/system/bin/sh", argv, environ);
    LOGE("execve /system/bin/sh failed (%d: %s)", errno, strerror(errno));
    return 127;
}
