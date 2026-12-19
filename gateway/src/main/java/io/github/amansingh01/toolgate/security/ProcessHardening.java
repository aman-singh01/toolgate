package io.github.amansingh01.toolgate.security;

import com.sun.jna.Library;
import com.sun.jna.Native;
import io.github.amansingh01.toolgate.config.ToolgateProperties;
import java.util.Locale;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Makes toolgate's own process non-dumpable on Linux, with {@code prctl(PR_SET_DUMPABLE, 0)}.
 *
 * <p>A local MCP server runs as toolgate's OS user. Without this, its code can read
 * {@code /proc/<toolgate's pid>/environ}, where the master key and database password live when
 * they come from environment variables, and {@code /proc/<pid>/mem}. For a non-dumpable process
 * the kernel makes those files belong to root and refuses ptrace from the same user, so a local
 * server can no longer read them. It doesn't stop the server reading files toolgate's user can
 * read, and {@code /proc/<pid>/cmdline} stays readable, so never pass secrets as command-line
 * arguments.
 *
 * <p>It runs when the application starts, before any local server can be started. The cost: no
 * core dumps, and tools that attach to the JVM as the same user ({@code jcmd}, {@code jstack})
 * stop working. Turn it off with {@code toolgate.process.non-dumpable: false} to debug.
 */
@Component
public class ProcessHardening {

    private static final Logger log = LoggerFactory.getLogger(ProcessHardening.class);
    static final int PR_GET_DUMPABLE = 3;
    static final int PR_SET_DUMPABLE = 4;

    interface CLibrary extends Library {
        int prctl(int option, long arg2, long arg3, long arg4, long arg5);

        int getuid();
    }

    /** What happened at startup, for the health of the setting and for tests. */
    public enum State {
        NON_DUMPABLE,
        TURNED_OFF,
        NOT_LINUX,
        FAILED
    }

    private final State state;
    private volatile boolean root;

    public ProcessHardening(ToolgateProperties properties) {
        this.state = apply(properties.process().nonDumpable());
    }

    public State state() {
        return state;
    }

    /** Running as root, where the kernel lets every process read every other's /proc entries anyway. */
    public boolean runningAsRoot() {
        return root;
    }

    private State apply(boolean wanted) {
        if (!wanted) {
            log.warn("toolgate.process.non-dumpable is off: local MCP servers can read toolgate's environment "
                    + "from /proc/<pid>/environ");
            return State.TURNED_OFF;
        }
        if (!System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("linux")) {
            log.info("not on Linux, so toolgate's process is not made non-dumpable");
            return State.NOT_LINUX;
        }
        try {
            CLibrary c = Native.load("c", CLibrary.class);
            if (c.prctl(PR_SET_DUMPABLE, 0, 0, 0, 0) != 0 || c.prctl(PR_GET_DUMPABLE, 0, 0, 0, 0) != 0) {
                log.warn("prctl(PR_SET_DUMPABLE, 0) failed (errno {}); local MCP servers may be able to read "
                        + "toolgate's environment from /proc", Native.getLastError());
                return State.FAILED;
            }
            root = c.getuid() == 0;
            if (root) {
                log.warn("toolgate is running as root, so local MCP servers it starts run as root too and can read "
                        + "anything, its /proc environ included. Run toolgate as a non-root user.");
            } else {
                log.info("toolgate's process is non-dumpable: other processes of its user can't read its /proc environ or memory");
            }
            return State.NON_DUMPABLE;
        } catch (UnsatisfiedLinkError | RuntimeException e) {
            log.warn("could not make toolgate's process non-dumpable: {}", e.toString());
            return State.FAILED;
        }
    }
}
