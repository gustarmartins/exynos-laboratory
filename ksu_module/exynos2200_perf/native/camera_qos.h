// liblog's reader ABI (log/log_read.h). Some temporary-root boots have no working logcat.
// logd filters by PID; only this provider's QoS tag is exposed.
#include <dlfcn.h>
#include <stdint.h>
#include <time.h>

struct camera_log_time { uint32_t sec, nsec; };
struct camera_log_header {
    uint16_t len, header;
    int32_t pid;
    uint32_t tid, sec, nsec, buffer, uid;
};

static int camera_qos_record(const unsigned char *bytes, size_t count, int pid, uint32_t since)
{
    static const char tag[] = "WNC]QosController";
    struct camera_log_header h;
    if (count < sizeof(h)) return -1;
    memcpy(&h, bytes, sizeof(h));
    if (h.header < sizeof(h) || h.header > count || h.len != count - h.header ||
        h.nsec >= 1000000000u) return -1;
    if (h.pid != pid || h.sec < since || (h.buffer != 0 && h.buffer != 3) ||
        h.len <= 1 + sizeof(tag)) return 0;
    const unsigned char *payload = bytes + h.header;
    if (memcmp(payload + 1, tag, sizeof(tag))) return 0;
    const char *msg = (const char *)payload + 1 + sizeof(tag);
    size_t length = h.len - 1 - sizeof(tag);
    if (msg[length - 1] == 0) --length;
    if (length > 1024 || memchr(msg, 0, length)) return -1;
    while (length && (msg[length - 1] == '\n' || msg[length - 1] == '\r')) --length;
    if (memchr(msg, '\n', length) || memchr(msg, '\r', length)) return -1;
    return printf("%u.%03u %s %.*s\n", h.sec, h.nsec / 1000000u, tag, (int)length, msg);
}

static int camera_qos(const char *process, const char *start)
{
    char *end;
    long pid = strtol(process, &end, 10);
    if (*end || pid <= 1 || pid > INT_MAX) return 2;
    long since = strtol(start, &end, 10);
    time_t now = time(NULL);
    if (*end || since < 1 || since > now || now - since > 20) return 2;

    void *lib = dlopen("liblog.so", RTLD_NOW | RTLD_LOCAL);
    if (!lib) return 1;
    void *(*allocate)(int, struct camera_log_time, pid_t) = dlsym(lib, "android_logger_list_alloc_time");
    void *(*open_log)(void *, int) = dlsym(lib, "android_logger_open");
    int (*next)(void *, void *) = dlsym(lib, "android_logger_list_read");
    void (*release)(void *) = dlsym(lib, "android_logger_list_free");
    int result = 1;
    if (!allocate || !open_log || !next || !release) goto done;
    void *list = allocate(0x800 /* ANDROID_LOG_NONBLOCK */,
            (struct camera_log_time){(uint32_t)since, 0}, (pid_t)pid);
    if (!list) goto done;
    if (open_log(list, 0 /* main */) && open_log(list, 3 /* system */)) {
        _Alignas(8) unsigned char record[8192];
        size_t total = 0;
        for (int i = 0; i < 16384; i++) {
            int size = next(list, record);
            if (size == -EAGAIN || !size) { result = 0; break; }
            if (size < 0 || (size_t)size > sizeof(record)) break;
            int written = camera_qos_record(record, (size_t)size, (int)pid, (uint32_t)since);
            if (written < 0 || (total += (size_t)written) > 64000) break;
        }
    }
    release(list);
done:
    dlclose(lib);
    return result;
}
