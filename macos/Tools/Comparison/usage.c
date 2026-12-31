// Physical footprint, cumulative CPU ns, interrupt and package-idle wakeups.
#include <libproc.h>
#include <sys/resource.h>
#include <stdio.h>
#include <stdlib.h>
#include <stdint.h>
#include <inttypes.h>
int main(int argc, char **argv) {
    for (int i=1; i<argc; i++) {
        int pid=atoi(argv[i]);
        struct rusage_info_v4 r = {0};
        if (proc_pid_rusage(pid,RUSAGE_INFO_V4,(rusage_info_t *)&r)) { perror("proc_pid_rusage"); return 1; }
        printf("%d %" PRIu64 " %" PRIu64 " %" PRIu64 " %" PRIu64 " %" PRIu64 "\n",
               pid,r.ri_phys_footprint,r.ri_user_time+r.ri_system_time,r.ri_interrupt_wkups,r.ri_pkg_idle_wkups,r.ri_diskio_byteswritten);
    }
}
