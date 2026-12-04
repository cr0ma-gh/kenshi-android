package com.winlator.kenshi;

/** Native helpers (libwinlator): case-insensitive folders, see kenshi_fs.c. */
public abstract class KenshiNative {
    static {
        System.loadLibrary("winlator");
    }

    /** 1 if the folder is case-insensitive, 0 if not, negative errno on error. */
    public static native int isCasefold(String path);

    /** Makes an empty folder case-insensitive; 0 or negative errno. */
    public static native int setCasefold(String path);

    public static String errnoName(int res) {
        switch (-res) {
            case 1: return "EPERM";
            case 13: return "EACCES";
            case 22: return "EINVAL";
            case 25: return "ENOTTY";
            case 39: return "ENOTEMPTY";
            case 95: return "EOPNOTSUPP";
            default: return "errno " + (-res);
        }
    }
}
