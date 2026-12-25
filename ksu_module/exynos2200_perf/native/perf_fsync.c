#define _GNU_SOURCE
#include <errno.h>
#include <dirent.h>
#include <fcntl.h>
#include <limits.h>
#include <stdlib.h>
#include <stdio.h>
#include <string.h>
#include <sys/syscall.h>
#include <sys/stat.h>
#include <sys/vfs.h>
#include <unistd.h>

enum { LOCK_BUSY = 75 };
static const unsigned long F2FS_MAGIC = 0xF2F52010UL;

static int text_at(int dir, const char *name, char *text, size_t size)
{
    int fd = openat(dir, name, O_RDONLY | O_CLOEXEC | O_NOFOLLOW | O_NONBLOCK);
    if (fd < 0) return -1;
    struct stat st;
    if (fstat(fd, &st) || !S_ISREG(st.st_mode)) {
        close(fd); errno = EINVAL; return -1;
    }
    ssize_t count;
    do { count = read(fd, text, size); } while (count < 0 && errno == EINTR);
    int error = errno;
    close(fd);
    if (count < 0) { errno = error; return -1; }
    if ((size_t)count >= size || memchr(text, '\0', (size_t)count)) { errno = EINVAL; return -1; }
    text[count] = '\0';
    return 0;
}

static int uuid_valid(const char *value)
{
    if (strlen(value) != 36) return 0;
    for (int i = 0; i < 36; ++i) {
        if (i == 8 || i == 13 || i == 18 || i == 23) {
            if (value[i] != '-') return 0;
        } else if (!((value[i] >= '0' && value[i] <= '9') || (value[i] >= 'a' && value[i] <= 'f'))) return 0;
    }
    return 1;
}

static int uuid_read(const char *path, char value[38])
{
    if (text_at(AT_FDCWD, path, value, 38)) return -1;
    if (strlen(value) != 37 || value[36] != '\n') return -1;
    value[36] = '\0';
    return uuid_valid(value) ? 0 : -1;
}

static int process_birth(long pid, unsigned long long *birth)
{
    char path[64], text[4096], *end, *next;
    snprintf(path, sizeof(path), "/proc/%ld/stat", pid);
    if (text_at(AT_FDCWD, path, text, sizeof(text))) return errno == ENOENT || errno == ESRCH ? 0 : -1;
    if (strtol(text, &end, 10) != pid || strncmp(end, " (", 2)) return -1;
    end = strrchr(text, ')');
    if (!end || end[1] != ' ' || !end[2] || end[3] != ' ') return -1;
    if (end[2] == 'Z' || end[2] == 'X') return 0;
    next = end + 4;
    for (int field = 4; field < 22; ++field) {
        next = strchr(next, ' ');
        if (!next) return -1;
        ++next;
    }
    errno = 0;
    *birth = strtoull(next, &end, 10);
    return !errno && end != next && *end == ' ' && *birth > 0 ? 1 : -1;
}

static int lock_entries(int dir, int modern)
{
    DIR *entries = fdopendir(dup(dir));
    if (!entries) return 0;
    struct dirent *item;
    int valid = 1;
    errno = 0;
    while ((item = readdir(entries))) {
        if (!strcmp(item->d_name, ".") || !strcmp(item->d_name, "..") || !strcmp(item->d_name, "pid")) continue;
        if (modern && !strcmp(item->d_name, "owner.v2")) continue;
        valid = 0; break;
    }
    if (errno) valid = 0;
    closedir(entries);
    return valid;
}

// A lock is renamed into place only after both files are written. After a forced reset F2FS can
// bring a file back with its size but no data, so empty or zeroed content means an earlier boot.
static int blank_at(int dir, const char *name)
{
    char data[256];
    int fd = openat(dir, name, O_RDONLY | O_CLOEXEC | O_NOFOLLOW | O_NONBLOCK);
    if (fd < 0) return 0;
    struct stat st;
    ssize_t count = -1;
    if (!fstat(fd, &st) && S_ISREG(st.st_mode))
        do { count = read(fd, data, sizeof(data)); } while (count < 0 && errno == EINTR);
    close(fd);
    if (count < 0 || (size_t)count >= sizeof(data)) return 0;
    for (ssize_t i = 0; i < count; ++i) if (data[i]) return 0;
    return 1;
}

static int write_at(int dir, const char *name, const char *text)
{
    int fd = openat(dir, name, O_WRONLY | O_CREAT | O_EXCL | O_NOFOLLOW | O_CLOEXEC, 0600);
    if (fd < 0) return -1;
    size_t size = strlen(text), done = 0;
    while (done < size) {
        ssize_t count = write(fd, text + done, size - done);
        if (count < 0 && errno == EINTR) continue;
        if (count <= 0) { close(fd); return -1; }
        done += (size_t)count;
    }
    close(fd);
    return 0;
}

