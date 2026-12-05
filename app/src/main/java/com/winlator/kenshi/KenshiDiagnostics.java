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

    private static String appVersion = "?";

    public static synchronized void start(android.content.Context context) {
        try {
            appVersion = context.getPackageManager().getPackageInfo(context.getPackageName(), 0).versionName;
        }
        catch (Exception e) {}
        previousExit = describePreviousExit(context);
        start();
    }

    private static String previousExit = null;

    /** Why Android ended this app's previous process (crash, signal, low memory...), API 30+. */
    private static String describePreviousExit(android.content.Context context) {
        if (android.os.Build.VERSION.SDK_INT < 30) return null;
        try {
            android.app.ActivityManager am = (android.app.ActivityManager)context.getSystemService(android.content.Context.ACTIVITY_SERVICE);
            java.util.List<android.app.ApplicationExitInfo> list = am.getHistoricalProcessExitReasons(null, 0, 1);
            if (list == null || list.isEmpty()) return null;
            android.app.ApplicationExitInfo info = list.get(0);
            return "previous app process ended " + new SimpleDateFormat("MM-dd HH:mm:ss", Locale.US).format(new Date(info.getTimestamp()))
                + ": reason " + info.getReason() + ", status " + info.getStatus() + ", importance " + info.getImportance()
                + ", RSS " + (info.getRss() >> 10) + " MB, PSS " + (info.getPss() >> 10) + " MB, " + info.getDescription();
        }
        catch (Throwable e) {
            return null;
        }
    }

    public static synchronized void start() {
        if (enabled) return;
        enabled = true;
        File dir = KenshiMirror.getLogsDir();
        // keep the previous session's logs (the crash to look at, if the game was relaunched)
        rotate(new File(dir, "session.txt"), new File(dir, "session_prev.txt"));
        rotate(new File(dir, "logcat.txt"), new File(dir, "logcat_prev.txt"));
        new File(dir, "java_crash.txt").delete();
        event("session start, pid " + Process.myPid() + ", app " + appVersion);
        if (previousExit != null) event(previousExit + " (reason 4 = Java crash, 5 = native crash, 3 = low memory, 2 = signal, 10 = user)");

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

        File[] caches = new File("/data/data/it.forgotten/cache/vortek_pipelines").listFiles();
        long cacheBytes = 0;
        if (caches != null) for (File f : caches) cacheBytes += f.length();
        event("Vortek pipeline cache on disk: " + (cacheBytes >> 10) + " KB");

        String dataPath = "/data/data/it.forgotten/files/kenshi_game/data";
        int cf = new File(dataPath).isDirectory() ? KenshiNative.isCasefold(dataPath) : -2;
        event("data folder case-insensitive: " + (cf == 1 ? "yes" : cf == 0 ? "no" : "?") + " | last conversion: " + KenshiMirror.casefoldStatus);
        event("Box64 DynaCache on disk: " + (dirSize(new File("/data/data/it.forgotten/files/box64_dynacache")) >> 10) + " KB");

        startCpuSampler();

        final Thread.UncaughtExceptionHandler previous = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((thread, throwable) -> {
            StringWriter sw = new StringWriter();
            throwable.printStackTrace(new PrintWriter(sw));
            write("java_crash.txt", "thread " + thread.getName() + "\n" + sw);
            event("uncaught Java exception: " + throwable);
            if (previous != null) previous.uncaughtException(thread, throwable);
        });
    }

    private static void rotate(File current, File previous) {
        if (!current.isFile()) return;
        previous.delete();
        if (!current.renameTo(previous)) current.delete();
    }

    private static long dirSize(File dir) {
        File[] files = dir.listFiles();
        long size = 0;
        if (files != null) for (File f : files) size += f.isDirectory() ? dirSize(f) : f.length();
        return size;
    }

    // ---- CPU sampler: busiest threads of the app + Wine processes, core frequencies ----

    private static Thread samplerThread;
    private static final int SAMPLE_SECONDS = 5;

    private static void startCpuSampler() {
        samplerThread = new Thread(() -> {
            java.util.HashMap<String, Long> previous = new java.util.HashMap<>();
            long ticksPerSecond = 100;
            while (enabled && !Thread.currentThread().isInterrupted()) {
                java.util.HashMap<String, Long> current = new java.util.HashMap<>();
                java.util.HashMap<String, String> names = new java.util.HashMap<>();
                StringBuilder rss = new StringBuilder();
                File[] procs = new File("/proc").listFiles();
                if (procs != null) {
                    for (File proc : procs) {
                        if (!proc.getName().matches("\\d+") || !isOwnProcess(proc)) continue;
                        String procName = readFirstLine(new File(proc, "comm"));
                        long rssMb = readStatusKb(proc, "VmRSS:") >> 10;
                        if (rssMb >= 100) rss.append(procName).append(" ").append(rssMb).append(" MB, ");
                        File[] tasks = new File(proc, "task").listFiles();
                        if (tasks == null) continue;
                        for (File task : tasks) {
                            String stat = readFirstLine(new File(task, "stat"));
                            if (stat == null) continue;
                            int close = stat.lastIndexOf(')');
                            int open = stat.indexOf('(');
                            if (open < 0 || close < 0) continue;
                            String[] f = stat.substring(close + 2).split(" ");
                            if (f.length < 37) continue;
                            long ticks;
                            try {
                                ticks = Long.parseLong(f[11]) + Long.parseLong(f[12]);
                            }
                            catch (NumberFormatException e) {
                                continue;
                            }
                            String key = proc.getName() + "/" + task.getName();
                            current.put(key, ticks);
                            names.put(key, procName + ":" + stat.substring(open + 1, close) + " cpu" + f[36]);
                        }
                    }
                }
                if (!previous.isEmpty()) {
                    java.util.ArrayList<String[]> rows = new java.util.ArrayList<>();
                    long total = 0;
                    for (java.util.Map.Entry<String, Long> e : current.entrySet()) {
                        Long before = previous.get(e.getKey());
                        if (before == null) continue;
                        long pct = (e.getValue() - before) * 100 / (ticksPerSecond * SAMPLE_SECONDS);
                        total += pct;
                        if (pct >= 5) rows.add(new String[]{String.valueOf(pct), names.get(e.getKey())});
                    }
                    rows.sort((a, b) -> Integer.parseInt(b[0]) - Integer.parseInt(a[0]));
                    StringBuilder sb = new StringBuilder("CPU total " + total + "% | ");
                    for (int i = 0; i < Math.min(8, rows.size()); i++) sb.append(rows.get(i)[1]).append(" ").append(rows.get(i)[0]).append("%, ");
                    sb.append("| MHz ").append(readFrequencies());
                    sb.append(" | RAM free ").append(readMemAvailableMb()).append(" MB, ").append(rss);
                    event(sb.toString());
                }
                previous = current;
                try {
                    Thread.sleep(SAMPLE_SECONDS * 1000);
                }
                catch (InterruptedException e) {
                    break;
                }
            }
        }, "KenshiCpuSampler");
        samplerThread.setDaemon(true);
        samplerThread.setPriority(Thread.MIN_PRIORITY);
        samplerThread.start();
    }

    private static boolean isOwnProcess(File proc) {
        String status = readAll(new File(proc, "status"));
        if (status == null) return false;
        int i = status.indexOf("\nUid:");
        if (i < 0) return false;
        String[] uid = status.substring(i + 5).trim().split("\\s+");
        return uid.length > 0 && uid[0].equals(String.valueOf(Process.myUid()));
    }

    private static long readStatusKb(File proc, String key) {
        String status = readAll(new File(proc, "status"));
        if (status == null) return 0;
        int i = status.indexOf(key);
        if (i < 0) return 0;
        try {
            return Long.parseLong(status.substring(i + key.length()).trim().split("\\s+")[0]);
        }
        catch (Exception e) {
            return 0;
        }
    }

    /** MemAvailable from /proc/meminfo, in MB: how close Android is to killing apps. */
    private static long readMemAvailableMb() {
        String meminfo = readAll(new File("/proc/meminfo"));
        if (meminfo == null) return -1;
        int i = meminfo.indexOf("MemAvailable:");
        if (i < 0) return -1;
        try {
            return Long.parseLong(meminfo.substring(i + 13).trim().split("\\s+")[0]) >> 10;
        }
        catch (Exception e) {
            return -1;
        }
    }

    private static String readFrequencies() {
        StringBuilder sb = new StringBuilder();
        int n = Runtime.getRuntime().availableProcessors();
        for (int i = 0; i < n; i++) {
            String v = readFirstLine(new File("/sys/devices/system/cpu/cpu" + i + "/cpufreq/scaling_cur_freq"));
            String mhz = "?";
            try {
                if (v != null) mhz = String.valueOf(Long.parseLong(v.trim()) / 1000);
            }
            catch (NumberFormatException e) {}
            sb.append(mhz).append(i < n - 1 ? "/" : "");
        }
        return sb.toString();
    }

    private static String readFirstLine(File file) {
        try (java.io.BufferedReader r = new java.io.BufferedReader(new java.io.FileReader(file))) {
            return r.readLine();
        }
        catch (Exception e) {
            return null;
        }
    }

    private static String readAll(File file) {
        try {
            return new String(java.nio.file.Files.readAllBytes(file.toPath()));
        }
        catch (Exception e) {
            return null;
        }
    }

    public static void event(String message) {
        if (!enabled) return;
        String time = new SimpleDateFormat("HH:mm:ss.SSS", Locale.ENGLISH).format(new Date());
        write("session.txt", time + "  " + message + "\n");
    }

    public static synchronized void stop() {
        if (samplerThread != null) {
            samplerThread.interrupt();
            samplerThread = null;
        }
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
