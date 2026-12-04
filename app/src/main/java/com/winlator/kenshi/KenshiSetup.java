package com.winlator.kenshi;

import android.content.Context;
import android.net.Uri;
import android.os.Environment;
import android.provider.DocumentsContract;

import com.winlator.container.Container;
import com.winlator.container.ContainerManager;
import com.winlator.container.GraphicsDrivers;
import com.winlator.core.AppUtils;
import com.winlator.core.Callback;
import com.winlator.core.DefaultVersion;
import com.winlator.core.EnvVars;
import com.winlator.core.FileUtils;
import com.winlator.core.GPUHelper;
import com.winlator.core.KeyValueSet;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;
import java.util.Locale;

/** Creates and configures the single Wine container used to run Kenshi. */
public abstract class KenshiSetup {
    public static final String CONTAINER_NAME = "Kenshi";
    public static final String KENSHI_EXE = "kenshi_x64.exe";
    public static final String WINCOMPONENTS = "direct3d=1,directsound=1,directmusic=0,directshow=0,directplay=0,xaudio=1,vcrun2005=0,vcrun2010=1,wmdecoder=0";

    /** Base environment for Kenshi: esync, mesa tweaks, no Wine debug noise. */
    public static final String BASE_ENV_VARS = "ZINK_DESCRIPTORS=lazy ZINK_DEBUG=compact MESA_SHADER_CACHE_DISABLE=false " +
        "MESA_SHADER_CACHE_MAX_SIZE=512MB mesa_glthread=true WINEESYNC=1 TU_DEBUG=noconform DXVK_HUD=0";

    // ---- install folder ------------------------------------------------------------------

    /** Converts a SAF tree URI (ACTION_OPEN_DOCUMENT_TREE) to a real file system path. */
    public static String treeUriToPath(Uri uri) {
        if (uri == null) return null;
        String docId;
        try {
            docId = DocumentsContract.getTreeDocumentId(uri);
        }
        catch (Exception e) {
            return null;
        }
        String[] parts = docId.split(":", 2);
        String volume = parts[0];
        String rel = parts.length > 1 ? parts[1] : "";
        String base;
        if (volume.equalsIgnoreCase("primary")) {
            base = Environment.getExternalStorageDirectory().getPath();
        }
        else if (volume.equalsIgnoreCase("home")) {
            base = Environment.getExternalStorageDirectory().getPath() + "/Documents";
        }
        else if (volume.startsWith("raw") || docId.startsWith("/")) {
            return parts.length > 1 ? parts[1] : docId;
        }
        else base = "/storage/" + volume;
        return rel.isEmpty() ? base : base + "/" + rel;
    }

    public static File findFileIgnoreCase(File dir, String name) {
        File[] files = dir != null ? dir.listFiles() : null;
        if (files == null) return null;
        for (File f : files) if (f.getName().equalsIgnoreCase(name)) return f;
        return null;
    }

    /** kenshi_x64.exe (Steam/standalone) or kenshi_GOG_x64.exe (GOG) or any kenshi*x64*.exe. */
    public static File findKenshiExe(String dir) {
        if (dir == null || dir.isEmpty()) return null;
        File exe = findFileIgnoreCase(new File(dir), KENSHI_EXE);
        if (exe != null) return exe;
        exe = findFileIgnoreCase(new File(dir), "kenshi_GOG_x64.exe");
        if (exe != null) return exe;
        for (File f : listExes(dir)) {
            String n = f.getName().toLowerCase(Locale.ENGLISH);
            if (n.startsWith("kenshi") && n.contains("x64")) return f;
        }
        return null;
    }

    /** All .exe files in the install folder, launcher-like ones first. */
    public static ArrayList<File> listExes(String dir) {
        ArrayList<File> result = new ArrayList<>();
        File[] files = dir != null && !dir.isEmpty() ? new File(dir).listFiles() : null;
        if (files == null) return result;
        for (File f : files) {
            if (f.isFile() && f.getName().toLowerCase(Locale.ENGLISH).endsWith(".exe")) result.add(f);
        }
        result.sort((a, b) -> {
            boolean la = a.getName().toLowerCase(Locale.ENGLISH).contains("launcher");
            boolean lb = b.getName().toLowerCase(Locale.ENGLISH).contains("launcher");
            if (la != lb) return la ? -1 : 1;
            return a.getName().compareToIgnoreCase(b.getName());
        });
        return result;
    }

    public static boolean looksLikeSteamCopy(String dir) {
        return findFileIgnoreCase(new File(dir), "steam_api64.dll") != null;
    }

    // ---- hardware --------------------------------------------------------------------------