static int controller_lock(int argc, char **argv)
{
    int abandoning = argc == 6 && !strcmp(argv[2], "abandon");
    int releasing = abandoning || (argc == 6 && !strcmp(argv[2], "release"));
    if (!(releasing || ((argc == 5 || argc == 6) && !strcmp(argv[2], "acquire")))) return 2;
    char *end;
    long pid = strtol(argv[4], &end, 10);
    if (*end || pid <= 0 || pid > INT_MAX || argv[3][0] != '/' ||
        (argc == 6 && !uuid_valid(argv[5]))) return 2;
    char boot[38]; unsigned long long birth;
    if (uuid_read("/proc/sys/kernel/random/boot_id", boot) || process_birth(pid, &birth) != 1) return 1;
    int state = open(argv[3], O_RDONLY | O_DIRECTORY | O_NOFOLLOW | O_CLOEXEC);
    if (state < 0) return 1;
    int admission = openat(state, ".lock-admission", O_RDWR | O_CREAT | O_NOFOLLOW | O_CLOEXEC | O_NONBLOCK, 0600);
    struct stat st;
    struct flock guard = {.l_type = F_WRLCK, .l_whence = SEEK_SET};
    int result = 1, dir = -1;
    if (admission < 0 || fstat(admission, &st) || !S_ISREG(st.st_mode) || st.st_nlink != 1) goto done;
    for (int tries = 0; fcntl(admission, F_SETLK, &guard); ++tries) {
        if (errno != EAGAIN && errno != EACCES) goto done;
        if (!releasing || tries >= 50) { result = LOCK_BUSY; goto done; }
        usleep(2000);
    }
    dir = openat(state, ".lock", O_RDONLY | O_DIRECTORY | O_NOFOLLOW | O_CLOEXEC);
    if (dir >= 0) {
        char document[256], stored_boot[38], token[38], canonical[256], owner_text[32];
        unsigned long long stored_birth = 0, live_birth = 0;
        long owner = 0;
        int lost = blank_at(dir, "owner.v2");
        int modern = lost || text_at(dir, "owner.v2", document, sizeof(document)) == 0;
        if (!modern && errno != ENOENT) goto done;
        // Files are flushed one by one, so the pid can be lost while its owner survives.
        int pid_lost = modern && blank_at(dir, "pid");
        if (!pid_lost) {
            if (text_at(dir, "pid", owner_text, sizeof(owner_text))) goto done;
            owner = strtol(owner_text, &end, 10);
            if (owner <= 0 || owner > INT_MAX || strcmp(end, "\n")) goto done;
        }
        if (!lock_entries(dir, modern)) goto done;
        if (lost) {
            if (releasing) { if (abandoning) result = 0; goto done; }
        } else if (modern) {
            long documented_pid;
            if (sscanf(document, "schema=2\nboot=%36[0-9a-f-]\npid=%ld\nbirth=%llu\ntoken=%36[0-9a-f-]\n",
                       stored_boot, &documented_pid, &stored_birth, token) != 4 ||
                !uuid_valid(stored_boot) || !uuid_valid(token) || !stored_birth) goto done;
            if (pid_lost && strcmp(stored_boot, boot)) owner = documented_pid;
            if (documented_pid != owner) goto done;
            snprintf(canonical, sizeof(canonical), "schema=2\nboot=%s\npid=%ld\nbirth=%llu\ntoken=%s\n",
                     stored_boot, owner, stored_birth, token);
            if (strcmp(document, canonical)) goto done;
            if (releasing) {
                if (owner != pid || stored_birth != birth || strcmp(stored_boot, boot) || strcmp(token, argv[5])) {
                    if (abandoning) result = 0;
                    goto done;
                }
            } else if (!strcmp(stored_boot, boot)) {
                int alive = process_birth(owner, &live_birth);
                if (alive < 0) goto done;
                if (alive && stored_birth == live_birth) { result = LOCK_BUSY; goto done; }
            }
        } else {
            if (releasing) { if (abandoning) result = 0; goto done; }
            int alive = process_birth(owner, &live_birth);
            if (alive < 0) goto done;
            if (alive) { result = LOCK_BUSY; goto done; }
        }
        char retired_token[38], retired[64];
        if (uuid_read("/proc/sys/kernel/random/uuid", retired_token)) goto done;
        snprintf(retired, sizeof(retired), ".lock-retired-%s", retired_token);
        if (syscall(SYS_renameat2, state, ".lock", state, retired, 1)) goto done;
        if (modern && unlinkat(dir, "owner.v2", 0)) goto done;
        if (unlinkat(dir, "pid", 0)) goto done;
        close(dir); dir = -1;
        if (unlinkat(state, retired, AT_REMOVEDIR)) goto done;
    } else if (errno != ENOENT || releasing) {
        if (errno == ENOENT && abandoning) result = 0;
        goto done;
    }
    if (releasing) { result = 0; goto done; }
    char token[38], stage[64], document[256], owner_text[32];
    if (argc == 6) snprintf(token, sizeof(token), "%s", argv[5]);
    else if (uuid_read("/proc/sys/kernel/random/uuid", token)) goto done;
    snprintf(stage, sizeof(stage), ".lock-claim-%s", token);
    if (mkdirat(state, stage, 0700)) goto done;
    dir = openat(state, stage, O_RDONLY | O_DIRECTORY | O_NOFOLLOW | O_CLOEXEC);
    if (dir < 0) goto done;
    snprintf(document, sizeof(document), "schema=2\nboot=%s\npid=%ld\nbirth=%llu\ntoken=%s\n", boot, pid, birth, token);
    snprintf(owner_text, sizeof(owner_text), "%ld\n", pid);
    if (!write_at(dir, "owner.v2", document) && !write_at(dir, "pid", owner_text)) {
        if (!syscall(SYS_renameat2, state, stage, state, ".lock", 1 /* RENAME_NOREPLACE */)) {
            puts(token);
            result = 0;
            goto done;
        }
        if (errno == EEXIST || errno == ENOTEMPTY) result = LOCK_BUSY;
    }
    (void)unlinkat(dir, "owner.v2", 0);
    (void)unlinkat(dir, "pid", 0);
    (void)unlinkat(state, stage, AT_REMOVEDIR);
done:
    if (dir >= 0) close(dir);
    if (admission >= 0) close(admission);
    close(state);
    if (result == LOCK_BUSY) fputs("controller is busy\n", stderr);
    else if (result) fputs("Controller lock identity or publication failed.\n", stderr);
    return result;
}

