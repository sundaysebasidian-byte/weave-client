// Exact physical footprint and RSS per real product PID, cumulative CPU and wakeups.
#include <libproc.h>
#include <mach/mach_time.h>
#include <sys/resource.h>
#include <stdio.h>
#include <stdlib.h>
#include <stdint.h>
#include <inttypes.h>
#include <unistd.h>
#include <time.h>
#include <errno.h>
static struct rusage_info_v4 readproc(int pid) {
    struct rusage_info_v4 r={0};
    if(proc_pid_rusage(pid,RUSAGE_INFO_V4,(rusage_info_t *)&r)){perror("proc_pid_rusage");exit(1);}
    return r;
}
int main(int argc,char **argv) {
    if(argc==1){
        mach_timebase_info_data_t tb;if(mach_timebase_info(&tb)!=0)return 1;
        uint64_t start=clock_gettime_nsec_np(CLOCK_PROCESS_CPUTIME_ID);
        struct rusage_info_v4 a=readproc(getpid());
        while(clock_gettime_nsec_np(CLOCK_PROCESS_CPUTIME_ID)-start<150000000){}
        struct rusage_info_v4 b=readproc(getpid());uint64_t end=clock_gettime_nsec_np(CLOCK_PROCESS_CPUTIME_ID);
        printf("%u %u %" PRIu64 " %" PRIu64 "\n",tb.numer,tb.denom,b.ri_user_time+b.ri_system_time-a.ri_user_time-a.ri_system_time,end-start);return 0;
    }
    for(int i=1;i<argc;i++){
        char *end=NULL;errno=0;long v=strtol(argv[i],&end,10);
        if(errno||!end||*end||v<=1||v>=2147483647L)return 64;
        int pid=(int)v;struct rusage_info_v4 r=readproc(pid);
        printf("%d %" PRIu64 " %" PRIu64 " %" PRIu64 " %" PRIu64 " %" PRIu64 " %" PRIu64 "\n",
          pid,r.ri_phys_footprint,r.ri_resident_size,r.ri_user_time+r.ri_system_time,r.ri_interrupt_wkups,r.ri_pkg_idle_wkups,r.ri_diskio_byteswritten);
    }
}
