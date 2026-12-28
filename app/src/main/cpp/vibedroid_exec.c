/*
 * VibeDroid native exec wrapper.
 *
 * Android 10+ blocks executing files from an app's writable home directory
 * (W^X), so shell scripts stored in filesDir cannot be used as PATH wrappers.
 * This small ELF executable is packaged as a native library and installed
 * into nativeLibraryDir, where execution is permitted. Host-side commands
 * (sh, git, python3, node, ...) are symlinked to this binary and transparently
 * forwarded into the Alpine PRoot sandbox.
 *
 * Environment variables (set by BunEngineManager / LinuxSandboxManager):
 *   VIBE_PROOT_BIN      absolute path to libproot.so in nativeLibraryDir
 *   VIBE_PROOT_ROOTFS   absolute path to the installed Alpine rootfs
 *   VIBE_FILES_DIR      app filesDir (bound at /app-data)
 *   VIBE_CACHE_DIR      app cacheDir (bound at /tmp)
 */
#include <errno.h>
#include <limits.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>

static const char *base_name(const char *path) {
    const char *slash = strrchr(path, '/');
    return slash ? slash + 1 : path;
}

static int map_host_path(const char *cwd, const char *prefix, const char *guest,
                         char *out, size_t out_size) {
    size_t len = strlen(prefix);
    if (strncmp(cwd, prefix, len) != 0) return 0;
    if (cwd[len] != '\0' && cwd[len] != '/') return 0;
    snprintf(out, out_size, "%s%s", guest, cwd + len);
    return 1;
}

int main(int argc, char **argv) {
    const char *bin = getenv("VIBE_PROOT_BIN");
    const char *rootfs = getenv("VIBE_PROOT_ROOTFS");
    const char *files_dir = getenv("VIBE_FILES_DIR");
    const char *cache_dir = getenv("VIBE_CACHE_DIR");
    if (!bin || !rootfs || !files_dir || !cache_dir) {
        fprintf(stderr, "vibedroid-exec: missing VIBE_PROOT_* environment\n");
        return 127;
    }

    const char *name = base_name(argv[0] ? argv[0] : "sh");
    const char *program = NULL;
    int arg_start = 1;
    if (strcmp(name, "sandbox-exec.sh") == 0) {
        if (argc < 2) {
            fprintf(stderr, "vibedroid-exec: sandbox-exec.sh requires a program\n");
            return 127;
        }
        program = argv[1];
        arg_start = 2;
    } else if (strcmp(name, "libvibedroid-exec.so") == 0 || strcmp(name, "sh") == 0) {
        program = "/bin/sh";
    } else if (strcmp(name, "bash") == 0) {
        program = "/bin/bash";
    } else if (strcmp(name, "ash") == 0) {
        program = "/bin/ash";
    } else if (strcmp(name, "git") == 0) {
        program = "/usr/bin/git";
    } else if (strcmp(name, "python") == 0 || strcmp(name, "python3") == 0) {
        program = "/usr/bin/python3";
    } else if (strcmp(name, "pip") == 0 || strcmp(name, "pip3") == 0) {
        program = "/usr/bin/pip3";
    } else if (strcmp(name, "node") == 0) {
        program = "/usr/bin/node";
    } else if (strcmp(name, "npm") == 0) {
        program = "/usr/bin/npm";
    } else if (strcmp(name, "npx") == 0) {
        program = "/usr/bin/npx";
    } else if (strcmp(name, "uv") == 0) {
        program = "/usr/bin/uv";
    } else if (strcmp(name, "uvx") == 0) {
        program = "/usr/bin/uvx";
    } else if (strcmp(name, "curl") == 0) {
        program = "/usr/bin/curl";
    } else if (strcmp(name, "wget") == 0) {
        program = "/usr/bin/wget";
    } else if (strcmp(name, "apk") == 0) {
        program = "/sbin/apk";
    } else {
        fprintf(stderr, "vibedroid-exec: unknown command name: %s\n", name);
        return 127;
    }

    char cwd[PATH_MAX];
    if (!getcwd(cwd, sizeof(cwd))) {
        snprintf(cwd, sizeof(cwd), "%s", "/root");
    }
    char workdir[PATH_MAX + 32];
    if (!map_host_path(cwd, files_dir, "/app-data", workdir, sizeof(workdir)) &&
        !map_host_path(cwd, cache_dir, "/tmp", workdir, sizeof(workdir)) &&
        !map_host_path(cwd, "/storage/emulated/0", "/sdcard", workdir, sizeof(workdir))) {
        snprintf(workdir, sizeof(workdir), "%s", "/root");
    }

    char bind_cache[PATH_MAX + 16];
    char bind_files[PATH_MAX + 16];
    snprintf(bind_cache, sizeof(bind_cache), "%s:/tmp", cache_dir);
    snprintf(bind_files, sizeof(bind_files), "%s:/app-data", files_dir);

    size_t cap = (size_t)argc + 40;
    char **args = calloc(cap, sizeof(char *));
    if (!args) {
        fprintf(stderr, "vibedroid-exec: out of memory\n");
        return 127;
    }
    int i = 0;
    args[i++] = (char *)bin;
    args[i++] = "--link2symlink";
    args[i++] = "-0";
    args[i++] = "-r";
    args[i++] = (char *)rootfs;
    args[i++] = "-b";
    args[i++] = "/dev";
    args[i++] = "-b";
    args[i++] = "/proc";
    args[i++] = "-b";
    args[i++] = "/sys";
    args[i++] = "-b";
    args[i++] = bind_cache;
    args[i++] = "-b";
    args[i++] = bind_files;
    args[i++] = "-b";
    args[i++] = "/storage/emulated/0:/sdcard";
    args[i++] = "-w";
    args[i++] = workdir;
    args[i++] = "/usr/bin/env";
    args[i++] = "-i";
    args[i++] = "HOME=/root";
    args[i++] = "PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin";
    args[i++] = "TERM=xterm-256color";
    args[i++] = (char *)program;
    for (int j = arg_start; j < argc; j++) {
        args[i++] = argv[j];
    }
    args[i] = NULL;

    execv(bin, args);
    fprintf(stderr, "vibedroid-exec: cannot execute %s: %s\n", bin, strerror(errno));
    return 127;
}
