package io.obsagent.source.injvm;

import java.lang.management.ManagementFactory;
import java.lang.management.ThreadInfo;
import java.lang.management.ThreadMXBean;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

public final class ThreadSnapshotService {
  private final ThreadMXBean mxBean;
  public ThreadSnapshotService() { this(ManagementFactory.getThreadMXBean()); }
  public ThreadSnapshotService(ThreadMXBean b) { this.mxBean = b; mxBean.setThreadCpuTimeEnabled(true); }

  public List<ThreadInfo> topByCpu(int top) {
    long[] ids = mxBean.getAllThreadIds();
    List<long[]> pairs = new ArrayList<>();
    for (long id : ids) {
      long cpu = mxBean.getThreadCpuTime(id);
      if (cpu > 0) pairs.add(new long[]{id, cpu});
    }
    pairs.sort((a, b) -> Long.compare(b[1], a[1]));
    List<ThreadInfo> out = new ArrayList<>();
    for (int i = 0; i < Math.min(top, pairs.size()); i++) {
      ThreadInfo ti = mxBean.getThreadInfo(pairs.get(i)[0], Integer.MAX_VALUE);
      if (ti != null) out.add(ti);
    }
    return out;
  }

  public ThreadInfo[] deadlocks() {
    long[] ids = mxBean.findDeadlockedThreads();
    return ids == null ? new ThreadInfo[0] : mxBean.getThreadInfo(ids);
  }
}
