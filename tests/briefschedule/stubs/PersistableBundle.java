package android.os;
import java.util.*;
public class PersistableBundle {
    final Map<String,Long> values = new HashMap<>();
    public void putLong(String key,long value) { values.put(key,value); }
    public long getLong(String key) { return values.getOrDefault(key,0L); }
}
