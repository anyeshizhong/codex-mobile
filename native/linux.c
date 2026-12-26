// Android entry point for a fixed set of executables installed in the signed APK.
#include <limits.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>

static void join(char *dest, const char *dir, const char *name) {
    int n = snprintf(dest, PATH_MAX, "%s/%s", dir, name);
    if (n < 0 || n >= PATH_MAX) _exit(126);
}

int main(int argc, char **argv) {
    char base[PATH_MAX], loader[PATH_MAX], program[PATH_MAX], libs[PATH_MAX];
    char shell[PATH_MAX], terminfo[PATH_MAX], path[2*PATH_MAX];
    ssize_t n = readlink("/proc/self/exe", base, sizeof(base)-1);
    const char *root = getenv("SX_LINUX");
    if (argc < 1 || n <= 0 || n >= sizeof(base)-1 || !root || root[0] != '/') return 126;
    base[n] = 0;
    char *slash = strrchr(base, '/');
    if (!slash) return 126;
    *slash = 0;
    char *name = strrchr(argv[0], '/');
    name = name ? name+1 : argv[0];
    if (!strcmp(name, "linux") || !strcmp(name, "libsxlinux.so")) name = "bash";
    int bash = !strcmp(name,"bash") || !strcmp(name,"sh");
    int make = !strcmp(name,"make");
    join(loader, base, "libsxd_ld.so");
    join(program, base, bash ? "libsxd_bash.so" : make ? "libsxd_make.so" : "libsxd_busybox.so");
    join(libs, root, "lib");
    join(shell, root, "bin/bash");
    join(terminfo, root, "share/terminfo");
    const char *old = getenv("PATH");
    int len = snprintf(path, sizeof(path), "%s/bin:%s", root, old ? old : "/system/bin");
    if (len < 0 || len >= sizeof(path)) return 126;
    if (!old || strncmp(path, old, strlen(root)+5)) setenv("PATH", path, 1);
    setenv("SHELL", shell, 1);
    setenv("TERMINFO", terminfo, 1);
    char home[PATH_MAX];
    join(home,root,"home");
    setenv("HOME",home,1);
    setenv("PS1", "debian \\w $ ", 1);
    setenv("LANG", "C.UTF-8", 1);
    unsetenv("LD_LIBRARY_PATH");
    unsetenv("LD_PRELOAD");
    unsetenv("LD_AUDIT");
    // Debian make defaults to /bin/sh, which is absent on Android.
    char make_shell[PATH_MAX+7];
    snprintf(make_shell, sizeof(make_shell), "SHELL=%s", shell);
    char **args = calloc(argc + 10, sizeof(char *));
    if (!args) return 126;
    int i=0;
    args[i++]=loader;
    args[i++]="--library-path"; args[i++]=libs;
    args[i++]="--argv0"; args[i++]=name;
    args[i++]=program;
    if (make) args[i++]=make_shell;
    for (int j=1; j<argc; j++) args[i++]=argv[j];
    execv(loader,args);
    perror("Debian runtime");
    return 126;
}
