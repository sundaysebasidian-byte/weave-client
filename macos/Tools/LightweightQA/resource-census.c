// Hosted QA only. Apple SDK/XNU proc_pid_rusage exposes the physical
// footprint ledger. Read only the exact owned, verified fixture process;
// never acquire a task port, elevate or modify permission/security state.
#define _DARWIN_C_SOURCE 1
#include <errno.h>
#include <inttypes.h>
#include <limits.h>
#include <libproc.h>
#include <mach/mach_time.h>
#include <time.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/proc_info.h>
#include <sys/resource.h>
#include <unistd.h>

static int env_is(const char *name, const char *value) {
    const char *actual = getenv(name);
    return actual && strcmp(actual, value) == 0;
}
static int path_under_fixture(const char *expected, const char *root, const char *relative_root) {
    if (!root) return 0;
    char base[PATH_MAX], resolved[PATH_MAX];
    const int n = snprintf(base, sizeof(base), "%s/%s", root, relative_root);
    if (n < 0 || (size_t)n >= sizeof(base) || !realpath(base, resolved)) return 0;
    const size_t len = strlen(resolved);
    if (strncmp(expected, resolved, len) != 0 || expected[len] != '/') return 0;
    const char *tail = expected + len + 1;
    if (strncmp(tail, "package.", 8) != 0) return 0;
    const char *suffix = strchr(tail, '/');
    return suffix && strcmp(suffix, "/Weave.app/Contents/MacOS/WeaveMac") == 0;
}
static int exact_host_baseline(const char *expected) {
    const char *root = getenv("RUNNER_TEMP");
    char base[PATH_MAX], resolved[PATH_MAX];
    if (!root || !env_is("WEAVE_MAIN_HOST_COMPARISON", "1")) return 0;
    const int n = snprintf(base, sizeof(base), "%s/weave-main-host-baseline/package.053/Weave.app/Contents/MacOS/WeaveMac", root);
    return n > 0 && (size_t)n < sizeof(base) && realpath(base, resolved) && strcmp(expected, resolved) == 0;
}
static int exact_owned_executable(int pid, const char *expected) {
    char observed[PROC_PIDPATHINFO_MAXSIZE] = {0}, resolved[PATH_MAX];
    if (proc_pidpath(pid, observed, (uint32_t)sizeof(observed)) <= 0 ||
        !realpath(observed, resolved)) return -1;
    return strcmp(expected, resolved) == 0;
}
static int unavailable(int error) {
    printf("{\"ok\":false,\"osError\":%d}\n", error > 0 ? error : 0);
    return 1;
}
/* Resource CPU counters are Mach absolute-time units in XNU, not always
 * nanoseconds (notably arm64). Verify the actual runner's own clock before
 * interpreting another owned process' CPU totals; never request a task port. */
static int calibrate_self(void) {
    mach_timebase_info_data_t tb = {0};
    struct rusage_info_v0 first = {0}, last = {0};
    if (mach_timebase_info(&tb) != 0 || !tb.numer || !tb.denom) return unavailable(0);
    if (proc_pid_rusage(getpid(), RUSAGE_INFO_V0, (rusage_info_t *)&first) != 0) return unavailable(errno);
    const uint64_t start = clock_gettime_nsec_np(CLOCK_PROCESS_CPUTIME_ID);
    const uint64_t wall = clock_gettime_nsec_np(CLOCK_MONOTONIC_RAW);
    while (clock_gettime_nsec_np(CLOCK_PROCESS_CPUTIME_ID) - start < 120000000 &&
           clock_gettime_nsec_np(CLOCK_MONOTONIC_RAW) - wall < 2000000000) { }
    if (proc_pid_rusage(getpid(), RUSAGE_INFO_V0, (rusage_info_t *)&last) != 0) return unavailable(errno);
    const uint64_t finish = clock_gettime_nsec_np(CLOCK_PROCESS_CPUTIME_ID);
    if (last.ri_user_time < first.ri_user_time || last.ri_system_time < first.ri_system_time ||
        finish <= start || finish - start < 100000000) return unavailable(0);
    uint64_t raw = last.ri_user_time - first.ri_user_time + last.ri_system_time - first.ri_system_time;
    if (!raw) return unavailable(0);
    printf("{\"ok\":true,\"calibrationRawMachTicks\":%" PRIu64 ",\"calibrationProcessCPUNs\":%" PRIu64
           ",\"machTimebaseNumerator\":%u,\"machTimebaseDenominator\":%u}\n",
           raw, finish - start, tb.numer, tb.denom);
    return 0;
}

int main(int argc, char **argv) {
    if (geteuid() == 0 || geteuid() != getuid() ||
        !env_is("GITHUB_ACTIONS", "true") ||
        !env_is("RUNNER_ENVIRONMENT", "github-hosted") ||
        !env_is("GITHUB_REPOSITORY_ID", "1335945585") ||
        !env_is("GITHUB_WORKFLOW", "macOS integrity") ||
        !env_is("GITHUB_JOB", "test-and-build")) return 64;
    if (argc == 2 && env_is("WEAVE_MAIN_HOST_COMPARISON", "1") &&
        strcmp(argv[1], "--calibrate-self") == 0) return calibrate_self();
    if (argc != 3) return 64;
    char *end = NULL;
    errno = 0;
    const long parsed = strtol(argv[1], &end, 10);
    if (errno != 0 || !end || *end != '\0' || parsed <= 1 || parsed > INT_MAX) return 64;
    const int pid = (int)parsed;
    char expected[PATH_MAX];
    if (!realpath(argv[2], expected) ||
        !(path_under_fixture(expected, getenv("GITHUB_WORKSPACE"), "macos/build") ||
          path_under_fixture(expected, getenv("RUNNER_TEMP"), "weave-trial") ||
          exact_host_baseline(expected))) return 64;
    errno = 0;
    const int before = exact_owned_executable(pid, expected);
    if (before < 0) return unavailable(errno);
    if (before != 1) return 64;
    struct rusage_info_v0 data = {0};
    errno = 0;
    const int result = proc_pid_rusage(pid, RUSAGE_INFO_V0, (rusage_info_t *)&data);
    const int error = errno;
    errno = 0;
    const int after = exact_owned_executable(pid, expected);
    if (after < 0) return unavailable(errno);
    if (after != 1) return 64;
    if (result != 0) return unavailable(error);
    if (!data.ri_resident_size || !data.ri_phys_footprint) return unavailable(0);
    mach_timebase_info_data_t tb = {0};
    if (mach_timebase_info(&tb) != 0) { tb.numer = 0; tb.denom = 0; }
    printf("{\"ok\":true,\"residentBytes\":%" PRIu64 ",\"physicalBytes\":%" PRIu64
           ",\"cpuUserMachTicks\":%" PRIu64 ",\"cpuSystemMachTicks\":%" PRIu64
           ",\"machTimebaseNumerator\":%u,\"machTimebaseDenominator\":%u}\n",
           (uint64_t)data.ri_resident_size, (uint64_t)data.ri_phys_footprint,
           (uint64_t)data.ri_user_time, (uint64_t)data.ri_system_time, tb.numer, tb.denom);
    return 0;
}
