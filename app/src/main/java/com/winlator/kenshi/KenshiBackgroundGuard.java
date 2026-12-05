package com.winlator.kenshi;

import android.content.Context;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Locale;

/**
 * Kenshi crashes (inside MyGUI, when it builds the title screen) if it got mouse input during
 * its start-up (its own launcher screen and the loading). This watches Kenshi's kenshi_info.log
 * so touch input can be held back until the title screen is up.
 */
public class KenshiBackgroundGuard {
    public interface Callback {
        void onInputAllowed(boolean allowed);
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

    /**
     * Watches kenshi_info.log from the start of the session and calls callback once, when the
     * title screen is reached (or after a timeout if the log can't be read).
     */
    public synchronized void watch(Callback callback) {
        if (thread != null) return;
        thread = new Thread(() -> {
            File log = null;
            long begin = System.currentTimeMillis();
            String reason = null;
            boolean locked = false;
            while (!Thread.currentThread().isInterrupted()) {
                if (log == null || !log.isFile()) log = findLog(gameDir, 0);
                // a log older than this session is the previous run's: ignore it
                if (log != null && log.lastModified() >= sessionStart - 2000) {
                    String text = read(log);
                    if (text.contains("Starting Title Screen")) { reason = "title screen reached"; break; }
                    // Kenshi's own launcher (and the Steam message box before it) need the mouse;
                    // from "Launching game" to the title screen, input is held back
                    if (!locked && text.contains("Launching game")) {
                        locked = true;
                        KenshiDiagnostics.event("Kenshi launcher done: touch input held back until the title screen");
                        callback.onInputAllowed(false);
                    }
                }
                long elapsed = System.currentTimeMillis() - begin;
                if (log == null && elapsed > 30000) { reason = "kenshi_info.log not found, giving up"; break; }
                if (elapsed > 240000) { reason = "title screen not seen after 4 minutes, giving up"; break; }
                try {
                    Thread.sleep(100);
                }
                catch (InterruptedException e) {
                    return;
                }
            }
            if (reason == null) return;
            if (!locked) callback.onInputAllowed(false);
            // the line is written a moment before the title screen is actually built
            try {
                Thread.sleep(3000);
            }
            catch (InterruptedException e) {
                return;
            }
            titleScreenReached = true;
            KenshiDiagnostics.event(reason + ": touch input to the game enabled");
            callback.onInputAllowed(true);
        }, "KenshiTitleWatcher");
        thread.setDaemon(true);
        thread.start();
    }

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
