package com.winlator.kenshi;

import com.winlator.core.FileUtils;

import java.io.File;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Adjusts Kenshi's OGRE render configuration (kenshi.cfg in the install folder).
 * Only keys that already exist are modified, a one-time backup is kept as kenshi.cfg.forgotten.bak.
 *  - "Video Mode"  -> resolution of the Wine virtual desktop (only the WxH numbers are replaced)
 *  - "Full Screen" -> Yes (the window then covers the whole virtual desktop)
 *  - "VSync"       -> No  (frame pacing is done by DXVK's frame limiter, VSync adds input lag)
 * If kenshi.cfg does not exist yet, run the original Kenshi launcher once from the app.
 */
public abstract class KenshiCfg {
    private static final Pattern RES = Pattern.compile("(\\d+)\\s*x\\s*(\\d+)");

    public static File find(File kenshiDir) {
        return KenshiSetup.findFileIgnoreCase(kenshiDir, "kenshi.cfg");
    }

    public static boolean patch(File kenshiDir, int width, int height) {
        File cfg = find(kenshiDir);
        if (cfg == null || !cfg.isFile()) return false;
        String content = FileUtils.readString(cfg);
        if (content == null || content.isEmpty()) return false;

        File backup = new File(cfg.getParentFile(), cfg.getName() + ".forgotten.bak");
        if (!backup.exists()) FileUtils.copy(cfg, backup);

        String newline = content.contains("\r\n") ? "\r\n" : "\n";
        String[] lines = content.split("\r?\n", -1);
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            int eq = line.indexOf('=');
            if (eq > 0 && !line.trim().startsWith("#")) {
                String key = line.substring(0, eq).trim();
                String value = line.substring(eq + 1);
                if (key.equalsIgnoreCase("Video Mode")) {
                    Matcher m = RES.matcher(value);
                    if (m.find()) {
                        value = value.substring(0, m.start()) + width + " x " + height + value.substring(m.end());
                    }
                    line = line.substring(0, eq + 1) + value;
                }
                else if (key.equalsIgnoreCase("Full Screen")) {
                    line = line.substring(0, eq + 1) + "Yes";
                }
                else if (key.equalsIgnoreCase("VSync")) {
                    line = line.substring(0, eq + 1) + "No";
                }
            }
            out.append(line);
            if (i < lines.length - 1) out.append(newline);
        }

        String result = out.toString();
        if (result.equals(content)) return true;
        return FileUtils.writeString(cfg, result);
    }

    public static boolean restoreBackup(File kenshiDir) {
        File cfg = find(kenshiDir);
        if (cfg == null) return false;
        File backup = new File(cfg.getParentFile(), cfg.getName() + ".forgotten.bak");
        return backup.isFile() && FileUtils.copy(backup, cfg);
    }
}
