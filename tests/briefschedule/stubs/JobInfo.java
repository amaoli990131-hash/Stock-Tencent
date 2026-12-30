package android.app.job;
import android.content.ComponentName;
import android.os.PersistableBundle;
public class JobInfo {
    public int id;
    public long delay, deadline;
    private PersistableBundle extras;
    public PersistableBundle getExtras() { return extras; }
    public static class Builder {
        private final JobInfo item = new JobInfo();
        public Builder(int id, ComponentName name) { item.id = id; }
        public Builder setExtras(PersistableBundle b) { item.extras = b; return this; }
        public Builder setMinimumLatency(long v) { item.delay = v; return this; }
        public Builder setOverrideDeadline(long v) { item.deadline = v; return this; }
        public JobInfo build() { return item; }
    }
}
