/* Native kernel power-supply & Exynos PMIC power-meter probe.
 *
 * Design:
 *   - Retained O_RDONLY|O_CLOEXEC|O_NOFOLLOW descriptors with pread(..., 0)
 *     so persistent --stream polling avoids repeated kernfs pathname walks.
 *   - Strict finite parsing and range validation; unavailable sensors stay
 *     absent instead of fabricating zeroes.
 *   - Full avminfo battery-line wattage & charging-speed parity across Samsung
 *     (Exynos & Snapdragon) and mainline/Qualcomm power_supply kernels.
 *   - Direct S2MPS25/S2MPS26 hardware PMIC rail reads with register-ID
 *     deduplication and transient-spike bounds on Exynos 2200.
 */
#ifndef EXYNOS2200_POWER_PROBE_H
#define EXYNOS2200_POWER_PROBE_H

#ifndef _GNU_SOURCE
#define _GNU_SOURCE
#endif

#include <ctype.h>
#include <dirent.h>
#include <errno.h>
#include <fcntl.h>
#include <limits.h>
#include <stdbool.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/ioctl.h>
#include <sys/stat.h>
#include <time.h>
#include <unistd.h>
#if defined(__linux__) && defined(__has_include)
#if __has_include(<drm/drm.h>) && __has_include(<drm/drm_mode.h>)
#include <drm/drm.h>
#include <drm/drm_mode.h>
#define PP_HAS_DRM_UAPI 1
#endif
#endif

enum {
    PP_READ_OK = 0,
    PP_READ_MISSING = 1,
    PP_READ_UNKNOWN = -1,
    PP_READ_RETIRE = -2,
};

/* Worker-local retained sysfs descriptor. */
struct pp_sysfs_reader {
    pid_t owner;
    int fd;
    bool attempted;
    bool missing;
    bool failed;
};

static inline void pp_sysfs_init(struct pp_sysfs_reader *r) {
    *r = (struct pp_sysfs_reader){.owner = 0, .fd = -1};
}

static inline void pp_sysfs_reset(struct pp_sysfs_reader *r) {
    if (r->owner == getpid() && r->fd >= 0) close(r->fd);
    pp_sysfs_init(r);
}

static inline int pp_sysfs_read_path(struct pp_sysfs_reader *r, const char *path,
                                     char *out, size_t cap) {
    if (!r || !path || !*path || !out || cap < 2) return PP_READ_UNKNOWN;
    if (r->owner && r->owner != getpid()) return PP_READ_RETIRE;
    r->owner = getpid();
    if (r->missing) return PP_READ_MISSING;
    if (r->failed) return PP_READ_RETIRE;
    if (!r->attempted) {
        r->attempted = true;
        r->fd = open(path, O_RDONLY | O_CLOEXEC | O_NOFOLLOW | O_NONBLOCK);
        if (r->fd < 0) {
            if (errno == ENOENT || errno == ENOTDIR || errno == EACCES || errno == EPERM) {
                r->missing = true;
                return PP_READ_MISSING;
            }
            r->failed = true;
            return PP_READ_RETIRE;
        }
        struct stat st;
        if (fstat(r->fd, &st) || !S_ISREG(st.st_mode)) {
            close(r->fd);
            r->fd = -1;
            r->failed = true;
            return PP_READ_RETIRE;
        }
    }
    ssize_t n;
    do {
        n = pread(r->fd, out, cap - 1, 0);
    } while (n < 0 && errno == EINTR);
    if (n < 0 && (errno == EAGAIN || errno == EWOULDBLOCK || errno == ENODATA ||
                  errno == EINVAL || errno == ENODEV)) return PP_READ_UNKNOWN;
    if (n < 0) {
        r->failed = true;
        return PP_READ_RETIRE;
    }
    if (n == 0) {
        out[0] = '\0';
        return PP_READ_UNKNOWN;
    }
    if ((size_t)n >= cap - 1 || memchr(out, '\0', (size_t)n)) {
        r->failed = true;
        return PP_READ_RETIRE;
    }
    out[n] = '\0';
    return PP_READ_OK;
}

/* Re-open on transient failure once, for single-shot or recovery across sysfs rebind. */
static inline int pp_sysfs_read_resilient(struct pp_sysfs_reader *r, const char *path,
                                          char *out, size_t cap) {
    int rc = pp_sysfs_read_path(r, path, out, cap);
    if (rc == PP_READ_RETIRE) {
        pp_sysfs_reset(r);
        rc = pp_sysfs_read_path(r, path, out, cap);
    }
    return rc;
}

static inline void pp_trim(char *s) {
    size_t len = strlen(s);
    while (len > 0 && (s[len - 1] == '\n' || s[len - 1] == '\r' ||
                       s[len - 1] == ' ' || s[len - 1] == '\t')) {
        s[--len] = '\0';
    }
    char *start = s;
    while (*start == ' ' || *start == '\t') start++;
    if (start != s) memmove(s, start, strlen(start) + 1);
}

static inline bool pp_parse_i64(const char *text, int64_t *out) {
    if (!text) return false;
    while (*text == ' ' || *text == '\t') text++;
    const char *p = text;
    if (*p == '-') p++;
    if (*p < '0' || *p > '9') return false;
    size_t digits = 0;
    while (p[digits] >= '0' && p[digits] <= '9') digits++;
    if (digits == 0 || digits > 15) return false;
    const char *tail = p + digits;
    while (*tail == ' ' || *tail == '\t' || *tail == '\r' || *tail == '\n') tail++;
    if (*tail != '\0') return false;
    errno = 0;
    char *end = NULL;
    long long v = strtoll(text, &end, 10);
    if (errno || end == text) return false;
    *out = (int64_t)v;
    return true;
}