    public static boolean isAdreno(Context context) {
        return GPUHelper.getAdrenoModelId(context) > 0;
    }

    /**
     * Big cores = cores whose max frequency is above the lowest one. On a Pixel 9 (Tensor G4)
     * this gives cpu4-7 (3x Cortex-A720 + 1x Cortex-X4), skipping the 4 little A520 cores.
     */
    public static String getBigCoresList() {
        int n = Runtime.getRuntime().availableProcessors();
        long[] freqs = new long[n];
        long min = Long.MAX_VALUE;
        for (int i = 0; i < n; i++) {
            String s = FileUtils.readString(new File("/sys/devices/system/cpu/cpu" + i + "/cpufreq/cpuinfo_max_freq"));
            try {
                freqs[i] = s != null ? Long.parseLong(s.trim()) : 0;
            }
            catch (NumberFormatException e) {
                freqs[i] = 0;
            }
            if (freqs[i] > 0) min = Math.min(min, freqs[i]);
        }
        ArrayList<String> list = new ArrayList<>();
        for (int i = 0; i < n; i++) if (freqs[i] > min) list.add(String.valueOf(i));
        if (list.size() < 2) return Container.getFallbackCPUList();
        return String.join(",", list);
    }

    // ---- container -------------------------------------------------------------------------

    public static Container findContainer(ContainerManager manager, KenshiSettings settings) {
        Container container = manager.getContainerById(settings.getContainerId());
        if (container == null) {
            for (Container c : manager.getContainers()) {
                if (CONTAINER_NAME.equals(c.getName())) {
                    container = c;
                    settings.setContainerId(c.id);
                    break;
                }
            }
        }
        return container;
    }

    public static void createContainer(Context context, ContainerManager manager, KenshiSettings settings, Callback<Container> callback) {
        try {
            JSONObject data = new JSONObject();
            data.put("name", CONTAINER_NAME);
            data.put("screenSize", settings.getResolution());
            data.put("envVars", BASE_ENV_VARS);
            data.put("graphicsDriver", GraphicsDrivers.getDefaultDriver(context));
            data.put("dxwrapper", "dxvk");
            data.put("audioDriver", settings.getAudioDriver());
            data.put("wincomponents", WINCOMPONENTS);
            data.put("drives", buildDrives(KenshiMirror.getMirrorDir(context).getPath()));
            data.put("hudMode", Integer.parseInt(settings.getHudMode()));
            data.put("startupSelection", Container.STARTUP_SELECTION_AGGRESSIVE);
            data.put("box64Preset", settings.getBox64Preset());
            manager.createContainerAsync(data, (container) -> {
                if (container != null) {
                    settings.setContainerId(container.id);
                    applySettings(context, container, settings, KenshiMirror.getMirrorDir(context));
                }
                callback.call(container);
            });
        }
        catch (JSONException e) {
            callback.call(null);
        }
    }

    private static String buildDrives(String kenshiDir) {
        String drives = "";
        if (kenshiDir != null && !kenshiDir.isEmpty()) drives += "K:" + kenshiDir;
        drives += "D:" + AppUtils.DIRECTORY_DOWNLOADS;
        return drives;
    }

    public static String resolveRenderer(Context context, KenshiSettings settings) {
        String r = settings.getRenderer();
        if (r.equals(KenshiSettings.RENDERER_AUTO)) {
            r = isAdreno(context) ? KenshiSettings.RENDERER_DXVK_TURNIP : KenshiSettings.RENDERER_DXVK_VORTEK;
        }
        return r;
    }

