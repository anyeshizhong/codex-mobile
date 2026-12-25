// Bound non-interactive jobs. stdin belongs to the parent as a cancellation pipe.
#include <errno.h>
#include <fcntl.h>
#include <poll.h>
#include <signal.h>
#include <stdio.h>
#include <sys/resource.h>
#include <sys/wait.h>
#include <unistd.h>

int main(int argc, char **argv) {
    if (argc < 2) return 125;
    pid_t pid = fork();
    if (pid < 0) return 125;
    if (!pid) {
        if (setpgid(0, 0) < 0) _exit(125);
        int fd = open("/dev/null", O_RDONLY);
        if (fd < 0 || dup2(fd, 0) < 0) _exit(125);
        if (fd) close(fd);
        struct rlimit cpu = {18, 19}, size = {32*1024*1024, 32*1024*1024};
        setrlimit(RLIMIT_CPU, &cpu);
        setrlimit(RLIMIT_FSIZE, &size);
        execv(argv[1], argv + 1);
        perror("execv");
        _exit(126);
    }
    setpgid(pid, pid);
    struct pollfd fd = {0, POLLIN, 0};
    int status = 0;
    for (int n = 0; n < 400; ++n) {
        pid_t r = waitpid(pid, &status, WNOHANG);
        if (r == pid) {
            kill(-pid, SIGKILL);
            return WIFEXITED(status) ? WEXITSTATUS(status) : 128 + WTERMSIG(status);
        }
        if (r < 0 && errno != EINTR) return 125;
        if (poll(&fd, 1, 50) > 0) break;
    }
    kill(-pid, SIGKILL);
    kill(pid, SIGKILL);
    waitpid(pid, NULL, 0);
    fputs("Suixing: time limit or cancellation\n", stderr);
    return 124;
}
