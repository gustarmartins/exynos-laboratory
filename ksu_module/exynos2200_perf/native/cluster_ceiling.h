/* Holds an ACME max vote for one clock selection. The kernel drops it on last close; inotify
 * retires the holder when the selection changes. */
#include <stdint.h>
#include <sys/inotify.h>
#include <sys/prctl.h>

static int ceiling_owned(int dir, const char *key, const char *token)
{
    char data[65536];
    if (text_at(dir, "managed.v1", data, sizeof(data))) return 0;
    char *save = NULL;
    for (char *line = strtok_r(data, "\n", &save); line; line = strtok_r(NULL, "\n", &save)) {
        char *eq = strchr(line, '=');
        if (!eq) continue;
        *eq = 0;
        if (!strcmp(line, key)) return !strcmp(eq + 1, token);
    }
    return 0;
}

static void ceiling_wait(int dir, int events, const char *key, const char *token)
{
    char buf[4096] __attribute__((aligned(__alignof__(struct inotify_event))));
    while (ceiling_owned(dir, key, token)) {
        int changed = 0;
        while (!changed) {
            ssize_t n = read(events, buf, sizeof(buf));
            if (n < 0 && errno == EINTR) continue;
            if (n <= 0) return;
            for (ssize_t pos = 0; pos < n;) {
                struct inotify_event *e = (struct inotify_event *)(buf + pos);
                if ((e->mask & (IN_IGNORED | IN_DELETE_SELF | IN_MOVE_SELF)) ||
                    (e->len && !strcmp(e->name, ".release-cluster-ceilings"))) return;
                if ((e->mask & IN_Q_OVERFLOW) || (e->len && !strcmp(e->name, "managed.v1"))) changed = 1;
                pos += (ssize_t)(sizeof(*e) + e->len);
            }
        }
    }
}

static int hold_cluster_ceiling(const char *state, const char *policy, const char *value, const char *token)
{
    const char *device = NULL;
    if (!strcmp(policy, "policy0")) device = "/dev/cluster0_freq_max";
    if (!strcmp(policy, "policy4")) device = "/dev/cluster1_freq_max";
    if (!strcmp(policy, "policy7")) device = "/dev/cluster2_freq_max";
    char *end;
    long khz = strtol(value, &end, 10);
    if (!device || !*value || *end || khz < 1 || khz > INT32_MAX || !*token || strlen(token) > 128) return 2;
    char key[40];
    snprintf(key, sizeof(key), "CPU_%s_CAP_OWNER", policy);
    int dir = open(state, O_RDONLY | O_DIRECTORY | O_CLOEXEC | O_NOFOLLOW);
    int events = inotify_init1(IN_CLOEXEC);
    if (dir < 0 || events < 0 || inotify_add_watch(events, state,
            IN_MOVED_TO | IN_CLOSE_WRITE | IN_DELETE | IN_DELETE_SELF | IN_MOVE_SELF) < 0 ||
            !ceiling_owned(dir, key, token)) return 1;
    int vote = open(device, O_WRONLY | O_CLOEXEC | O_NOFOLLOW);
    struct stat st;
    int32_t cap = (int32_t)khz;
    if (vote < 0 || fstat(vote, &st) || !S_ISCHR(st.st_mode) || write(vote, &cap, sizeof(cap)) != sizeof(cap)) return 1;
    pid_t child = fork();
    if (child < 0) return 1;
    if (child > 0) return 0;

    if (setsid() < 0) _exit(1);
    prctl(PR_SET_NAME, "exynos-cap", 0, 0, 0);
    int nullfd = open("/dev/null", O_RDWR);
    if (nullfd < 0) _exit(1);
    for (int fd = 0; fd <= 2; ++fd) if (dup2(nullfd, fd) < 0) _exit(1);
    DIR *opened = opendir("/proc/self/fd");
    if (!opened) _exit(1);
    struct dirent *entry;
    while ((entry = readdir(opened))) {
        int fd = atoi(entry->d_name);
        if (fd > 2 && fd != dirfd(opened) && fd != dir && fd != events && fd != vote) close(fd);
    }
    closedir(opened);
    int cg = open("/sys/fs/cgroup/cgroup.procs", O_WRONLY | O_CLOEXEC);
    if (cg >= 0) { dprintf(cg, "%d\n", getpid()); close(cg); }
    ceiling_wait(dir, events, key, token);
    _exit(0);
}
