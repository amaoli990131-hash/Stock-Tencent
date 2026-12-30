package android.app.job;
import java.util.*;
public class JobScheduler {
    public static final int RESULT_SUCCESS = 1;
    public final Map<Integer,JobInfo> jobs = new HashMap<>();
    public int calls;
    public boolean reject;
    public JobInfo getPendingJob(int id) { return jobs.get(id); }
    public int schedule(JobInfo j) {
        calls++;
        if (reject) return 0;
        jobs.put(j.id,j);
        return RESULT_SUCCESS;
    }
    public void cancel(int id) { jobs.remove(id); }
}