    /** Writes every launcher setting into the container before launching. */
    /** @param gameDir the folder Wine sees as K: (the private mirror of the install folder) */
    public static void applySettings(Context context, Container container, KenshiSettings settings, File gameDir) {
        container.setName(CONTAINER_NAME);
        container.setScreenSize(settings.getResolution());
        container.setDrives(buildDrives(gameDir.getPath()));
        container.setAudioDriver(settings.getAudioDriver());
        container.setBox64Preset(settings.getBox64Preset());
        container.setHUDMode((byte)Integer.parseInt(settings.getHudMode()));
        container.setWinComponents(WINCOMPONENTS);
        container.setStartupSelection(Container.STARTUP_SELECTION_AGGRESSIVE);

        String renderer = resolveRenderer(context, settings);
        String fps = settings.getFpsLimit();
        boolean dxvk = renderer.startsWith("dxvk");

        switch (renderer) {
            case KenshiSettings.RENDERER_DXVK_TURNIP:
                container.setGraphicsDriver(GraphicsDrivers.TURNIP + "," + GraphicsDrivers.ZINK);
                break;
            case KenshiSettings.RENDERER_WINED3D_ZINK:
                container.setGraphicsDriver(GraphicsDrivers.VORTEK + "," + GraphicsDrivers.ZINK);
                break;
            default:
                container.setGraphicsDriver(GraphicsDrivers.VORTEK + "," + GraphicsDrivers.GLADIO);
                break;
        }
        // Vortek: no disk cache of decoded BC textures. Kenshi has hundreds of 1024-2048px
        // textures: each would be written uncompressed (4-16 MB) into a 256 MB cache that keeps
        // evicting itself, gigabytes of writes per load for no gain (decoding is as fast as reading).
        container.setGraphicsDriverConfig("imageCacheSize=0|");
        FileUtils.delete(new File(context.getCacheDir(), "vortek"));

        KenshiValueSet dxConfig = new KenshiValueSet();
        if (dxvk) {
            container.setDXWrapper("dxvk");
            String version = settings.getDXVKVersion();
            if (version.equals(KenshiSettings.DXVK_AUTO)) {
                version = DefaultVersion.DXVK(renderer.equals(KenshiSettings.RENDERER_DXVK_TURNIP) ? GraphicsDrivers.TURNIP : GraphicsDrivers.VORTEK);
            }
            dxConfig.put("version", version);
            if (!fps.equals("0")) dxConfig.put("framerate", fps);
        }
        else {
            container.setDXWrapper("wined3d");
            dxConfig.put("version", DefaultVersion.WINED3D);
        }
        container.setDXWrapperConfig(dxConfig.toString());

        EnvVars envVars = new EnvVars(BASE_ENV_VARS);
        // Box64 DynaCache: keeps translated code on disk -> far less stutter from the 2nd launch on.
        envVars.put("BOX64_DYNACACHE", settings.isDynaCache() ? "1" : "0");
        File dynaCacheDir = new File(context.getFilesDir(), "box64_dynacache");
        dynaCacheDir.mkdirs();
        envVars.put("BOX64_DYNACACHE_FOLDER", dynaCacheDir.getPath());
        // with the debug log on, DXVK reports its errors (device/swapchain creation...) in wine_log.txt
        if (settings.isDebugLog()) envVars.put("DXVK_LOG_LEVEL", "info");
        String extra = settings.getExtraEnvVars();
        if (!extra.isEmpty()) envVars.putAll(extra);
        container.setEnvVars(envVars.toString());

        String cpus = settings.isBigCoresOnly() ? getBigCoresList() : null;
        container.setCPUList(cpus);
        container.setCPUListWoW64(cpus);
        container.saveData();

        applyDebugLog(context, settings.isDebugLog());
        applyBackground(context, settings.isKeepInBackground());

        if (settings.isPatchKenshiCfg()) {
            String[] res = settings.getResolution().split("x");
            KenshiCfg.patch(gameDir, Integer.parseInt(res[0]), Integer.parseInt(res[1]));
        }
    }

    /**
     * Winlator's "background protection": a foreground service keeps the process alive while
     * the game is in the background (Wine processes are paused, so it uses no CPU). Without it
     * Android kills the app (Kenshi takes several GB of RAM) and the game is lost.
     * The wake lock (only while the screen is off) avoids problems when unlocking the phone.
     */
    private static void applyBackground(Context context, boolean enabled) {
        androidx.preference.PreferenceManager.getDefaultSharedPreferences(context).edit()
            .putBoolean("enable_background_protection", enabled)
            .putBoolean("enable_background_wakelock", enabled)
            .apply();
    }

    /** Winlator's own log switches: Wine + Box64 output saved to Documents/Kenshi/wine_log.txt. */
    private static void applyDebugLog(Context context, boolean enabled) {
        android.content.SharedPreferences.Editor editor = androidx.preference.PreferenceManager.getDefaultSharedPreferences(context).edit();
        editor.putBoolean("enable_wine_debug", enabled);
        editor.putString("wine_debug_channels", "err,warn,fixme,seh,loaddll");
        editor.putInt("box64_logs", enabled ? 1 : 0);
        editor.putBoolean("save_logs_to_file", enabled);
        editor.putString("log_file", new File(KenshiMirror.getLogsDir(), "wine_log.txt").getPath());
        editor.apply();
    }

    /** Small helper to build "key=value,key=value" strings understood by {@link KeyValueSet}. */
    private static class KenshiValueSet {
        private final StringBuilder sb = new StringBuilder();

        void put(String key, String value) {
            if (sb.length() > 0) sb.append(",");
            sb.append(key).append("=").append(value);
        }

        @Override
        public String toString() {
            return sb.toString();
        }
    }
}
