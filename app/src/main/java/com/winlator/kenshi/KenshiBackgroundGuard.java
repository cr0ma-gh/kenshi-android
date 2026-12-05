package com.winlator.kenshi;

import android.content.Context;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Locale;

/**
 * Kenshi crashes (inside MyGUI) when it builds the title screen while the app is in background.
 * When the game is left running in background during start-up, this watches Kenshi's own
 * kenshi_info.log and calls onTitleScreenComing right before the title screen is built, so the
 * caller can freeze the game until the user comes back.
 */
public class KenshiBackgroundGuard {
    public interface Callback {
        void onTitleScreenComing();
    }

    private static final String[] SKIP_DIRS = {"data", "data.casefold", "mods", "save", "saves"};
    private final File gameDir;
    private final long sessionStart = System.currentTimeMillis();
    private volatile boolean titleScreenReached = false;
    private Thread thread;

    public KenshiBackgroundGuard(Context context) {
        gameDir = KenshiMirror.getMirrorDir(context);
    }

    public boolean isTitleScreenReached() {
        return titleScreenReached;
    }

    /** Starts watching (app went to background). Does nothing once the title screen is up. */
    public synchronized void start(Callback callback) {
        if (titleScreenReached || thread != null) return;
        thread = new Thread(() -> {
            File log = null;
            boolean first = true;
            while (!Thread.currentThread().isInterrupted()) {
                if (log == null || !log.isFile()) log = findLog(gameDir, 0);
                // a log older than this session is the previous run's: ignore it
                if (log != null && log.lastModified() >= sessionStart - 2000) {
                    String text = read(log);
                    if (text.contains("Compositor Setup") || text.contains("Starting Title Screen")) {
                        titleScreenReached = true;
                        if (!first) {
                            KenshiDiagnostics.event("title screen about to be built while in background: freezing the game until you come back");
                            callback.onTitleScreenComing();
                        }
                        break;
                    }
                }
                first = false;
                try {
                    Thread.sleep(80);
                }
                catch (InterruptedException e) {
                    break;
                }
            }
            synchronized (KenshiBackgroundGuard.this) {
                if (thread == Thread.currentThread()) thread = null;
            }
        }, "KenshiBackgroundGuard");
        thread.setDaemon(true);
        thread.start();
    }

    /** Stops watching (app back in foreground). */
    public synchronized void stop() {
        if (thread != null) {
            thread.interrupt();
            thread = null;
        }
    }

    private static String read(File file) {
        try {
            if (file.length() > 1024 * 1024) return "";
            return new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
        }
        catch (Exception e) {
            return "";
        }
    }

    private static File findLog(File dir, int depth) {
        File f = new File(dir, "kenshi_info.log");
        if (f.isFile()) return f;
        if (depth >= 2) return null;
        File[] children = dir.listFiles();
        if (children == null) return null;
        for (File c : children) {
            if (!c.isDirectory()) continue;
            String n = c.getName().toLowerCase(Locale.ENGLISH);
            boolean skip = false;
            for (String s : SKIP_DIRS) if (n.equals(s)) skip = true;
            if (skip) continue;
            File found = findLog(c, depth + 1);
            if (found != null) return found;
        }
        return null;
    }
}
