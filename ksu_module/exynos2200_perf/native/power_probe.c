/* exynos2200-power-probe — fast native root kernel power, PMIC & live telemetry sampler.
 *
 * Modes:
 *   --once     Finite single-shot snapshot (EXYNOS_POWER_V1 ... EXYNOS_POWER_END).
 *   --stream   Persistent retained-FD loop over stdin/stdout:
 *              send "SAMPLE\n" (default mask) or "SAMPLE <hex_mask>\n" -> emits one framed snapshot;
 *              send "QUIT\n" or close stdin -> exits cleanly.
 *   --sections Optional hex bitmask of sections to sample (default: 0x03 battery+PMIC).
 *   --version  Print helper version identifier.
 */
#define _GNU_SOURCE
#include "power_probe.h"
#include <signal.h>
#include <sys/prctl.h>
#include <sys/resource.h>

static int parse_args(int argc, char **argv, struct pp_roots *roots,
                      unsigned *default_sections, bool *stream_mode, bool *version_only) {
    *stream_mode = false;
    *version_only = false;
    *default_sections = PP_SEC_POWER_DEFAULT;
    for (int i = 1; i < argc; i++) {
        if (!strcmp(argv[i], "--once")) {
            *stream_mode = false;
        } else if (!strcmp(argv[i], "--stream")) {
            *stream_mode = true;
        } else if (!strcmp(argv[i], "--version")) {
            *version_only = true;
        } else if (!strcmp(argv[i], "--sections") && i + 1 < argc) {
            if (!pp_parse_hex_mask(argv[++i], default_sections)) return -1;
        } else if (!strcmp(argv[i], "--ps-root") && i + 1 < argc) {
            roots->ps_root = argv[++i];
        } else if (!strcmp(argv[i], "--pmic-root") && i + 1 < argc) {
            roots->pmic_root = argv[++i];
        } else if (!strcmp(argv[i], "--reg-root") && i + 1 < argc) {
            roots->reg_root = argv[++i];
        } else if (!strcmp(argv[i], "--proc-root") && i + 1 < argc) {
            roots->proc_root = argv[++i];
        } else if (!strcmp(argv[i], "--cpu-root") && i + 1 < argc) {
            roots->cpu_root = argv[++i];
        } else if (!strcmp(argv[i], "--gpu-root") && i + 1 < argc) {
            roots->gpu_root = argv[++i];
        } else if (!strcmp(argv[i], "--thermal-root") && i + 1 < argc) {
            roots->thermal_root = argv[++i];
        } else if (!strcmp(argv[i], "--dri-root") && i + 1 < argc) {
            roots->dri_root = argv[++i];
        } else if (!strcmp(argv[i], "--panel-root") && i + 1 < argc) {
            roots->panel_root = argv[++i];
        } else {
            return -1;
        }
    }
    return 0;
}

int main(int argc, char **argv) {
    struct pp_roots roots = {
        .ps_root = getenv("EXYNOS_POWER_PS_ROOT"),
        .pmic_root = getenv("EXYNOS_POWER_PMIC_ROOT"),
        .reg_root = getenv("EXYNOS_POWER_REG_ROOT"),
        .proc_root = getenv("EXYNOS_POWER_PROC_ROOT"),
        .cpu_root = getenv("EXYNOS_POWER_CPU_ROOT"),
        .gpu_root = getenv("EXYNOS_POWER_GPU_ROOT"),
        .thermal_root = getenv("EXYNOS_POWER_THERMAL_ROOT"),
        .dri_root = getenv("EXYNOS_POWER_DRI_ROOT"),
        .panel_root = getenv("EXYNOS_POWER_PANEL_ROOT"),
    };
    unsigned default_sections = PP_SEC_POWER_DEFAULT;
    bool stream_mode = false;
    bool version_only = false;
    if (parse_args(argc, argv, &roots, &default_sections, &stream_mode, &version_only) != 0) {
        fputs("Usage: exynos2200-power-probe [--once|--stream|--version] [--sections <hex>]\n", stderr);
        return 2;
    }
    if (version_only) {
        puts("exynos2200-power-probe/1");
        return 0;
    }

    signal(SIGPIPE, SIG_IGN);
    signal(SIGALRM, SIG_DFL);

    struct pp_context ctx;
    pp_context_init(&ctx, roots);

    if (!stream_mode) {
        /* Hard upper bound so a wedged I2C fuel-gauge driver cannot hang callers. */
        alarm(2);
        struct pp_snapshot snap;
        int rc = 1;
        if (pp_collect_snapshot_masked(&ctx, default_sections, &snap) &&
            pp_emit_snapshot(stdout, &snap, "once") == 0) {
            rc = 0;
        }
        pp_context_close(&ctx);
        return rc;
    }

    /* Stream mode: bind lifetime strictly to parent process
     * and lower scheduling priority so background polling stays unobtrusive. */
    pid_t parent = getppid();
    if (prctl(PR_SET_PDEATHSIG, SIGKILL) != 0 || parent <= 1 || getppid() != parent) {
        pp_context_close(&ctx);
        return 70;
    }
    (void)prctl(PR_SET_NAME, "exynos-pwr-read");
    (void)setpriority(PRIO_PROCESS, 0, 10);

    char line[64];
    int rc = 0;
    while (fgets(line, sizeof(line), stdin) != NULL) {
        pp_trim(line);
        if (!strcmp(line, "QUIT") || !strcmp(line, "EXIT")) break;
        unsigned mask = default_sections;
        if (line[0] == '\0' || strcmp(line, "SAMPLE") == 0) {
            mask = default_sections;
        } else if (strncmp(line, "SAMPLE", 6) == 0 && (line[6] == ' ' || line[6] == '\t')) {
            if (!pp_parse_hex_mask(line + 6, &mask)) continue;
        } else {
            continue;
        }
        alarm(2);
        struct pp_snapshot snap;
        bool ok = pp_collect_snapshot_masked(&ctx, mask, &snap) &&
                  pp_emit_snapshot(stdout, &snap, "stream") == 0;
        alarm(0);
        if (!ok) {
            rc = 1;
            break;
        }
    }
    pp_context_close(&ctx);
    return rc;
}
