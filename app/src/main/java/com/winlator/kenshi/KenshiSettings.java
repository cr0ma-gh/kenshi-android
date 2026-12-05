package com.winlator.kenshi;

import android.content.Context;
import android.content.SharedPreferences;

/** All the user-facing settings of the Kenshi launcher, persisted in SharedPreferences. */
public class KenshiSettings {
    public static final String[] RESOLUTIONS = {"1280x720", "960x540", "1600x900", "1920x1080", "1024x768"};
    public static final String[] FPS_LIMITS = {"30", "0", "20", "25", "40", "60"}; // 0 = unlimited

    // renderer identifiers
    public static final String RENDERER_AUTO = "auto";
    public static final String RENDERER_DXVK_VORTEK = "dxvk_vortek";
    public static final String RENDERER_DXVK_TURNIP = "dxvk_turnip";
    public static final String RENDERER_WINED3D_GLADIO = "wined3d_gladio";
    public static final String RENDERER_WINED3D_ZINK = "wined3d_zink";
    public static final String[] RENDERERS = {RENDERER_AUTO, RENDERER_DXVK_VORTEK, RENDERER_WINED3D_GLADIO, RENDERER_WINED3D_ZINK, RENDERER_DXVK_TURNIP};

    public static final String DXVK_AUTO = "auto";
    public static final String[] DXVK_VERSIONS = {DXVK_AUTO, "2.4.1", "1.10.3"};

    public static final String[] BOX64_PRESETS = {"PERFORMANCE", "KENSHI_TURBO", "INTERMEDIATE", "CONSERVATIVE", "STABILITY"};
    public static final String[] AUDIO_DRIVERS = {"alsa", "pulseaudio"};
    public static final String[] HUD_MODES = {"0", "1", "2"}; // disabled, simple, full

    private final SharedPreferences prefs;

    public KenshiSettings(Context context) {
        prefs = context.getSharedPreferences("kenshi", Context.MODE_PRIVATE);
    }

    public SharedPreferences getPreferences() {
        return prefs;
    }

    private String str(String key, String def) { return prefs.getString(key, def); }
    private boolean bool(String key, boolean def) { return prefs.getBoolean(key, def); }
    private void put(String key, String value) { prefs.edit().putString(key, value).apply(); }
    private void put(String key, boolean value) { prefs.edit().putBoolean(key, value).apply(); }

    public String getKenshiDir() { return str("kenshi_dir", ""); }
    public void setKenshiDir(String dir) { put("kenshi_dir", dir); }

    public int getContainerId() { return prefs.getInt("container_id", 0); }
    public void setContainerId(int id) { prefs.edit().putInt("container_id", id).apply(); }

    public String getResolution() { return str("resolution", RESOLUTIONS[0]); }
    public void setResolution(String v) { put("resolution", v); }

    public String getRenderer() { return str("renderer", RENDERER_AUTO); }
    public void setRenderer(String v) { put("renderer", v); }

    public String getDXVKVersion() { return str("dxvk_version", DXVK_AUTO); }
    public void setDXVKVersion(String v) { put("dxvk_version", v); }

    public String getFpsLimit() { return str("fps_limit", FPS_LIMITS[0]); }
    public void setFpsLimit(String v) { put("fps_limit", v); }

    public String getBox64Preset() { return str("box64_preset", BOX64_PRESETS[0]); }
    public void setBox64Preset(String v) { put("box64_preset", v); }

    public String getAudioDriver() { return str("audio_driver", AUDIO_DRIVERS[0]); }
    public void setAudioDriver(String v) { put("audio_driver", v); }

    public String getHudMode() { return str("hud_mode", "1"); }
    public void setHudMode(String v) { put("hud_mode", v); }

    public boolean isBigCoresOnly() { return bool("big_cores_only", true); }
    public void setBigCoresOnly(boolean v) { put("big_cores_only", v); }

    public boolean isDynaCache() { return bool("dynacache", true); }
    public void setDynaCache(boolean v) { put("dynacache", v); }

    public boolean isPatchKenshiCfg() { return bool("patch_kenshi_cfg", true); }
    public void setPatchKenshiCfg(boolean v) { put("patch_kenshi_cfg", v); }

    public boolean isForceFullscreen() { return bool("force_fullscreen", true); }
    public void setForceFullscreen(boolean v) { put("force_fullscreen", v); }

    public boolean isShowOverlay() { return bool("show_overlay", true); }
    public void setShowOverlay(boolean v) { put("show_overlay", v); }

    public float getOverlayOpacity() { return prefs.getFloat("overlay_opacity", 0.55f); }
    public void setOverlayOpacity(float v) { prefs.edit().putFloat("overlay_opacity", v).apply(); }

    /** Keep the session alive (paused) when the app goes to the background. */
    public boolean isKeepInBackground() { return bool("keep_in_background", true); }
    public void setKeepInBackground(boolean v) { put("keep_in_background", v); }

    /** Keep the game running (not paused) in the background, e.g. to let it load. */
    public boolean isRunInBackground() { return bool("run_in_background", true); }
    public void setRunInBackground(boolean v) { put("run_in_background", v); }
    public boolean isAutoPip() { return bool("auto_pip", false); }
    public void setAutoPip(boolean v) { put("auto_pip", v); }
    public boolean isMuteInBackground() { return bool("mute_in_background", true); }
    public void setMuteInBackground(boolean v) { put("mute_in_background", v); }

    public float getCameraSensitivity() { return prefs.getFloat("camera_sensitivity", 1.0f); }
    public void setCameraSensitivity(float v) { prefs.edit().putFloat("camera_sensitivity", v).apply(); }

    public boolean isInvertCameraY() { return bool("invert_camera_y", false); }
    public void setInvertCameraY(boolean v) { put("invert_camera_y", v); }

    public float getOverlayScale() { return prefs.getFloat("overlay_scale", 1.0f); }
    public void setOverlayScale(float v) { prefs.edit().putFloat("overlay_scale", v).apply(); }

    /** Copy the "data" folder into private storage (much faster loading than shared storage). */
    public boolean isCopyData() { return bool("copy_data", true); }
    public void setCopyData(boolean v) { put("copy_data", v); }

    public boolean isDebugLog() { return bool("debug_log", false); }
    public void setDebugLog(boolean v) { put("debug_log", v); }

    public String getExtraEnvVars() { return str("extra_env_vars", ""); }
    public void setExtraEnvVars(String v) { put("extra_env_vars", v != null ? v.trim() : ""); }
}