#include "cluster_ceiling.h"
#include "camera_qos.h"

int main(int argc, char **argv)
{
    if (argc == 4 && !strcmp(argv[1], "--camera-qos")) return camera_qos(argv[2], argv[3]);
    // Swap the whole runtime in one step. The old tree stays in the work directory for rollback.
    if (argc == 2 && !strcmp(argv[1], "--exchange-system")) {
        if (syscall(SYS_renameat2, AT_FDCWD, "system", AT_FDCWD,
                    "/data/adb/modules/exynos2200_perf/system", 2 /* RENAME_EXCHANGE */)) {
            perror("Module exchange failed");
            return 1;
        }
        return 0;
    }
    if (argc == 6 && !strcmp(argv[1], "--hold-cluster-ceiling"))
        return hold_cluster_ceiling(argv[2], argv[3], argv[4], argv[5]);
    if (argc > 1 && strcmp(argv[1], "--controller-lock") == 0) return controller_lock(argc, argv);
    if (argc == 2 && strcmp(argv[1], "--version") == 0) {
        puts("exynos2200-perf-fsync/1");
        return 0;
    }
    if (argc < 2 || argc > 33) {
        fputs("Expected 1 to 32 file or directory paths.\n", stderr);
        return 2;
    }
    for (int i = 1; i < argc; ++i) {
        int fd = open(argv[i], O_RDONLY | O_CLOEXEC | O_NOFOLLOW | O_NONBLOCK);
        if (fd < 0) {
            fprintf(stderr, "Open failed: %s\n", strerror(errno));
            return 1;
        }
        struct stat st;
        if (fstat(fd, &st) != 0 || (!S_ISREG(st.st_mode) && !S_ISDIR(st.st_mode))) {
            close(fd);
            fputs("Only regular files and directories can be synchronized.\n", stderr);
            return 1;
        }
        // On Samsung's F2FS (checkpoint_merge), fsync on a directory forces a 500-1500 ms checkpoint.
        // fsync on the file already persists the entry through roll-forward.
        if (S_ISDIR(st.st_mode)) {
            struct statfs sfs;
            if (fstatfs(fd, &sfs) == 0 && (unsigned long)sfs.f_type == F2FS_MAGIC) {
                close(fd);
                continue;
            }
        }
        int result;
        do { result = fsync(fd); } while (result != 0 && errno == EINTR);
        int saved_errno = errno;
        close(fd);
        if (result != 0) {
            fprintf(stderr, "File sync failed: %s\n", strerror(saved_errno));
            return 1;
        }
    }
    return 0;
}
