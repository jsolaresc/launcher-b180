package com.topjohnwu.superuser;

import java.util.Collections;
import java.util.List;

/**
 * Reemplazo mínimo de libsu: el estéreo no tiene root, así que todo responde "sin permiso".
 * Evita depender de JitPack para compilar.
 */
public class Shell implements AutoCloseable {
    public static final int FLAG_MOUNT_MASTER = 1 << 1;

    public static class Result {
        public boolean isSuccess() { return false; }
        public int getCode() { return -1; }
        public List<String> getOut() { return Collections.emptyList(); }
        public List<String> getErr() { return Collections.singletonList("sin root"); }
    }

    public static class Job {
        public Job add(String... cmds) { return this; }
        public Job to(List<String> out) { return this; }
        public Job to(List<String> out, List<String> err) { return this; }
        public Result exec() { return new Result(); }
    }

    public static class Builder {
        public static Builder create() { return new Builder(); }
        public Builder setFlags(int flags) { return this; }
        public Builder setTimeout(long seconds) { return this; }
        public Shell build() { return new Shell(); }
    }

    public static Boolean isAppGrantedRoot() { return Boolean.FALSE; }
    public static Shell getShell() { return new Shell(); }
    public static Job cmd(String... cmds) { return new Job(); }
    public Job newJob() { return new Job(); }
    public boolean isRoot() { return false; }
    public boolean isAlive() { return false; }
    @Override public void close() {}
}