static inline bool pp_uuid_read(const char *proc_root, char out[40]) {
    char path[PATH_MAX];
    if (snprintf(path, sizeof(path), "%s/sys/kernel/random/boot_id", proc_root) >= (int)sizeof(path))
        return false;
    int fd = open(path, O_RDONLY | O_CLOEXEC | O_NOFOLLOW);
    if (fd < 0) return false;
    ssize_t n;
    do { n = read(fd, out, 39); } while (n < 0 && errno == EINTR);
    close(fd);
    if (n < 36 || n >= 39) return false;
    out[n] = '\0';
    pp_trim(out);
    if (strlen(out) != 36) return false;
    for (int i = 0; i < 36; i++) {
        char c = out[i];
        if (i == 8 || i == 13 || i == 18 || i == 23) {
            if (c != '-') return false;
        } else if (!((c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F'))) {
            return false;
        }
    }
    return true;
}

static inline uint64_t pp_monotonic_us(void) {
    struct timespec ts;
    if (clock_gettime(CLOCK_MONOTONIC, &ts)) return 0;
    return (uint64_t)ts.tv_sec * 1000000ULL + (uint64_t)ts.tv_nsec / 1000ULL;
}

enum pp_batt_field {
    PP_B_STATUS = 0,
    PP_B_CAPACITY,
    PP_B_TEMP,
    PP_B_BATT_TEMP,
    PP_B_VOLTAGE_NOW,
    PP_B_VOLTAGE_AVG,
    PP_B_CURRENT_NOW,
    PP_B_CURRENT_AVG,
    PP_B_CURRENT_UA_NOW,
    PP_B_CURRENT_UA_AVG,
    PP_B_CHARGE_TYPE,
    PP_B_ONLINE,
    PP_B_HV_CHARGER_STATUS,
    PP_B_CHARGING_SOURCE,
    PP_B_DIRECT_CHARGING_STATUS,
    PP_B_HV_WIRELESS_STATUS,
    PP_B_WC_STATUS,
    PP_B_SIOP_LEVEL,
    PP_B_TIME_TO_FULL_NOW,
    PP_B_CURRENT_MAX,
    PP_B_VOLTAGE_MAX,
    PP_B_COUNT
};

static const char *const PP_BATT_FILES[PP_B_COUNT] = {
    "status",
    "capacity",
    "temp",
    "batt_temp",
    "voltage_now",
    "voltage_avg",
    "current_now",
    "current_avg",
    "batt_current_ua_now",
    "batt_current_ua_avg",
    "charge_type",
    "online",
    "hv_charger_status",
    "batt_charging_source",
    "direct_charging_status",
    "batt_hv_wireless_status",
    "wc_status",
    "siop_level",
    "time_to_full_now",
    "current_max",
    "voltage_max",
};

enum pp_usb_field {
    PP_U_ONLINE = 0,
    PP_U_TYPE,
    PP_U_REAL_TYPE,
    PP_U_USB_TYPE,
    PP_U_VOLTAGE_NOW,
    PP_U_INPUT_CURRENT_NOW,
    PP_U_CURRENT_NOW,
    PP_U_VOLTAGE_MAX,
    PP_U_CURRENT_MAX,
    PP_U_COUNT
};

static const char *const PP_USB_FILES[PP_U_COUNT] = {
    "online",
    "type",
    "real_type",
    "usb_type",
    "voltage_now",
    "input_current_now",
    "current_now",
    "voltage_max",
    "current_max",
};

enum {
    PP_RAIL_MAX_UW = 20000000LL, /* 20 W per single rail ACPM glitch ceiling */
    PP_BATT_MAX_UW = 250000000LL, /* 250 W absolute battery power sanity bound */
};

enum {
    PP_SEC_BATTERY       = 1u << 0, /* 0x01 */
    PP_SEC_PMIC          = 1u << 1, /* 0x02 */
    PP_SEC_CLK           = 1u << 2, /* 0x04 */
    PP_SEC_GPU           = 1u << 3, /* 0x08 */
    PP_SEC_TEMP          = 1u << 4, /* 0x10 */
    PP_SEC_CPU           = 1u << 5, /* 0x20 */
    PP_SEC_DISPLAY       = 1u << 6, /* 0x40 */
    PP_SEC_POWER_DEFAULT = PP_SEC_BATTERY | PP_SEC_PMIC,
    PP_SEC_ALL           = PP_SEC_BATTERY | PP_SEC_PMIC | PP_SEC_CLK |
                           PP_SEC_GPU | PP_SEC_TEMP | PP_SEC_CPU | PP_SEC_DISPLAY,
};

enum {
    PP_MAX_POLICIES      = 8,
    PP_MAX_THERMAL_ZONES = 64,
    PP_MAX_CORES         = 16,
    PP_NODE_PATH_MAX     = 512,
};

enum pp_thermal_kind {
    PP_THERM_NONE = 0,
    PP_THERM_CPU,
    PP_THERM_GPU,
    PP_THERM_BATTERY,
    PP_THERM_SKIN,
};

struct pp_roots {
    const char *ps_root;      /* /sys/class/power_supply */
    const char *pmic_root;    /* /sys/class/pmic */
    const char *reg_root;     /* /sys/class/regulator */
    const char *proc_root;    /* /proc */
    const char *cpu_root;     /* /sys/devices/system/cpu/cpufreq */
    const char *gpu_root;     /* NULL -> auto-probe devfreq/kgsl/sys-kernel-gpu */
    const char *thermal_root; /* /sys/class/thermal */
    const char *dri_root;     /* /dev/dri */
    const char *panel_root;   /* /sys/class/lcd/panel */
};

struct pp_cpu_tick {
    bool valid;
    uint64_t total;
    uint64_t idle;
};

struct pp_clk_slot {
    int policy_num;
    char policy[24];
    char cur_path[PP_NODE_PATH_MAX];
    struct pp_sysfs_reader reader;
};

struct pp_thermal_slot {
    int zone_num;
    enum pp_thermal_kind kind;
    char name[64];
    char temp_path[PP_NODE_PATH_MAX];
    struct pp_sysfs_reader reader;
};

struct pp_context {
    struct pp_roots roots;
    bool pmic_discovered;
    bool clk_discovered;
    bool gpu_discovered;
    bool thermal_discovered;
    bool samsung_checked;
    bool is_samsung;

    /* Battery & supply retained readers */
    struct pp_sysfs_reader batt[PP_B_COUNT];
    struct pp_sysfs_reader usb[PP_U_COUNT];
    struct pp_sysfs_reader ac_online;
    struct pp_sysfs_reader wl_online;

    /* Exynos S2MPS25 / S2MPS26 power meters */
    bool has_pm25;
    bool has_pm26;
    char pm25_power_path[PATH_MAX];
    char pm25_adc_en_path[PATH_MAX];
    char pm26_power_path[PATH_MAX];
    char pm26_adc_en_path[PATH_MAX];
    struct pp_sysfs_reader pm25_power;
    struct pp_sysfs_reader pm25_adc_en;
    struct pp_sysfs_reader pm26_power;
    struct pp_sysfs_reader pm26_adc_en;

    /* Shared Mid+Prime regulator voltage (vdd_cpucl1_big_mid_ph1) */
    bool has_bm_reg;
    char bm_reg_uv_path[PATH_MAX];
    struct pp_sysfs_reader bm_reg_uv;

    /* CPU cpufreq policies */
    int clk_count;
    struct pp_clk_slot clk_slots[PP_MAX_POLICIES];

    /* GPU devfreq / kgsl / sys-kernel-gpu */
    bool has_gpu_clk;
    bool has_gpu_clk_fallback;
    bool has_gpu_busy;
    char gpu_clk_path[PP_NODE_PATH_MAX];
    char gpu_clk_fallback_path[PP_NODE_PATH_MAX];
    char gpu_busy_path[PP_NODE_PATH_MAX];
    struct pp_sysfs_reader gpu_clk_reader;
    struct pp_sysfs_reader gpu_clk_fallback_reader;
    struct pp_sysfs_reader gpu_busy_reader;

    /* TMU thermal zones */
    int thermal_count;
    struct pp_thermal_slot thermal_slots[PP_MAX_THERMAL_ZONES];

    /* /proc/stat retained reader & previous tick counters */
    struct pp_sysfs_reader proc_stat;
    struct pp_cpu_tick prev_cpu_total;
    struct pp_cpu_tick prev_cpu_cores[PP_MAX_CORES];

    /* Display DRM KMS + panel sysfs fallback */
    bool drm_discovered;
    int drm_fd;
    struct pp_sysfs_reader panel_vrr;
};

struct pp_battery_sample {
    bool valid;
    bool is_samsung;
    bool has_level;
    int level;
    bool has_temp_deci_c;
    int temp_deci_c;
    char status[24];   /* Charging, Discharging, Not charging, Full, or empty */
    char plugged[16];  /* AC, USB, Wireless, or empty */
    char speed[24];    /* Disch, Full, Hold, SFC 2.0, Super Fast, Fast WL, Wireless, Fast, Normal, Slow, Charging */
    char power_kind[16]; /* live, input, negotiated, or empty */
    bool has_voltage_uv;
    int64_t voltage_uv;
    bool has_current_ua;
    int64_t current_ua;
    bool has_power_uw;
    int64_t power_uw;       /* signed: negative discharging, positive charging */
    bool has_input_power_uw;
    int64_t input_power_uw;
    bool has_max_power_uw;
    int64_t max_power_uw;
    bool has_siop_level;
    int siop_level;
    bool has_time_to_full_s;
    int time_to_full_s;
};

struct pp_pmic_rails {
    bool has_little;
    int64_t little_uw;
    bool has_mid_prime;
    int64_t mid_prime_uw;
    bool has_gpu;
    int64_t gpu_uw;
    bool has_mem;
    int64_t mem_uw;
    bool has_mif_sram;
    int64_t mif_sram_uw;
    bool has_soc;
    int64_t soc_uw;
    bool has_bm_voltage_uv;
    int64_t bm_voltage_uv;
};

struct pp_clk_entry {
    char policy[24];
    int cur_khz;
};

struct pp_gpu_sample {
    bool has_cur_mhz;
    int cur_mhz;
    bool has_busy;
    int busy_pct;
};

struct pp_thermal_entry {
    enum pp_thermal_kind kind;
    char name[64];
    int temp_mc;
};

struct pp_cpu_sample {
    bool present;
    int total_dpct; /* 0..1000 tenths of %, or -1 */
    int core_dpct[PP_MAX_CORES]; /* 0..1000 tenths of %, or -1 */
};

struct pp_display_sample {
    bool present;
    bool has_panel_hz;
    int panel_hz;
    bool has_active;
    bool active;
    int width;
    int height;
    char src[16];
};

struct pp_snapshot {
    char boot_id[40];
    uint64_t elapsed_us;
    struct pp_battery_sample battery;
    struct pp_pmic_rails rails;
    int clk_count;
    struct pp_clk_entry clocks[PP_MAX_POLICIES];
    struct pp_gpu_sample gpu;
    int thermal_count;
    struct pp_thermal_entry thermals[PP_MAX_THERMAL_ZONES];
    struct pp_cpu_sample cpu;
    struct pp_display_sample display;
};

static inline bool pp_parse_hex_mask(const char *text, unsigned *out_mask) {
    if (!text || !out_mask) return false;
    while (*text == ' ' || *text == '\t') text++;
    if (text[0] == '0' && (text[1] == 'x' || text[1] == 'X')) text += 2;
    if (!isxdigit((unsigned char)*text)) return false;
    errno = 0;
    char *end = NULL;
    unsigned long v = strtoul(text, &end, 16);
    if (errno || end == text) return false;
    while (*end == ' ' || *end == '\t' || *end == '\r' || *end == '\n') end++;
    if (*end != '\0') return false;
    *out_mask = (unsigned)(v & PP_SEC_ALL);
    return true;
}

static inline int pp_proc_read_prefix(struct pp_sysfs_reader *r, const char *path,
                                      char *out, size_t cap) {
    if (!r || !path || !*path || !out || cap < 2) return PP_READ_UNKNOWN;
    if (r->owner && r->owner != getpid()) return PP_READ_RETIRE;
    r->owner = getpid();
    if (r->missing) return PP_READ_MISSING;
    if (r->failed) return PP_READ_RETIRE;
    if (!r->attempted) {
        r->attempted = true;
        r->fd = open(path, O_RDONLY | O_CLOEXEC | O_NOFOLLOW | O_NONBLOCK);
        if (r->fd < 0) {
            if (errno == ENOENT || errno == ENOTDIR || errno == EACCES || errno == EPERM) {
                r->missing = true;
                return PP_READ_MISSING;
            }
            r->failed = true;
            return PP_READ_RETIRE;
        }
        struct stat st;
        if (fstat(r->fd, &st) || !S_ISREG(st.st_mode)) {
            close(r->fd);
            r->fd = -1;
            r->failed = true;
            return PP_READ_RETIRE;
        }
    }
    ssize_t n;
    do {
        n = pread(r->fd, out, cap - 1, 0);
    } while (n < 0 && errno == EINTR);
    if (n < 0 && (errno == EAGAIN || errno == EWOULDBLOCK || errno == ENODATA ||
                  errno == EINVAL || errno == ENODEV)) return PP_READ_UNKNOWN;
    if (n < 0) {
        r->failed = true;
        return PP_READ_RETIRE;
    }
    if (n == 0) {
        out[0] = '\0';
        return PP_READ_UNKNOWN;
    }
    if (memchr(out, '\0', (size_t)n)) {
        r->failed = true;
        return PP_READ_RETIRE;
    }
    out[n] = '\0';
    return PP_READ_OK;
}

static inline int pp_proc_read_prefix_resilient(struct pp_sysfs_reader *r, const char *path,
                                                char *out, size_t cap) {
    int rc = pp_proc_read_prefix(r, path, out, cap);
    if (rc == PP_READ_RETIRE) {
        pp_sysfs_reset(r);
        rc = pp_proc_read_prefix(r, path, out, cap);
    }
    return rc;
}

static inline bool pp_file_readable(const char *path) {
    if (!path || !*path) return false;
    struct stat st;
    if (stat(path, &st) != 0 || !S_ISREG(st.st_mode)) return false;
    return access(path, R_OK) == 0;
}

static inline void pp_context_init(struct pp_context *ctx, struct pp_roots roots) {
    memset(ctx, 0, sizeof(*ctx));
    ctx->roots.ps_root = roots.ps_root ? roots.ps_root : "/sys/class/power_supply";
    ctx->roots.pmic_root = roots.pmic_root ? roots.pmic_root : "/sys/class/pmic";
    ctx->roots.reg_root = roots.reg_root ? roots.reg_root : "/sys/class/regulator";
    ctx->roots.proc_root = roots.proc_root ? roots.proc_root : "/proc";
    ctx->roots.cpu_root = roots.cpu_root ? roots.cpu_root : "/sys/devices/system/cpu/cpufreq";
    ctx->roots.gpu_root = roots.gpu_root; /* NULL => auto-probe standard Android GPU nodes */
    ctx->roots.thermal_root = roots.thermal_root ? roots.thermal_root : "/sys/class/thermal";
    ctx->roots.dri_root = roots.dri_root ? roots.dri_root : "/dev/dri";
    ctx->roots.panel_root = roots.panel_root ? roots.panel_root : "/sys/class/lcd/panel";
    ctx->drm_fd = -1;
    for (int i = 0; i < PP_B_COUNT; i++) pp_sysfs_init(&ctx->batt[i]);
    for (int i = 0; i < PP_U_COUNT; i++) pp_sysfs_init(&ctx->usb[i]);
    pp_sysfs_init(&ctx->ac_online);
    pp_sysfs_init(&ctx->wl_online);
    pp_sysfs_init(&ctx->pm25_power);
    pp_sysfs_init(&ctx->pm25_adc_en);
    pp_sysfs_init(&ctx->pm26_power);
    pp_sysfs_init(&ctx->pm26_adc_en);
    pp_sysfs_init(&ctx->bm_reg_uv);
    for (int i = 0; i < PP_MAX_POLICIES; i++) pp_sysfs_init(&ctx->clk_slots[i].reader);
    pp_sysfs_init(&ctx->gpu_clk_reader);
    pp_sysfs_init(&ctx->gpu_clk_fallback_reader);
    pp_sysfs_init(&ctx->gpu_busy_reader);
    for (int i = 0; i < PP_MAX_THERMAL_ZONES; i++) pp_sysfs_init(&ctx->thermal_slots[i].reader);
    pp_sysfs_init(&ctx->proc_stat);
    pp_sysfs_init(&ctx->panel_vrr);
}

static inline void pp_context_close(struct pp_context *ctx) {
    for (int i = 0; i < PP_B_COUNT; i++) pp_sysfs_reset(&ctx->batt[i]);
    for (int i = 0; i < PP_U_COUNT; i++) pp_sysfs_reset(&ctx->usb[i]);
    pp_sysfs_reset(&ctx->ac_online);
    pp_sysfs_reset(&ctx->wl_online);
    pp_sysfs_reset(&ctx->pm25_power);
    pp_sysfs_reset(&ctx->pm25_adc_en);
    pp_sysfs_reset(&ctx->pm26_power);
    pp_sysfs_reset(&ctx->pm26_adc_en);
    pp_sysfs_reset(&ctx->bm_reg_uv);
    for (int i = 0; i < PP_MAX_POLICIES; i++) pp_sysfs_reset(&ctx->clk_slots[i].reader);
    pp_sysfs_reset(&ctx->gpu_clk_reader);
    pp_sysfs_reset(&ctx->gpu_clk_fallback_reader);
    pp_sysfs_reset(&ctx->gpu_busy_reader);
    for (int i = 0; i < PP_MAX_THERMAL_ZONES; i++) pp_sysfs_reset(&ctx->thermal_slots[i].reader);
    pp_sysfs_reset(&ctx->proc_stat);
    pp_sysfs_reset(&ctx->panel_vrr);
    if (ctx->drm_fd >= 0) {
        close(ctx->drm_fd);
        ctx->drm_fd = -1;
    }
    ctx->drm_discovered = false;
    ctx->pmic_discovered = false;
    ctx->clk_discovered = false;
    ctx->gpu_discovered = false;
    ctx->thermal_discovered = false;
    ctx->clk_count = 0;
    ctx->thermal_count = 0;
    ctx->has_gpu_clk = false;
    ctx->has_gpu_clk_fallback = false;
    ctx->has_gpu_busy = false;
    memset(&ctx->prev_cpu_total, 0, sizeof(ctx->prev_cpu_total));
    memset(ctx->prev_cpu_cores, 0, sizeof(ctx->prev_cpu_cores));
}

static inline void pp_discover_pmic(struct pp_context *ctx) {
    if (ctx->pmic_discovered) return;
    ctx->pmic_discovered = true;

    /* Discover S2MPS25 & S2MPS26 power meters dynamically under pmic_root. */
    DIR *pdir = opendir(ctx->roots.pmic_root);
    if (pdir) {
        struct dirent *de;
        unsigned seen = 0;
        while (seen++ < 256 && (de = readdir(pdir))) {
            if (!strncmp(de->d_name, "s2mps25-powermeter", 18) && !ctx->has_pm25) {
                if (snprintf(ctx->pm25_power_path, sizeof(ctx->pm25_power_path),
                             "%s/%s/power_val_all", ctx->roots.pmic_root, de->d_name) < (int)sizeof(ctx->pm25_power_path) &&
                    snprintf(ctx->pm25_adc_en_path, sizeof(ctx->pm25_adc_en_path),
                             "%s/%s/adc_en", ctx->roots.pmic_root, de->d_name) < (int)sizeof(ctx->pm25_adc_en_path)) {
                    ctx->has_pm25 = true;
                }
            } else if (!strncmp(de->d_name, "s2mps26-powermeter", 18) && !ctx->has_pm26) {
                if (snprintf(ctx->pm26_power_path, sizeof(ctx->pm26_power_path),
                             "%s/%s/power_val_all", ctx->roots.pmic_root, de->d_name) < (int)sizeof(ctx->pm26_power_path) &&
                    snprintf(ctx->pm26_adc_en_path, sizeof(ctx->pm26_adc_en_path),
                             "%s/%s/adc_en", ctx->roots.pmic_root, de->d_name) < (int)sizeof(ctx->pm26_adc_en_path)) {
                    ctx->has_pm26 = true;
                }
            }
        }
        closedir(pdir);
    }

    /* Discover shared Mid+Prime regulator microvolts path on Exynos 2200. */
    if (ctx->has_pm25) {
        DIR *rdir = opendir(ctx->roots.reg_root);
        if (rdir) {
            struct dirent *de;
            unsigned seen = 0;
            while (seen++ < 256 && (de = readdir(rdir))) {
                if (strncmp(de->d_name, "regulator.", 10)) continue;
                char name_path[PATH_MAX], name_buf[96];
                if (snprintf(name_path, sizeof(name_path), "%s/%s/name",
                             ctx->roots.reg_root, de->d_name) >= (int)sizeof(name_path)) continue;
                struct pp_sysfs_reader tmp;
                pp_sysfs_init(&tmp);
                int rc = pp_sysfs_read_path(&tmp, name_path, name_buf, sizeof(name_buf));
                pp_sysfs_reset(&tmp);
                if (rc != PP_READ_OK) continue;
                pp_trim(name_buf);
                if (!strcmp(name_buf, "vdd_cpucl1_big_mid_ph1") ||
                    !strcmp(name_buf, "vdd_cpucl1_big_mid")) {
                    if (snprintf(ctx->bm_reg_uv_path, sizeof(ctx->bm_reg_uv_path),
                                 "%s/%s/microvolts", ctx->roots.reg_root, de->d_name) < (int)sizeof(ctx->bm_reg_uv_path)) {
                        ctx->has_bm_reg = true;
                    }
                    break;
                }
            }
            closedir(rdir);
        }
    }
}

static inline bool pp_voltage_uv(const char *raw, int64_t *out_uv) {
    int64_t v = 0;
    if (!pp_parse_i64(raw, &v) || v <= 0) return false;
    if (v >= 100000LL && v <= 30000000LL) {
        *out_uv = v;
        return true;
    }
    if (v >= 1000LL && v < 100000LL) {
        *out_uv = v * 1000LL;
        return true;
    }
    return false;
}

static inline bool pp_strcasestr_tok(const char *haystack, const char *needle) {
    if (!haystack || !*haystack || !needle || !*needle) return false;
    size_t nlen = strlen(needle);
    for (const char *p = haystack; *p; p++) {
        if (strncasecmp(p, needle, nlen) == 0) return true;
    }
    return false;
}

static inline void pp_normalize_usb_type(const char *raw, char *out, size_t cap) {
    out[0] = '\0';
    if (!raw || !*raw || cap < 2) return;
    const char *lb = strchr(raw, '[');
    const char *rb = lb ? strchr(lb + 1, ']') : NULL;
    const char *src = raw;
    size_t len = strlen(raw);
    if (lb && rb && rb > lb + 1) {
        src = lb + 1;
        len = (size_t)(rb - (lb + 1));
    }
    if (len >= cap) len = cap - 1;
    for (size_t i = 0; i < len; i++) {
        out[i] = (char)toupper((unsigned char)src[i]);
    }
    out[len] = '\0';
}

static inline bool pp_in_list(int64_t v, const int64_t *vals, size_t n) {
    for (size_t i = 0; i < n; i++) if (vals[i] == v) return true;
    return false;
}

static inline int64_t pp_mul_uv_ua_to_uw(int64_t uv, int64_t ua) {
    /* Bounds guarantee |uv| <= 3e7 and |ua| <= 5e7 -> |uv * ua| <= 1.5e15 << INT64_MAX. */
    int64_t prod = uv * ua;
    return (prod >= 0) ? ((prod + 500000LL) / 1000000LL) : ((prod - 500000LL) / 1000000LL);
}

static inline bool pp_read_batt_field(struct pp_context *ctx, enum pp_batt_field f,
                                      char *buf, size_t cap) {
    char path[PATH_MAX];
    if (snprintf(path, sizeof(path), "%s/battery/%s",
                 ctx->roots.ps_root, PP_BATT_FILES[f]) >= (int)sizeof(path)) return false;
    if (pp_sysfs_read_resilient(&ctx->batt[f], path, buf, cap) != PP_READ_OK) return false;
    pp_trim(buf);
    return buf[0] != '\0';
}

static inline bool pp_read_usb_field(struct pp_context *ctx, enum pp_usb_field f,
                                     char *buf, size_t cap) {
    char path[PATH_MAX];
    if (snprintf(path, sizeof(path), "%s/usb/%s",
                 ctx->roots.ps_root, PP_USB_FILES[f]) >= (int)sizeof(path)) return false;
    if (pp_sysfs_read_resilient(&ctx->usb[f], path, buf, cap) != PP_READ_OK) return false;
    pp_trim(buf);
    return buf[0] != '\0';
}

static inline void pp_collect_battery(struct pp_context *ctx, struct pp_battery_sample *out) {
    memset(out, 0, sizeof(*out));
    char bval[PP_B_COUNT][64];
    bool bhas[PP_B_COUNT];
    memset(bhas, 0, sizeof(bhas));

    char path[PATH_MAX];
    bool any_batt = false;

    /* Core live fields — skip redundant fallbacks once primary succeeds so
     * Samsung's I2C fuel gauge is not hit multiple times per sample. */
    static const enum pp_batt_field core_fields[] = {
        PP_B_STATUS, PP_B_CAPACITY, PP_B_ONLINE, PP_B_SIOP_LEVEL,
    };
    for (size_t i = 0; i < sizeof(core_fields) / sizeof(core_fields[0]); i++) {
        enum pp_batt_field f = core_fields[i];
        if (pp_read_batt_field(ctx, f, bval[f], sizeof(bval[f]))) {
            bhas[f] = true;
            any_batt = true;
        }
    }

    if (pp_read_batt_field(ctx, PP_B_TEMP, bval[PP_B_TEMP], sizeof(bval[PP_B_TEMP]))) {
        bhas[PP_B_TEMP] = true;
        any_batt = true;
    } else if (pp_read_batt_field(ctx, PP_B_BATT_TEMP, bval[PP_B_BATT_TEMP], sizeof(bval[PP_B_BATT_TEMP]))) {
        bhas[PP_B_BATT_TEMP] = true;
        any_batt = true;
    }

    if (pp_read_batt_field(ctx, PP_B_VOLTAGE_NOW, bval[PP_B_VOLTAGE_NOW], sizeof(bval[PP_B_VOLTAGE_NOW]))) {
        bhas[PP_B_VOLTAGE_NOW] = true;
        any_batt = true;
    } else if (pp_read_batt_field(ctx, PP_B_VOLTAGE_AVG, bval[PP_B_VOLTAGE_AVG], sizeof(bval[PP_B_VOLTAGE_AVG]))) {
        bhas[PP_B_VOLTAGE_AVG] = true;
        any_batt = true;
    }

    if (pp_read_batt_field(ctx, PP_B_CURRENT_UA_NOW, bval[PP_B_CURRENT_UA_NOW], sizeof(bval[PP_B_CURRENT_UA_NOW]))) {
        bhas[PP_B_CURRENT_UA_NOW] = true;
        any_batt = true;
    } else if (pp_read_batt_field(ctx, PP_B_CURRENT_UA_AVG, bval[PP_B_CURRENT_UA_AVG], sizeof(bval[PP_B_CURRENT_UA_AVG]))) {
        bhas[PP_B_CURRENT_UA_AVG] = true;
        any_batt = true;
    } else if (pp_read_batt_field(ctx, PP_B_CURRENT_NOW, bval[PP_B_CURRENT_NOW], sizeof(bval[PP_B_CURRENT_NOW]))) {
        bhas[PP_B_CURRENT_NOW] = true;
        any_batt = true;
    } else if (pp_read_batt_field(ctx, PP_B_CURRENT_AVG, bval[PP_B_CURRENT_AVG], sizeof(bval[PP_B_CURRENT_AVG]))) {
        bhas[PP_B_CURRENT_AVG] = true;
        any_batt = true;
    }

    /* Detect Samsung battery ABI once per context lifetime. */
    if (!ctx->samsung_checked) {
        bool sam = bhas[PP_B_CURRENT_UA_NOW] || bhas[PP_B_CURRENT_UA_AVG] ||
                   bhas[PP_B_BATT_TEMP] || bhas[PP_B_SIOP_LEVEL];
        if (!sam) {
            static const enum pp_batt_field probe_sam[] = {
                PP_B_HV_CHARGER_STATUS, PP_B_CHARGING_SOURCE,
                PP_B_DIRECT_CHARGING_STATUS, PP_B_BATT_TEMP,
            };
            for (size_t i = 0; i < sizeof(probe_sam) / sizeof(probe_sam[0]); i++) {
                enum pp_batt_field f = probe_sam[i];
                if (!bhas[f] && pp_read_batt_field(ctx, f, bval[f], sizeof(bval[f]))) {
                    bhas[f] = true;
                    any_batt = true;
                    sam = true;
                    break;
                }
            }
        }
        ctx->is_samsung = sam;
        ctx->samsung_checked = true;
    }

    if (!any_batt) return;
    out->valid = true;

    bool is_samsung = ctx->is_samsung;
    out->is_samsung = is_samsung;

    /* Status */
    if (bhas[PP_B_STATUS]) {
        const char *st = bval[PP_B_STATUS];
        if (!strcasecmp(st, "charging") || !strcmp(st, "2")) snprintf(out->status, sizeof(out->status), "Charging");
        else if (!strcasecmp(st, "discharging") || !strcmp(st, "3")) snprintf(out->status, sizeof(out->status), "Discharging");
        else if (!strcasecmp(st, "not charging") || !strcmp(st, "4")) snprintf(out->status, sizeof(out->status), "Not charging");
        else if (!strcasecmp(st, "full") || !strcmp(st, "5")) snprintf(out->status, sizeof(out->status), "Full");
    }

    /* Check external supply online flags first so unplugged discharging skips charger-only sysfs. */
    int64_t num = 0;
    char uval[PP_U_COUNT][64];
    bool uhas[PP_U_COUNT];
    memset(uhas, 0, sizeof(uhas));
    bool usb_online = false;
    if (pp_read_usb_field(ctx, PP_U_ONLINE, uval[PP_U_ONLINE], sizeof(uval[PP_U_ONLINE]))) {
        uhas[PP_U_ONLINE] = true;
        usb_online = pp_parse_i64(uval[PP_U_ONLINE], &num) && num == 1;
    }
    char tmp[64];
    bool ac_online = false;
    if (snprintf(path, sizeof(path), "%s/ac/online", ctx->roots.ps_root) < (int)sizeof(path) &&
        pp_sysfs_read_resilient(&ctx->ac_online, path, tmp, sizeof(tmp)) == PP_READ_OK) {
        pp_trim(tmp);
        ac_online = pp_parse_i64(tmp, &num) && num == 1;
    }
    bool wl_online = false;
    if (snprintf(path, sizeof(path), "%s/wireless/online", ctx->roots.ps_root) < (int)sizeof(path) &&
        pp_sysfs_read_resilient(&ctx->wl_online, path, tmp, sizeof(tmp)) == PP_READ_OK) {
        pp_trim(tmp);
        wl_online = pp_parse_i64(tmp, &num) && num == 1;
    }

    bool has_batt_online = false;
    int64_t batt_online = 0;
    if (bhas[PP_B_ONLINE] && pp_parse_i64(bval[PP_B_ONLINE], &batt_online)) {
        has_batt_online = true;
    }

    bool charger_active = strcmp(out->status, "Discharging") != 0 ||
                          usb_online || ac_online || wl_online ||
                          (has_batt_online && batt_online > 1);
    if (charger_active) {
        static const enum pp_batt_field chg_fields[] = {
            PP_B_CHARGE_TYPE, PP_B_HV_CHARGER_STATUS, PP_B_DIRECT_CHARGING_STATUS,
            PP_B_HV_WIRELESS_STATUS, PP_B_WC_STATUS, PP_B_TIME_TO_FULL_NOW,
            PP_B_CURRENT_MAX, PP_B_VOLTAGE_MAX,
        };
        for (size_t i = 0; i < sizeof(chg_fields) / sizeof(chg_fields[0]); i++) {
            enum pp_batt_field f = chg_fields[i];
            if (!bhas[f] && pp_read_batt_field(ctx, f, bval[f], sizeof(bval[f]))) {
                bhas[f] = true;
            }
        }
        if (usb_online || ac_online) {
            for (int i = 1; i < PP_U_COUNT; i++) {
                if (pp_read_usb_field(ctx, (enum pp_usb_field)i, uval[i], sizeof(uval[i]))) {
                    uhas[i] = true;
                }
            }
        }
    }

    /* Level (0..100%) */
    if (bhas[PP_B_CAPACITY] && pp_parse_i64(bval[PP_B_CAPACITY], &num) && num >= 0 && num <= 100) {
        out->has_level = true;
        out->level = (int)num;
    }

    /* Temperature (deci-C) */
    const char *raw_temp = bhas[PP_B_TEMP] ? bval[PP_B_TEMP]
                         : (bhas[PP_B_BATT_TEMP] ? bval[PP_B_BATT_TEMP] : NULL);
    if (raw_temp && pp_parse_i64(raw_temp, &num)) {
        if (num >= -500 && num <= 1200) {
            out->has_temp_deci_c = true;
            out->temp_deci_c = (int)num;
        } else if (num >= -50000 && num <= 120000) {
            out->has_temp_deci_c = true;
            out->temp_deci_c = (int)(num / 100);
        }
    }

    /* Voltage (uV) */
    if (bhas[PP_B_VOLTAGE_NOW] && pp_voltage_uv(bval[PP_B_VOLTAGE_NOW], &num)) {
        out->has_voltage_uv = true;
        out->voltage_uv = num;
    } else if (bhas[PP_B_VOLTAGE_AVG] && pp_voltage_uv(bval[PP_B_VOLTAGE_AVG], &num)) {
        out->has_voltage_uv = true;
        out->voltage_uv = num;
    }

    /* Current (uA) — exact avminfo parity:
     * prefer Samsung's explicit uA node; Samsung current_now is mA,
     * while mainline/Qualcomm power_supply ABI current_now is uA. */
    bool got_ua = false;
    if (bhas[PP_B_CURRENT_UA_NOW] && pp_parse_i64(bval[PP_B_CURRENT_UA_NOW], &num) &&
        llabs((long long)num) <= 50000000LL) {
        out->has_current_ua = true;
        out->current_ua = num;
        got_ua = true;
    } else if (bhas[PP_B_CURRENT_UA_AVG] && pp_parse_i64(bval[PP_B_CURRENT_UA_AVG], &num) &&
               llabs((long long)num) <= 50000000LL) {
        out->has_current_ua = true;
        out->current_ua = num;
        got_ua = true;
    }
    if (!got_ua) {
        const char *raw_cur = bhas[PP_B_CURRENT_NOW] ? bval[PP_B_CURRENT_NOW]
                            : (bhas[PP_B_CURRENT_AVG] ? bval[PP_B_CURRENT_AVG] : NULL);
        if (raw_cur && pp_parse_i64(raw_cur, &num) && llabs((long long)num) <= 50000000LL) {
            out->has_current_ua = true;
            if (is_samsung && llabs((long long)num) <= 25000LL) {
                out->current_ua = num * 1000LL;
            } else {
                out->current_ua = num;
            }
        }
    }

    if (!wl_online && bhas[PP_B_WC_STATUS] && pp_parse_i64(bval[PP_B_WC_STATUS], &num) && num > 0) {
        wl_online = true;
    }

    char usb_type_str[64];
    const char *raw_utype = uhas[PP_U_REAL_TYPE] ? uval[PP_U_REAL_TYPE]
                          : (uhas[PP_U_USB_TYPE] ? uval[PP_U_USB_TYPE]
                          : (uhas[PP_U_TYPE] ? uval[PP_U_TYPE] : ""));
    pp_normalize_usb_type(raw_utype, usb_type_str, sizeof(usb_type_str));

    /* Charger input power (e.g. Qualcomm usb/voltage_now * usb/input_current_now) */
    int64_t usb_v_uv = 0, usb_i_raw = 0;
    bool has_usb_v = uhas[PP_U_VOLTAGE_NOW] && pp_voltage_uv(uval[PP_U_VOLTAGE_NOW], &usb_v_uv);
    bool has_usb_i = (uhas[PP_U_INPUT_CURRENT_NOW] && pp_parse_i64(uval[PP_U_INPUT_CURRENT_NOW], &usb_i_raw) && usb_i_raw > 0) ||
                     (uhas[PP_U_CURRENT_NOW] && pp_parse_i64(uval[PP_U_CURRENT_NOW], &usb_i_raw) && usb_i_raw > 0);
    if (usb_online && has_usb_v && has_usb_i) {
        int64_t usb_i_ua = (usb_i_raw > 25000LL) ? usb_i_raw : usb_i_raw * 1000LL;
        if (llabs((long long)usb_i_ua) <= 50000000LL) {
            int64_t uw = pp_mul_uv_ua_to_uw(usb_v_uv, usb_i_ua);
            if (uw >= 50000LL && uw <= PP_BATT_MAX_UW) {
                out->has_input_power_uw = true;
                out->input_power_uw = uw;
            }
        }
    }

    /* Negotiated max power */
    int64_t vmax_uv = 0, imax_raw = 0;
    const char *raw_vmax = uhas[PP_U_VOLTAGE_MAX] ? uval[PP_U_VOLTAGE_MAX]
                         : (bhas[PP_B_VOLTAGE_MAX] ? bval[PP_B_VOLTAGE_MAX] : NULL);
    const char *raw_imax = uhas[PP_U_CURRENT_MAX] ? uval[PP_U_CURRENT_MAX]
                         : (bhas[PP_B_CURRENT_MAX] ? bval[PP_B_CURRENT_MAX] : NULL);
    if ((usb_online || ac_online) && raw_vmax && raw_imax &&
        pp_voltage_uv(raw_vmax, &vmax_uv) && pp_parse_i64(raw_imax, &imax_raw) && imax_raw > 0) {
        int64_t imax_ua = (imax_raw > 25000LL) ? imax_raw : imax_raw * 1000LL;
        if (llabs((long long)imax_ua) <= 50000000LL) {
            int64_t uw = pp_mul_uv_ua_to_uw(vmax_uv, imax_ua);
            if (uw >= 500000LL && uw <= PP_BATT_MAX_UW) {
                out->has_max_power_uw = true;
                out->max_power_uw = uw;
            }
        }
    }

    /* Plugged classification */
    static const int64_t wl_codes[] = {10, 12, 13, 14};
    static const int64_t ac_codes[] = {3, 19, 20, 21, 24, 25, 27, 29, 30};
    if (wl_online || (is_samsung && has_batt_online && pp_in_list(batt_online, wl_codes, 4))) {
        snprintf(out->plugged, sizeof(out->plugged), "Wireless");
    } else if (ac_online || (is_samsung && has_batt_online && pp_in_list(batt_online, ac_codes, 9))) {
        snprintf(out->plugged, sizeof(out->plugged), "AC");
    } else if (usb_online) {
        if (pp_strcasestr_tok(usb_type_str, "PD") || pp_strcasestr_tok(usb_type_str, "DCP") ||
            pp_strcasestr_tok(usb_type_str, "HVDCP") || pp_strcasestr_tok(usb_type_str, "QC") ||
            pp_strcasestr_tok(usb_type_str, "AFC") || pp_strcasestr_tok(usb_type_str, "PPS") ||
            pp_strcasestr_tok(usb_type_str, "VOOC") || pp_strcasestr_tok(usb_type_str, "WARP") ||
            pp_strcasestr_tok(usb_type_str, "TURBO")) {
            snprintf(out->plugged, sizeof(out->plugged), "AC");
        } else {
            snprintf(out->plugged, sizeof(out->plugged), "USB");
        }
    } else if (is_samsung && has_batt_online && batt_online == 4) {
        snprintf(out->plugged, sizeof(out->plugged), "USB");
    }

    /* SIOP level & time to full */
    if (bhas[PP_B_SIOP_LEVEL] && pp_parse_i64(bval[PP_B_SIOP_LEVEL], &num) && num >= 0 && num <= 100) {
        out->has_siop_level = true;
        out->siop_level = (int)num;
    }
    if (bhas[PP_B_TIME_TO_FULL_NOW] && pp_parse_i64(bval[PP_B_TIME_TO_FULL_NOW], &num) &&
        num > 0 && num <= 86400) {
        out->has_time_to_full_s = true;
        out->time_to_full_s = (int)num;
    }

    int64_t hv_status = -1, dc_status = -1, wl_hv = -1;
    bool has_hv = bhas[PP_B_HV_CHARGER_STATUS] && pp_parse_i64(bval[PP_B_HV_CHARGER_STATUS], &hv_status);
    bool has_dc = bhas[PP_B_DIRECT_CHARGING_STATUS] && pp_parse_i64(bval[PP_B_DIRECT_CHARGING_STATUS], &dc_status);
    bool has_wl_hv = bhas[PP_B_HV_WIRELESS_STATUS] && pp_parse_i64(bval[PP_B_HV_WIRELESS_STATUS], &wl_hv);
    bool hvc = has_hv && hv_status > 0;
    const char *charge_type = bhas[PP_B_CHARGE_TYPE] ? bval[PP_B_CHARGE_TYPE] : "";

    /* Normalize inverted legacy kernel sign (only for non-Samsung kernels). */
    if (out->has_current_ua && !is_samsung) {
        if (!strcmp(out->status, "Discharging") && out->current_ua > 0) {
            out->current_ua = -out->current_ua;
        } else if (!strcmp(out->status, "Charging") && out->current_ua < -2500000LL) {
            out->current_ua = -out->current_ua;
        }
    }

    /* Compute live battery power (uW) */
    if (out->has_voltage_uv && out->has_current_ua) {
        int64_t uw = pp_mul_uv_ua_to_uw(out->voltage_uv, out->current_ua);
        if (llabs((long long)uw) <= PP_BATT_MAX_UW) {
            out->has_power_uw = true;
            out->power_uw = uw;
            snprintf(out->power_kind, sizeof(out->power_kind), "live");
        }
    } else if (out->has_input_power_uw) {
        snprintf(out->power_kind, sizeof(out->power_kind), "input");
    } else if (out->has_max_power_uw && !strcmp(out->status, "Charging")) {
        snprintf(out->power_kind, sizeof(out->power_kind), "negotiated");
    }

    /* Classify charging speed (exact avminfo precedence). */
    if (!strcmp(out->status, "Discharging")) {
        snprintf(out->speed, sizeof(out->speed), "Disch");
    } else if (!strcmp(out->status, "Full")) {
        snprintf(out->speed, sizeof(out->speed), "Full");
    } else if (!strcmp(out->status, "Not charging")) {
        snprintf(out->speed, sizeof(out->speed), "Hold");
    } else if (!strcmp(out->status, "Charging") ||
               (out->plugged[0] != '\0' && out->has_power_uw && out->power_uw > 500000LL)) {
        double eff_w = -1.0;
        if (out->has_power_uw && out->power_uw > 0) eff_w = (double)out->power_uw / 1e6;
        if (out->has_input_power_uw && (double)out->input_power_uw / 1e6 > eff_w)
            eff_w = (double)out->input_power_uw / 1e6;
        if (out->has_max_power_uw && (double)out->max_power_uw / 1e6 > eff_w)
            eff_w = (double)out->max_power_uw / 1e6;
        bool has_eff = eff_w > 0.0;
        const char *speed = NULL;

        if (is_samsung) {
            static const int64_t sfc_codes[] = {24, 25, 27, 29, 30, 38};
            static const int64_t wl_fast_codes[] = {12, 13, 14};
            static const int64_t fast_codes[] = {19, 20, 21, 41};
            if (has_hv && hv_status == 4) {
                speed = "SFC 2.0";
            } else if ((has_hv && hv_status == 3) || (has_dc && dc_status == 1) ||
                       (has_batt_online && pp_in_list(batt_online, sfc_codes, 6))) {
                speed = (has_eff && eff_w >= 32.0) ? "SFC 2.0" : "Super Fast";
            } else if (!strcmp(out->plugged, "Wireless")) {
                if ((has_hv && hv_status == 2) || hvc || (has_wl_hv && wl_hv >= 2) ||
                    (has_batt_online && pp_in_list(batt_online, wl_fast_codes, 3)) ||
                    (has_eff && eff_w >= 9.0)) {
                    speed = "Fast WL";
                } else {
                    speed = "Wireless";
                }
            } else if ((has_hv && (hv_status == 1 || hv_status == 2)) || hvc ||
                       (has_batt_online && pp_in_list(batt_online, fast_codes, 4))) {
                speed = "Fast";
            } else if ((has_batt_online && batt_online == 4) ||
                       (!strcmp(out->plugged, "USB") && !hvc)) {
                speed = "Slow";
            }
        }
        if (!speed && usb_type_str[0] != '\0') {
            if (pp_strcasestr_tok(usb_type_str, "PPS") || pp_strcasestr_tok(usb_type_str, "HVDCP_3P5") ||
                pp_strcasestr_tok(usb_type_str, "VOOC") || pp_strcasestr_tok(usb_type_str, "WARP") ||
                pp_strcasestr_tok(usb_type_str, "TURBO") || pp_strcasestr_tok(usb_type_str, "DIRECT")) {
                speed = "Super Fast";
            } else if (pp_strcasestr_tok(usb_type_str, "PD") || pp_strcasestr_tok(usb_type_str, "HVDCP") ||
                       pp_strcasestr_tok(usb_type_str, "QC") || pp_strcasestr_tok(usb_type_str, "AFC") ||
                       pp_strcasestr_tok(usb_type_str, "PE+") || pp_strcasestr_tok(usb_type_str, "FCP") ||
                       pp_strcasestr_tok(usb_type_str, "SCP")) {
                speed = (has_eff && eff_w >= 20.0) ? "Super Fast" : "Fast";
            } else if (pp_strcasestr_tok(usb_type_str, "SDP") || pp_strcasestr_tok(usb_type_str, "FLOAT")) {
                speed = "Slow";
            }
        }
        if (!speed && !strcmp(out->plugged, "Wireless")) {
            speed = (has_eff && eff_w >= 9.0) ? "Fast WL" : "Wireless";
        }
        if (!speed && has_eff) {
            if (eff_w >= 20.0) speed = "Super Fast";
            else if (eff_w >= 10.5) speed = "Fast";
            else if (eff_w >= 6.0) speed = "Normal";
            else speed = "Slow";
        }
        if (!speed) {
            if (!strcmp(out->plugged, "USB") || !strcasecmp(charge_type, "trickle")) speed = "Slow";
            else if (!is_samsung && !strcasecmp(charge_type, "fast")) speed = "Fast";
            else speed = "Charging";
        }
        snprintf(out->speed, sizeof(out->speed), "%s", speed);
    }
}

/* Parse S2MPS25/26 power_val_all into unique register_id -> uW map (0x00..0x3f).
 * Format: "CH4[0x07]: 469923 uW (  51328)  CH5[0x08]:2179466 uW (  79352)"
 * Handles both spaced and non-spaced values after colon; deduplicates mirrored
 * channels (e.g., CH5/CH6/CH7 all reading [0x08]); rejects >20W ACPM spikes. */
static inline bool pp_parse_pmic_power_all(const char *text, int64_t reg_uw[64], bool reg_seen[64]) {
    memset(reg_seen, 0, 64 * sizeof(bool));
    memset(reg_uw, 0, 64 * sizeof(int64_t));
    if (!text) return false;
    bool any = false;
    const char *p = text;
    while ((p = strstr(p, "CH")) != NULL) {
        p += 2;
        if (!isdigit((unsigned char)*p)) continue;
        while (isdigit((unsigned char)*p)) p++;
        if (p[0] != '[' || p[1] != '0' || (p[2] != 'x' && p[2] != 'X')) continue;
        p += 3;
        char *end = NULL;
        errno = 0;
        unsigned long reg = strtoul(p, &end, 16);
        if (errno || end == p || *end != ']' || end[1] != ':') continue;
        p = end + 2;
        while (*p == ' ' || *p == '\t') p++;
        if (!isdigit((unsigned char)*p)) continue;
        errno = 0;
        long long uw = strtoll(p, &end, 10);
        if (errno || end == p || uw < 0 || uw > PP_RAIL_MAX_UW) continue;
        const char *u = end;
        while (*u == ' ' || *u == '\t') u++;
        if (u[0] != 'u' || u[1] != 'W') continue;
        p = u + 2;
        if (reg < 64 && !reg_seen[reg]) {
            reg_seen[reg] = true;
            reg_uw[reg] = (int64_t)uw;
            any = true;
        }
    }
    return any;
}

static inline bool pp_pmic_adc_enabled(struct pp_sysfs_reader *reader, const char *path) {
    char buf[128];
    int rc = pp_sysfs_read_resilient(reader, path, buf, sizeof(buf));
    if (rc == PP_READ_MISSING) return true; /* If node absent, rely on power_val_all validity */
    if (rc != PP_READ_OK) return false;
    pp_trim(buf);
    if (pp_strcasestr_tok(buf, "disable")) return false;
    if (pp_strcasestr_tok(buf, "0x00")) return false;
    return pp_strcasestr_tok(buf, "enable") || !strcmp(buf, "1");
}

static inline void pp_collect_pmic(struct pp_context *ctx, struct pp_pmic_rails *out) {
    memset(out, 0, sizeof(*out));
    char buf[4096];

    if (ctx->has_pm25 && pp_pmic_adc_enabled(&ctx->pm25_adc_en, ctx->pm25_adc_en_path)) {
        if (pp_sysfs_read_resilient(&ctx->pm25_power, ctx->pm25_power_path, buf, sizeof(buf)) == PP_READ_OK) {
            int64_t reg[64];
            bool seen[64];
            if (pp_parse_pmic_power_all(buf, reg, seen)) {
                if (seen[0x07]) {
                    out->has_little = true;
                    out->little_uw = reg[0x07];
                }
                if (seen[0x08]) {
                    out->has_mid_prime = true;
                    out->mid_prime_uw = reg[0x08];
                }
                if (seen[0x04] && seen[0x06]) {
                    out->has_gpu = true;
                    out->gpu_uw = reg[0x04] + reg[0x06];
                }
                if (seen[0x01] && seen[0x02]) {
                    out->has_mem = true;
                    out->mem_uw = reg[0x01] + reg[0x02];
                }
            }
        }
    }

    if (ctx->has_pm26 && pp_pmic_adc_enabled(&ctx->pm26_adc_en, ctx->pm26_adc_en_path)) {
        if (pp_sysfs_read_resilient(&ctx->pm26_power, ctx->pm26_power_path, buf, sizeof(buf)) == PP_READ_OK) {
            int64_t reg[64];
            bool seen[64];
            if (pp_parse_pmic_power_all(buf, reg, seen)) {
                if (seen[0x01] && seen[0x02]) {
                    out->has_mif_sram = true;
                    out->mif_sram_uw = reg[0x01] + reg[0x02];
                }
            }
        }
    }

    if (out->has_little && out->has_mid_prime && out->has_gpu) {
        int64_t sum = out->little_uw + out->mid_prime_uw + out->gpu_uw;
        if (out->has_mem) sum += out->mem_uw;
        if (out->has_mif_sram) sum += out->mif_sram_uw;
        out->has_soc = true;
        out->soc_uw = sum;
    }

    if (ctx->has_bm_reg) {
        int64_t uv = 0;
        if (pp_sysfs_read_resilient(&ctx->bm_reg_uv, ctx->bm_reg_uv_path, buf, sizeof(buf)) == PP_READ_OK &&
            pp_parse_i64(buf, &uv) && uv >= 300000LL && uv <= 1500000LL) {
            out->has_bm_voltage_uv = true;
            out->bm_voltage_uv = uv;
        }
    }
}

static inline bool pp_valid_token(const char *s) {
    if (!s || !*s) return false;
    size_t len = 0;
    for (const char *p = s; *p; p++, len++) {
        char c = *p;
        bool ok = (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') ||
                  (c >= '0' && c <= '9') || c == '_' || c == '.' || c == '-';
        if (!ok) return false;
    }
    return len > 0 && len < 64;
}

static inline bool pp_starts_with_ci(const char *s, const char *prefix) {
    if (!s || !prefix) return false;
    while (*prefix) {
        if (!*s) return false;
        unsigned char a = (unsigned char)*s++;
        unsigned char b = (unsigned char)*prefix++;
        if (tolower(a) != tolower(b)) return false;
    }
    return true;
}

static inline enum pp_thermal_kind pp_classify_thermal_zone(const char *name) {
    if (!pp_valid_token(name)) return PP_THERM_NONE;
    if (!strcmp(name, "BIG") || !strcmp(name, "MID") || !strcmp(name, "LITTLE") ||
        pp_starts_with_ci(name, "cpu") || pp_starts_with_ci(name, "cluster")) {
        return PP_THERM_CPU;
    }
    if (!strcmp(name, "G3D") || pp_starts_with_ci(name, "gpu") ||
        pp_starts_with_ci(name, "gpuss") || pp_starts_with_ci(name, "kgsl")) {
        return PP_THERM_GPU;
    }
    if (pp_starts_with_ci(name, "battery")) {
        return PP_THERM_BATTERY;
    }
    if (pp_starts_with_ci(name, "skin") ||
        pp_starts_with_ci(name, "virtual-skin") || pp_starts_with_ci(name, "virtual_skin") ||
        pp_starts_with_ci(name, "shell_front") || pp_starts_with_ci(name, "shell-front") ||
        pp_starts_with_ci(name, "shell_back") || pp_starts_with_ci(name, "shell-back") ||
        pp_starts_with_ci(name, "shell_frame") || pp_starts_with_ci(name, "shell-frame") ||
        pp_starts_with_ci(name, "tskin") ||
        pp_starts_with_ci(name, "soc_skin") || pp_starts_with_ci(name, "soc-skin") ||
        pp_starts_with_ci(name, "surface_therm") || pp_starts_with_ci(name, "surface-therm") ||
        pp_starts_with_ci(name, "case_therm") || pp_starts_with_ci(name, "case-therm") ||
        pp_starts_with_ci(name, "back_temp") || pp_starts_with_ci(name, "front_temp") ||
        pp_starts_with_ci(name, "quiet_therm") || pp_starts_with_ci(name, "quiet-therm") ||
        pp_starts_with_ci(name, "board_therm") || pp_starts_with_ci(name, "board-therm") ||
        pp_starts_with_ci(name, "sys_therm") || pp_starts_with_ci(name, "sys-therm") ||
        pp_starts_with_ci(name, "xo_therm") || pp_starts_with_ci(name, "xo-therm")) {
        return PP_THERM_SKIN;
    }
    return PP_THERM_NONE;
}

static inline const char *pp_thermal_kind_str(enum pp_thermal_kind kind) {
    switch (kind) {
        case PP_THERM_CPU: return "CPU";
        case PP_THERM_GPU: return "GPU";
        case PP_THERM_BATTERY: return "BATTERY";
        case PP_THERM_SKIN: return "SKIN";
        default: return "";
    }
}

static inline void pp_discover_clocks(struct pp_context *ctx) {
    if (ctx->clk_discovered) return;
    ctx->clk_discovered = true;
    ctx->clk_count = 0;

    DIR *dir = opendir(ctx->roots.cpu_root);
    if (!dir) return;
    struct dirent *de;
    unsigned seen = 0;
    while (seen++ < 128 && ctx->clk_count < PP_MAX_POLICIES && (de = readdir(dir))) {
        if (strncmp(de->d_name, "policy", 6) != 0) continue;
        const char *num_s = de->d_name + 6;
        if (!isdigit((unsigned char)*num_s)) continue;
        char *end = NULL;
        long pnum = strtol(num_s, &end, 10);
        if (!end || *end != '\0' || pnum < 0 || pnum > 1024) continue;
        char cur_path[PP_NODE_PATH_MAX];
        if (snprintf(cur_path, sizeof(cur_path), "%s/%s/scaling_cur_freq",
                     ctx->roots.cpu_root, de->d_name) >= (int)sizeof(cur_path)) continue;
        if (!pp_file_readable(cur_path)) continue;

        struct pp_clk_slot slot;
        memset(&slot, 0, sizeof(slot));
        pp_sysfs_init(&slot.reader);
        slot.policy_num = (int)pnum;
        if (snprintf(slot.policy, sizeof(slot.policy), "policy%ld", pnum) >= (int)sizeof(slot.policy)) continue;
        snprintf(slot.cur_path, sizeof(slot.cur_path), "%s", cur_path);

        /* Insertion-sort ascending by policy number so output order is deterministic. */
        int pos = ctx->clk_count++;
        while (pos > 0 && ctx->clk_slots[pos - 1].policy_num > slot.policy_num) {
            ctx->clk_slots[pos] = ctx->clk_slots[pos - 1];
            pos--;
        }
        ctx->clk_slots[pos] = slot;
    }
    closedir(dir);
}

static inline void pp_collect_clocks(struct pp_context *ctx, struct pp_snapshot *snap) {
    snap->clk_count = 0;
    char buf[64];
    for (int i = 0; i < ctx->clk_count && snap->clk_count < PP_MAX_POLICIES; i++) {
        if (pp_sysfs_read_resilient(&ctx->clk_slots[i].reader, ctx->clk_slots[i].cur_path,
                                    buf, sizeof(buf)) != PP_READ_OK) continue;
        pp_trim(buf);
        int64_t khz = 0;
        if (!pp_parse_i64(buf, &khz) || khz <= 0 || khz > 10000000LL) continue;
        struct pp_clk_entry *e = &snap->clocks[snap->clk_count++];
        snprintf(e->policy, sizeof(e->policy), "%s", ctx->clk_slots[i].policy);
        e->cur_khz = (int)khz;
    }
}

static inline void pp_try_gpu_dir(struct pp_context *ctx, const char *dir) {
    char path[PP_NODE_PATH_MAX];
    if (!ctx->has_gpu_clk) {
        if (snprintf(path, sizeof(path), "%s/cur_freq", dir) < (int)sizeof(path) &&
            pp_file_readable(path)) {
            snprintf(ctx->gpu_clk_path, sizeof(ctx->gpu_clk_path), "%s", path);
            ctx->has_gpu_clk = true;
        } else if (snprintf(path, sizeof(path), "%s/gpu_clock", dir) < (int)sizeof(path) &&
                   pp_file_readable(path)) {
            snprintf(ctx->gpu_clk_path, sizeof(ctx->gpu_clk_path), "%s", path);
            ctx->has_gpu_clk = true;
        }
    }
    if (!ctx->has_gpu_busy) {
        static const char *const busy_names[] = {"gpu_busy", "gpu_busy_percentage", "load"};
        for (size_t i = 0; i < sizeof(busy_names) / sizeof(busy_names[0]); i++) {
            if (snprintf(path, sizeof(path), "%s/%s", dir, busy_names[i]) < (int)sizeof(path) &&
                pp_file_readable(path)) {
                snprintf(ctx->gpu_busy_path, sizeof(ctx->gpu_busy_path), "%s", path);
                ctx->has_gpu_busy = true;
                break;
            }
        }
    }
}

static inline void pp_scan_gpu_parent(struct pp_context *ctx, const char *parent) {
    DIR *d = opendir(parent);
    if (!d) return;
    struct dirent *de;
    unsigned seen = 0;
    while (seen++ < 256 && (!ctx->has_gpu_clk || !ctx->has_gpu_busy) && (de = readdir(d))) {
        if (de->d_name[0] == '.') continue;
        if (!pp_strcasestr_tok(de->d_name, "sgpu") &&
            !pp_strcasestr_tok(de->d_name, "g3d") &&
            !pp_strcasestr_tok(de->d_name, "mali") &&
            !pp_strcasestr_tok(de->d_name, "kgsl") &&
            !pp_strcasestr_tok(de->d_name, "gpu")) continue;
        char sub[PP_NODE_PATH_MAX];
        if (snprintf(sub, sizeof(sub), "%s/%s", parent, de->d_name) >= (int)sizeof(sub)) continue;
        pp_try_gpu_dir(ctx, sub);
    }
    closedir(d);
}

static inline void pp_discover_gpu(struct pp_context *ctx) {
    if (ctx->gpu_discovered) return;
    ctx->gpu_discovered = true;

    if (ctx->roots.gpu_root && ctx->roots.gpu_root[0]) {
        pp_try_gpu_dir(ctx, ctx->roots.gpu_root);
        if (!ctx->has_gpu_clk || !ctx->has_gpu_busy) {
            pp_scan_gpu_parent(ctx, ctx->roots.gpu_root);
        }
        return;
    }

    /* Live Android probe order: Exynos 2200 Xclipse 920 -> generic devfreq -> KGSL -> /sys/kernel/gpu. */
    pp_try_gpu_dir(ctx, "/sys/class/devfreq/16e00000.sgpu");
    if (!ctx->has_gpu_clk) pp_scan_gpu_parent(ctx, "/sys/class/devfreq");
    if (!ctx->has_gpu_clk) pp_try_gpu_dir(ctx, "/sys/class/kgsl/kgsl-3d0/devfreq");
    if (!ctx->has_gpu_clk) pp_try_gpu_dir(ctx, "/sys/kernel/gpu");

    if (ctx->has_gpu_clk && strcmp(ctx->gpu_clk_path, "/sys/kernel/gpu/gpu_clock") != 0 &&
        pp_file_readable("/sys/kernel/gpu/gpu_clock")) {
        snprintf(ctx->gpu_clk_fallback_path, sizeof(ctx->gpu_clk_fallback_path),
                 "/sys/kernel/gpu/gpu_clock");
        ctx->has_gpu_clk_fallback = true;
    }
    if (!ctx->has_gpu_busy) {
        if (pp_file_readable("/sys/kernel/gpu/gpu_busy")) {
            snprintf(ctx->gpu_busy_path, sizeof(ctx->gpu_busy_path), "/sys/kernel/gpu/gpu_busy");
            ctx->has_gpu_busy = true;
        } else if (pp_file_readable("/sys/class/kgsl/kgsl-3d0/gpu_busy_percentage")) {
            snprintf(ctx->gpu_busy_path, sizeof(ctx->gpu_busy_path),
                     "/sys/class/kgsl/kgsl-3d0/gpu_busy_percentage");
            ctx->has_gpu_busy = true;
        }
    }
}

static inline bool pp_parse_gpu_mhz(const char *raw, int *out_mhz) {
    int64_t v = 0;
    if (!pp_parse_i64(raw, &v) || v <= 0) return false;
    int64_t mhz;
    if (v > 100000000LL) {
        mhz = (v + 500000LL) / 1000000LL;
    } else if (v > 10000LL) {
        mhz = (v + 500LL) / 1000LL;
    } else {
        mhz = v;
    }
    if (mhz <= 0 || mhz > 5000LL) return false;
    *out_mhz = (int)mhz;
    return true;
}

static inline bool pp_parse_gpu_busy(const char *raw, int *out_busy) {
    if (!raw) return false;
    while (*raw == ' ' || *raw == '\t') raw++;
    if (!isdigit((unsigned char)*raw)) return false;
    errno = 0;
    char *end = NULL;
    long long v = strtoll(raw, &end, 10);
    if (errno || end == raw) return false;
    while (*end == ' ' || *end == '\t') end++;
    if (*end == '%') {
        end++;
        while (*end == ' ' || *end == '\t') end++;
    }
    while (*end == '\r' || *end == '\n') end++;
    if (*end != '\0') return false;
    if (v < 0 || v > 100) return false;
    *out_busy = (int)v;
    return true;
}

static inline void pp_collect_gpu(struct pp_context *ctx, struct pp_gpu_sample *out) {
    memset(out, 0, sizeof(*out));
    out->cur_mhz = -1;
    out->busy_pct = -1;
    char buf[64];

    if (ctx->has_gpu_clk &&
        pp_sysfs_read_resilient(&ctx->gpu_clk_reader, ctx->gpu_clk_path, buf, sizeof(buf)) == PP_READ_OK) {
        pp_trim(buf);
        int mhz = -1;
        if (pp_parse_gpu_mhz(buf, &mhz)) {
            out->has_cur_mhz = true;
            out->cur_mhz = mhz;
        }
    }
    if (!out->has_cur_mhz && ctx->has_gpu_clk_fallback &&
        pp_sysfs_read_resilient(&ctx->gpu_clk_fallback_reader, ctx->gpu_clk_fallback_path,
                                buf, sizeof(buf)) == PP_READ_OK) {
        pp_trim(buf);
        int mhz = -1;
        if (pp_parse_gpu_mhz(buf, &mhz)) {
            out->has_cur_mhz = true;
            out->cur_mhz = mhz;
        }
    }
    if (ctx->has_gpu_busy &&
        pp_sysfs_read_resilient(&ctx->gpu_busy_reader, ctx->gpu_busy_path, buf, sizeof(buf)) == PP_READ_OK) {
        pp_trim(buf);
        int busy = -1;
        if (pp_parse_gpu_busy(buf, &busy)) {
            out->has_busy = true;
            out->busy_pct = busy;
        }
    }
}

static inline void pp_discover_thermals(struct pp_context *ctx) {
    if (ctx->thermal_discovered) return;
    ctx->thermal_discovered = true;
    ctx->thermal_count = 0;

    DIR *dir = opendir(ctx->roots.thermal_root);
    if (!dir) return;
    struct dirent *de;
    unsigned seen = 0;
    while (seen++ < 256 && ctx->thermal_count < PP_MAX_THERMAL_ZONES && (de = readdir(dir))) {
        if (strncmp(de->d_name, "thermal_zone", 12) != 0) continue;
        const char *num_s = de->d_name + 12;
        if (!isdigit((unsigned char)*num_s)) continue;
        char *end = NULL;
        long znum = strtol(num_s, &end, 10);
        if (!end || *end != '\0' || znum < 0 || znum > 4096) continue;

        char type_path[PP_NODE_PATH_MAX], temp_path[PP_NODE_PATH_MAX], type_buf[96];
        if (snprintf(type_path, sizeof(type_path), "%s/%s/type",
                     ctx->roots.thermal_root, de->d_name) >= (int)sizeof(type_path)) continue;
        if (snprintf(temp_path, sizeof(temp_path), "%s/%s/temp",
                     ctx->roots.thermal_root, de->d_name) >= (int)sizeof(temp_path)) continue;

        struct pp_sysfs_reader tmp;
        pp_sysfs_init(&tmp);
        int rc = pp_sysfs_read_path(&tmp, type_path, type_buf, sizeof(type_buf));
        pp_sysfs_reset(&tmp);
        if (rc != PP_READ_OK) continue;
        pp_trim(type_buf);

        enum pp_thermal_kind kind = pp_classify_thermal_zone(type_buf);
        if (kind == PP_THERM_NONE) continue;
        if (!pp_file_readable(temp_path)) continue;

        struct pp_thermal_slot slot;
        memset(&slot, 0, sizeof(slot));
        pp_sysfs_init(&slot.reader);
        slot.zone_num = (int)znum;
        slot.kind = kind;
        if (snprintf(slot.name, sizeof(slot.name), "%s", type_buf) >= (int)sizeof(slot.name)) continue;
        snprintf(slot.temp_path, sizeof(slot.temp_path), "%s", temp_path);

        int pos = ctx->thermal_count++;
        while (pos > 0 && ctx->thermal_slots[pos - 1].zone_num > slot.zone_num) {
            ctx->thermal_slots[pos] = ctx->thermal_slots[pos - 1];
            pos--;
        }
        ctx->thermal_slots[pos] = slot;
    }
    closedir(dir);
}

static inline void pp_collect_thermals(struct pp_context *ctx, struct pp_snapshot *snap) {
    snap->thermal_count = 0;
    char buf[64];
    for (int i = 0; i < ctx->thermal_count && snap->thermal_count < PP_MAX_THERMAL_ZONES; i++) {
        if (pp_sysfs_read_resilient(&ctx->thermal_slots[i].reader, ctx->thermal_slots[i].temp_path,
                                    buf, sizeof(buf)) != PP_READ_OK) continue;
        pp_trim(buf);
        int64_t raw = 0;
        if (!pp_parse_i64(buf, &raw)) continue;
        int64_t mc = (raw >= -100LL && raw <= 200LL) ? (raw * 1000LL) : raw;
        if (mc < -40000LL || mc > 150000LL) continue;
        struct pp_thermal_entry *e = &snap->thermals[snap->thermal_count++];
        e->kind = ctx->thermal_slots[i].kind;
        snprintf(e->name, sizeof(e->name), "%s", ctx->thermal_slots[i].name);
        e->temp_mc = (int)mc;
    }
}

static inline bool pp_parse_cpu_stat_line(const char *line, struct pp_cpu_tick *out) {
    uint64_t vals[8] = {0};
    int count = 0;
    const char *p = line;
    while (count < 8) {
        while (*p == ' ' || *p == '\t') p++;
        if (!isdigit((unsigned char)*p)) break;
        errno = 0;
        char *end = NULL;
        unsigned long long v = strtoull(p, &end, 10);
        if (errno || end == p) return false;
        vals[count++] = (uint64_t)v;
        p = end;
    }
    if (count < 7) return false;
    uint64_t total = 0;
    for (int i = 0; i < count; i++) total += vals[i];
    out->valid = true;
    out->total = total;
    out->idle = vals[3] + vals[4];
    return true;
}

static inline int pp_cpu_delta_dpct(const struct pp_cpu_tick *prev, const struct pp_cpu_tick *cur) {
    if (!prev->valid || !cur->valid) return -1;
    if (cur->total <= prev->total) return -1;
    uint64_t dt = cur->total - prev->total;
    uint64_t di = (cur->idle >= prev->idle) ? (cur->idle - prev->idle) : 0;
    if (di > dt) di = dt;
    uint64_t busy = dt - di;
    uint64_t dpct = (busy * 1000ULL + (dt / 2ULL)) / dt;
    if (dpct > 1000ULL) dpct = 1000ULL;
    return (int)dpct;
}

static inline void pp_collect_cpu(struct pp_context *ctx, struct pp_cpu_sample *out) {
    out->present = false;
    out->total_dpct = -1;
    for (int i = 0; i < PP_MAX_CORES; i++) out->core_dpct[i] = -1;

    char path[PP_NODE_PATH_MAX];
    if (snprintf(path, sizeof(path), "%s/stat", ctx->roots.proc_root) >= (int)sizeof(path)) return;
    char buf[4096];
    if (pp_proc_read_prefix_resilient(&ctx->proc_stat, path, buf, sizeof(buf)) != PP_READ_OK) return;

    struct pp_cpu_tick cur_total = {0};
    struct pp_cpu_tick cur_cores[PP_MAX_CORES];
    memset(cur_cores, 0, sizeof(cur_cores));

    const char *p = buf;
    while (*p) {
        const char *nl = strchr(p, '\n');
        if (strncmp(p, "cpu", 3) == 0) {
            if (p[3] == ' ' || p[3] == '\t') {
                pp_parse_cpu_stat_line(p + 4, &cur_total);
            } else if (isdigit((unsigned char)p[3])) {
                char *end = NULL;
                long idx = strtol(p + 3, &end, 10);
                if (end && (*end == ' ' || *end == '\t') && idx >= 0 && idx < PP_MAX_CORES) {
                    pp_parse_cpu_stat_line(end + 1, &cur_cores[idx]);
                }
            }
        } else if (cur_total.valid) {
            break;
        }
        if (!nl) break;
        p = nl + 1;
    }

    if (!cur_total.valid) return;
    out->present = true;
    out->total_dpct = pp_cpu_delta_dpct(&ctx->prev_cpu_total, &cur_total);
    ctx->prev_cpu_total = cur_total;
    for (int i = 0; i < PP_MAX_CORES; i++) {
        if (cur_cores[i].valid) {
            out->core_dpct[i] = pp_cpu_delta_dpct(&ctx->prev_cpu_cores[i], &cur_cores[i]);
            ctx->prev_cpu_cores[i] = cur_cores[i];
        }
    }
}

#ifdef PP_HAS_DRM_UAPI
static inline int pp_drm_mode_hz(const struct drm_mode_modeinfo *m) {
    if (!m) return 0;
    if (m->vrefresh >= 1 && m->vrefresh <= 1000) return (int)m->vrefresh;
    if (m->clock > 0 && m->htotal > 0 && m->vtotal > 0) {
        uint64_t denom = (uint64_t)m->htotal * (uint64_t)m->vtotal;
        uint64_t hz = ((uint64_t)m->clock * 1000ULL + (denom / 2ULL)) / denom;
        if (hz >= 1 && hz <= 1000) return (int)hz;
    }
    return 0;
}

static inline int pp_drm_connector_priority(uint32_t connector_type) {
    switch (connector_type) {
        case DRM_MODE_CONNECTOR_DSI: return 0;
        case DRM_MODE_CONNECTOR_eDP: return 1;
        case DRM_MODE_CONNECTOR_LVDS: return 2;
        case DRM_MODE_CONNECTOR_VIRTUAL: return 99;
        default: return 10;
    }
}

static inline int pp_drm_open_primary(struct pp_context *ctx) {
    if (ctx->drm_fd >= 0) return ctx->drm_fd;
    if (ctx->drm_discovered) return -1;
    ctx->drm_discovered = true;
    if (!ctx->roots.dri_root || !*ctx->roots.dri_root) return -1;

    for (int idx = 0; idx < 4; idx++) {
        char path[PP_NODE_PATH_MAX];
        if (snprintf(path, sizeof(path), "%s/card%d", ctx->roots.dri_root, idx) >= (int)sizeof(path))
            continue;
        int fd = open(path, O_RDONLY | O_CLOEXEC | O_NONBLOCK);
        if (fd < 0) continue;
        struct stat st;
        if (fstat(fd, &st) != 0 || !S_ISCHR(st.st_mode)) {
            close(fd);
            continue;
        }
        struct drm_set_client_cap cap = { DRM_CLIENT_CAP_ATOMIC, 1 };
        (void)ioctl(fd, DRM_IOCTL_SET_CLIENT_CAP, &cap);

        struct drm_mode_card_res res;
        memset(&res, 0, sizeof(res));
        if (ioctl(fd, DRM_IOCTL_MODE_GETRESOURCES, &res) == 0 &&
            res.count_crtcs > 0 && res.count_connectors > 0) {
            ctx->drm_fd = fd;
            return fd;
        }
        close(fd);
    }
    return -1;
}

static inline bool pp_drm_query(struct pp_context *ctx, struct pp_display_sample *out) {
    int fd = pp_drm_open_primary(ctx);
    if (fd < 0) return false;

    struct drm_mode_card_res res;
    memset(&res, 0, sizeof(res));
    if (ioctl(fd, DRM_IOCTL_MODE_GETRESOURCES, &res) < 0) {
        if (errno == EBADF || errno == ENODEV || errno == EIO) {
            close(ctx->drm_fd);
            ctx->drm_fd = -1;
            ctx->drm_discovered = false;
        }
        return false;
    }
    if (res.count_crtcs == 0 || res.count_connectors == 0) return false;

    uint32_t crtcs[32] = {0}, conns[32] = {0}, encs[32] = {0}, fbs[32] = {0};
    if (res.count_crtcs > 32) res.count_crtcs = 32;
    if (res.count_connectors > 32) res.count_connectors = 32;
    if (res.count_encoders > 32) res.count_encoders = 32;
    if (res.count_fbs > 32) res.count_fbs = 32;
    res.crtc_id_ptr = (uint64_t)(uintptr_t)crtcs;
    res.connector_id_ptr = (uint64_t)(uintptr_t)conns;
    res.encoder_id_ptr = (uint64_t)(uintptr_t)encs;
    res.fb_id_ptr = (uint64_t)(uintptr_t)fbs;
    if (ioctl(fd, DRM_IOCTL_MODE_GETRESOURCES, &res) < 0) return false;

    uint32_t best_crtc_id = 0;
    uint32_t best_conn_id = 0;
    int best_prio = 100;

    for (uint32_t i = 0; i < res.count_connectors; i++) {
        struct drm_mode_get_connector conn;
        memset(&conn, 0, sizeof(conn));
        conn.connector_id = conns[i];
        if (ioctl(fd, DRM_IOCTL_MODE_GETCONNECTOR, &conn) != 0) continue;
        if (conn.connection != 1 || conn.encoder_id == 0) continue;
        int prio = pp_drm_connector_priority(conn.connector_type);
        if (prio >= best_prio) continue;

        struct drm_mode_get_encoder enc;
        memset(&enc, 0, sizeof(enc));
        enc.encoder_id = conn.encoder_id;
        if (ioctl(fd, DRM_IOCTL_MODE_GETENCODER, &enc) != 0 || enc.crtc_id == 0) continue;
        best_prio = prio;
        best_crtc_id = enc.crtc_id;
        best_conn_id = conn.connector_id;
    }

    if (best_crtc_id == 0) {
        for (uint32_t i = 0; i < res.count_crtcs; i++) {
            struct drm_mode_crtc probe_c;
            memset(&probe_c, 0, sizeof(probe_c));
            probe_c.crtc_id = crtcs[i];
            if (ioctl(fd, DRM_IOCTL_MODE_GETCRTC, &probe_c) == 0 && probe_c.mode_valid) {
                best_crtc_id = crtcs[i];
                break;
            }
        }
    }
    if (best_crtc_id == 0) return false;

    struct drm_mode_crtc crtc;
    memset(&crtc, 0, sizeof(crtc));
    crtc.crtc_id = best_crtc_id;
    bool crtc_ok = (ioctl(fd, DRM_IOCTL_MODE_GETCRTC, &crtc) == 0);

    bool has_active = false;
    bool active = false;
    int blob_hz = 0;
    int blob_w = 0;
    int blob_h = 0;
    int bts_fps = 0;
    int adjusted_fps = 0;

    struct drm_mode_obj_get_properties gp;
    memset(&gp, 0, sizeof(gp));
    gp.obj_id = best_crtc_id;
    gp.obj_type = DRM_MODE_OBJECT_CRTC;
    if (ioctl(fd, DRM_IOCTL_MODE_OBJ_GETPROPERTIES, &gp) == 0 && gp.count_props > 0) {
        uint32_t n = gp.count_props > 64 ? 64 : gp.count_props;
        uint32_t prop_ids[64] = {0};
        uint64_t prop_vals[64] = {0};
        gp.count_props = n;
        gp.props_ptr = (uint64_t)(uintptr_t)prop_ids;
        gp.prop_values_ptr = (uint64_t)(uintptr_t)prop_vals;
        if (ioctl(fd, DRM_IOCTL_MODE_OBJ_GETPROPERTIES, &gp) == 0) {
            for (uint32_t i = 0; i < n; i++) {
                struct drm_mode_get_property p;
                memset(&p, 0, sizeof(p));
                p.prop_id = prop_ids[i];
                if (ioctl(fd, DRM_IOCTL_MODE_GETPROPERTY, &p) != 0) continue;
                if (strcmp(p.name, "ACTIVE") == 0) {
                    has_active = true;
                    active = (prop_vals[i] != 0);
                } else if (strcmp(p.name, "MODE_ID") == 0 && prop_vals[i] > 0) {
                    struct drm_mode_get_blob blob;
                    struct drm_mode_modeinfo mi;
                    memset(&blob, 0, sizeof(blob));
                    memset(&mi, 0, sizeof(mi));
                    blob.blob_id = (uint32_t)prop_vals[i];
                    blob.length = sizeof(mi);
                    blob.data = (uint64_t)(uintptr_t)&mi;
                    if (ioctl(fd, DRM_IOCTL_MODE_GETPROPBLOB, &blob) == 0) {
                        blob_hz = pp_drm_mode_hz(&mi);
                        blob_w = (int)mi.hdisplay;
                        blob_h = (int)mi.vdisplay;
                    }
                } else if (strcmp(p.name, "bts_fps") == 0 &&
                           prop_vals[i] >= 1 && prop_vals[i] <= 1000) {
                    bts_fps = (int)prop_vals[i];
                }
            }
        }
    }

    if (best_conn_id != 0 && (!has_active || active)) {
        memset(&gp, 0, sizeof(gp));
        gp.obj_id = best_conn_id;
        gp.obj_type = DRM_MODE_OBJECT_CONNECTOR;
        if (ioctl(fd, DRM_IOCTL_MODE_OBJ_GETPROPERTIES, &gp) == 0 && gp.count_props > 0) {
            uint32_t n = gp.count_props > 64 ? 64 : gp.count_props;
            uint32_t prop_ids[64] = {0};
            uint64_t prop_vals[64] = {0};
            gp.count_props = n;
            gp.props_ptr = (uint64_t)(uintptr_t)prop_ids;
            gp.prop_values_ptr = (uint64_t)(uintptr_t)prop_vals;
            if (ioctl(fd, DRM_IOCTL_MODE_OBJ_GETPROPERTIES, &gp) == 0) {
                for (uint32_t i = 0; i < n; i++) {
                    struct drm_mode_get_property p;
                    memset(&p, 0, sizeof(p));
                    p.prop_id = prop_ids[i];
                    if (ioctl(fd, DRM_IOCTL_MODE_GETPROPERTY, &p) != 0) continue;
                    if (strcmp(p.name, "adjusted_fps") == 0 &&
                        prop_vals[i] >= 1 && prop_vals[i] <= 1000) {
                        adjusted_fps = (int)prop_vals[i];
                        break;
                    }
                }
            }
        }
    }

    if (!has_active && !crtc_ok) return false;
    out->present = true;
    snprintf(out->src, sizeof(out->src), "drm");
    if (has_active) {
        out->has_active = true;
        out->active = active;
    }
    if (has_active && !active) {
        /* Physical panel is powered off; omit cached mode rate to avoid stale reporting. */
        return true;
    }

    int crtc_hz = (crtc_ok && crtc.mode_valid) ? pp_drm_mode_hz(&crtc.mode) : 0;
    int hz = adjusted_fps > 0 ? adjusted_fps
           : (blob_hz > 0 ? blob_hz
           : (crtc_hz > 0 ? crtc_hz : bts_fps));
    if (hz >= 1 && hz <= 1000) {
        out->has_panel_hz = true;
        out->panel_hz = hz;
    }
    if (blob_w > 0 && blob_h > 0) {
        out->width = blob_w;
        out->height = blob_h;
    } else if (crtc_ok && crtc.mode_valid && crtc.mode.hdisplay > 0 && crtc.mode.vdisplay > 0) {
        out->width = (int)crtc.mode.hdisplay;
        out->height = (int)crtc.mode.vdisplay;
    }
    return out->has_panel_hz || out->has_active;
}
#endif

static inline void pp_collect_display(struct pp_context *ctx, struct pp_display_sample *out) {
    memset(out, 0, sizeof(*out));
#ifdef PP_HAS_DRM_UAPI
    if (pp_drm_query(ctx, out)) return;
#endif
    /* Fallback to Samsung panel VRR sysfs when DRM KMS is unavailable. */
    if (!ctx->roots.panel_root || !*ctx->roots.panel_root) return;
    char path[PP_NODE_PATH_MAX];
    if (snprintf(path, sizeof(path), "%s/vrr", ctx->roots.panel_root) >= (int)sizeof(path)) return;
    char buf[64];
    if (pp_sysfs_read_resilient(&ctx->panel_vrr, path, buf, sizeof(buf)) != PP_READ_OK) return;
    char *p = buf;
    while (*p == ' ' || *p == '\t') p++;
    char *end = NULL;
    errno = 0;
    long hz = strtol(p, &end, 10);
    if (!errno && end != p && hz >= 1 && hz <= 1000) {
        out->present = true;
        out->has_panel_hz = true;
        out->panel_hz = (int)hz;
        snprintf(out->src, sizeof(out->src), "vrr_sysfs");
    }
}

static inline bool pp_collect_snapshot_masked(struct pp_context *ctx, unsigned section_mask,
                                              struct pp_snapshot *out) {
    memset(out, 0, sizeof(*out));
    out->gpu.cur_mhz = -1;
    out->gpu.busy_pct = -1;
    out->cpu.total_dpct = -1;
    for (int i = 0; i < PP_MAX_CORES; i++) out->cpu.core_dpct[i] = -1;

    uint64_t started = pp_monotonic_us();
    char boot_before[40], boot_after[40];
    if (!pp_uuid_read(ctx->roots.proc_root, boot_before)) return false;

    if (section_mask & PP_SEC_BATTERY) {
        pp_collect_battery(ctx, &out->battery);
    }
    if (section_mask & PP_SEC_PMIC) {
        pp_discover_pmic(ctx);
        pp_collect_pmic(ctx, &out->rails);
    }
    if (section_mask & PP_SEC_CLK) {
        pp_discover_clocks(ctx);
        pp_collect_clocks(ctx, out);
    }
    if (section_mask & PP_SEC_GPU) {
        pp_discover_gpu(ctx);
        pp_collect_gpu(ctx, &out->gpu);
    }
    if (section_mask & PP_SEC_TEMP) {
        pp_discover_thermals(ctx);
        pp_collect_thermals(ctx, out);
    }
    if (section_mask & PP_SEC_CPU) {
        pp_collect_cpu(ctx, &out->cpu);
    }
    if (section_mask & PP_SEC_DISPLAY) {
        pp_collect_display(ctx, &out->display);
    }

    if (!pp_uuid_read(ctx->roots.proc_root, boot_after) || strcmp(boot_before, boot_after) != 0)
        return false;
    snprintf(out->boot_id, sizeof(out->boot_id), "%s", boot_after);
    uint64_t finished = pp_monotonic_us();
    out->elapsed_us = (finished >= started) ? (finished - started) : 0;
    return true;
}

static inline bool pp_collect_snapshot(struct pp_context *ctx, struct pp_snapshot *out) {
    return pp_collect_snapshot_masked(ctx, PP_SEC_POWER_DEFAULT, out);
}

static inline int pp_emit_snapshot(FILE *fp, const struct pp_snapshot *snap, const char *mode) {
    if (!fp || !snap) return -1;
    fprintf(fp, "EXYNOS_POWER_V1\n");
    fprintf(fp, "boot|%s\n", snap->boot_id);
    fprintf(fp, "meta|%s|%llu\n", mode ? mode : "once", (unsigned long long)snap->elapsed_us);
    const struct pp_battery_sample *b = &snap->battery;
    if (b->valid) {
        fprintf(fp, "BATT|samsung=%d", b->is_samsung ? 1 : 0);
        if (b->has_level) fprintf(fp, "|level=%d", b->level);
        if (b->has_temp_deci_c) fprintf(fp, "|temp_dc=%d", b->temp_deci_c);
        if (b->status[0]) fprintf(fp, "|status=%s", b->status);
        if (b->plugged[0]) fprintf(fp, "|plugged=%s", b->plugged);
        if (b->speed[0]) fprintf(fp, "|speed=%s", b->speed);
        if (b->power_kind[0]) fprintf(fp, "|kind=%s", b->power_kind);
        if (b->has_voltage_uv) fprintf(fp, "|volt_uv=%lld", (long long)b->voltage_uv);
        if (b->has_current_ua) fprintf(fp, "|curr_ua=%lld", (long long)b->current_ua);
        if (b->has_power_uw) fprintf(fp, "|power_uw=%lld", (long long)b->power_uw);
        if (b->has_input_power_uw) fprintf(fp, "|input_uw=%lld", (long long)b->input_power_uw);
        if (b->has_max_power_uw) fprintf(fp, "|max_uw=%lld", (long long)b->max_power_uw);
        if (b->has_siop_level) fprintf(fp, "|siop=%d", b->siop_level);
        if (b->has_time_to_full_s) fprintf(fp, "|ttf_s=%d", b->time_to_full_s);
        fputc('\n', fp);
    }
    const struct pp_pmic_rails *r = &snap->rails;
    if (r->has_little) fprintf(fp, "RAIL|little|%lld|hw|vdd_cpucl0_lit\n", (long long)r->little_uw);
    if (r->has_mid_prime) fprintf(fp, "RAIL|mid_prime|%lld|hw|vdd_cpucl1_big_mid\n", (long long)r->mid_prime_uw);
    if (r->has_gpu) fprintf(fp, "RAIL|gpu|%lld|hw|vdd_g3d\n", (long long)r->gpu_uw);
    if (r->has_mem) fprintf(fp, "RAIL|mem|%lld|hw|vdd_mem\n", (long long)r->mem_uw);
    if (r->has_mif_sram) fprintf(fp, "RAIL|mif_sram|%lld|hw|vdd_mif_sram\n", (long long)r->mif_sram_uw);
    if (r->has_soc) fprintf(fp, "RAIL|soc|%lld|hw|pmic_sum\n", (long long)r->soc_uw);
    if (r->has_bm_voltage_uv) fprintf(fp, "REG|vdd_cpucl1_big_mid_uv|%lld\n", (long long)r->bm_voltage_uv);
    for (int i = 0; i < snap->clk_count; i++) {
        fprintf(fp, "CLK|%s|%d\n", snap->clocks[i].policy, snap->clocks[i].cur_khz);
    }
    if (snap->gpu.has_cur_mhz || snap->gpu.has_busy) {
        fprintf(fp, "GPU|cur_mhz=%d|busy=%d\n",
                snap->gpu.has_cur_mhz ? snap->gpu.cur_mhz : -1,
                snap->gpu.has_busy ? snap->gpu.busy_pct : -1);
    }
    for (int i = 0; i < snap->thermal_count; i++) {
        fprintf(fp, "TEMP|%s|%s|%d\n",
                pp_thermal_kind_str(snap->thermals[i].kind),
                snap->thermals[i].name,
                snap->thermals[i].temp_mc);
    }
    if (snap->cpu.present) {
        fprintf(fp, "CPU|total=%d|cores=", snap->cpu.total_dpct);
        bool first_core = true;
        for (int i = 0; i < PP_MAX_CORES; i++) {
            if (snap->cpu.core_dpct[i] >= 0) {
                fprintf(fp, "%s%d:%d", first_core ? "" : ",", i, snap->cpu.core_dpct[i]);
                first_core = false;
            }
        }
        fputc('\n', fp);
    }
    if (snap->display.present) {
        fprintf(fp, "DISP");
        if (snap->display.has_panel_hz) fprintf(fp, "|panel_hz=%d", snap->display.panel_hz);
        if (snap->display.has_active) fprintf(fp, "|active=%d", snap->display.active ? 1 : 0);
        if (snap->display.width > 0 && snap->display.height > 0) {
            fprintf(fp, "|w=%d|h=%d", snap->display.width, snap->display.height);
        }
        if (snap->display.src[0]) fprintf(fp, "|src=%s", snap->display.src);
        fputc('\n', fp);
    }
    fprintf(fp, "end|%s\n", snap->boot_id);
    fprintf(fp, "EXYNOS_POWER_END\n");
    return (fflush(fp) || ferror(fp)) ? -1 : 0;
}

#endif
