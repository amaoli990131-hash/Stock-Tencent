package android.content;
import android.app.AlarmManager;
import android.app.job.JobScheduler;
import java.util.*;
public class Context {
    public final AlarmManager alarm = new AlarmManager();
    public final JobScheduler jobs = new JobScheduler();
    public final Map<String,Object> prefs = new HashMap<>();
    public int launched;
    public Intent lastStart;
    public boolean restrict;
    public String message = "";
    public Context getApplicationContext() { return this; }
    public <T> T getSystemService(Class<T> service) {
        return service.cast(service == AlarmManager.class ? alarm : jobs);
    }
    public void startForegroundService(Intent i) {
        if (restrict) throw new IllegalStateException();
        lastStart=i;
        launched++;
    }
}
