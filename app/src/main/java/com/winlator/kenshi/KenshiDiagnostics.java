package com.winlator.kenshi;

import android.os.Process;

import java.io.File;
import java.io.FileWriter;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Debug-log helpers for the game session (only active when "Log di debug" is on):
 *  - logcat of this app (main/system/crash buffers) -> Documents/Kenshi/logcat.txt
 *    (shows native crashes of the X server / Vortek renderer, which live in the app process);
 *  - uncaught Java exceptions -> Documents/Kenshi/java_crash.txt;
 *  - session events (why the session ended) -> Documents/Kenshi/session.txt.
 */
public abstract class KenshiDiagnostics {
    private static java.lang.Process logcatProcess;
    private static boolean enabled = false;

    public static synchronized void start() {
        if (enabled) return;
        enabled = true;
        File dir = KenshiMirror.getLogsDir();
        new File(dir, "session.txt").delete();
        new File(dir, "java_crash.txt").delete();
        event("session start, pid " + Process.myPid());

        try {
            Runtime.getRuntime().exec(new String[]{"logcat", "-c"}).waitFor();
        }
        catch (Exception e) {}
        try {
            logcatProcess = new ProcessBuilder("logcat", "-b", "main,system,crash", "-v", "threadtime",
                "-f", new File(dir, "logcat.txt").getPath()).redirectErrorStream(true).start();
        }
        catch (Exception e) {
            event("logcat not started: " + e);
        }

        final Thread.UncaughtExceptionHandler previous = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((thread, throwable) -> {
            StringWriter sw = new StringWriter();
            throwable.printStackTrace(new PrintWriter(sw));
            write("java_crash.txt", "thread " + thread.getName() + "\n" + sw);
            event("uncaught Java exception: " + throwable);
            if (previous != null) previous.uncaughtException(thread, throwable);
        });
    }

    public static void event(String message) {
        if (!enabled) return;
        String time = new SimpleDateFormat("HH:mm:ss.SSS", Locale.ENGLISH).format(new Date());
        write("session.txt", time + "  " + message + "\n");
    }

    public static synchronized void stop() {
        if (logcatProcess != null) {
            // leave logcat a moment to flush the last lines
            try {
                Thread.sleep(300);
            }
            catch (InterruptedException e) {}
            logcatProcess.destroy();
            logcatProcess = null;
        }
    }

    private static synchronized void write(String fileName, String text) {
        try (FileWriter writer = new FileWriter(new File(KenshiMirror.getLogsDir(), fileName), true)) {
            writer.write(text);
        }
        catch (Exception e) {}
    }
}
