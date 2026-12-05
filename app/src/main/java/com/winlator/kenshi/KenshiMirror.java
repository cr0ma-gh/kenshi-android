package com.winlator.kenshi;

import android.content.Context;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Locale;

/**
 * Android (SELinux) forbids mapping files from shared storage (/storage/emulated/0, a FUSE
 * mount) as executable: Wine then fails to load the game's DLLs (OIS64.dll, MyGUIEngine_x64.dll,
 * PhysXLoader64.dll...) and Kenshi exits right after start.
 *
 * This class builds a "shadow" copy of the install folder in the app's private storage:
 *  - executable files (.exe, .dll, ...) are copied (they are small compared to the game data);
 *  - every other file, and every folder without executables (data, save, mods...), is a
 *    symbolic link to the original, so game data is not duplicated and saves stay in place.
 * The sync is incremental: only binaries whose size or date changed are copied again.
 */
public abstract class KenshiMirror {
    private static final String[] RUNTIME_DLLS = {"mfc100u.dll", "mfc100.dll", "mfcm100u.dll", "mfcm100.dll"};
    private static final String[] BINARY_EXTENSIONS = {".exe", ".dll", ".asi", ".drv", ".ocx", ".ax", ".cpl", ".sys"};

    public interface ProgressListener {
        void onProgress(String fileName, int copied);

        /** Progress of the copy of the "data" folder. */
        default void onDataProgress(long copiedBytes, long totalBytes) {}

        /**
         * Called (on the sync thread) before the first full copy of the "data" folder:
         * return true to copy, false to keep the folder linked.
         */
        default boolean confirmDataCopy(long totalBytes, long freeBytes) { return true; }
    }

    /** Name of the game assets folder that can be copied whole into private storage. */
    private static final String DATA_DIR = "data";
    private static final String DATA_MARKER = ".data_copied";
    private static final String DATA_MARKER_VERSION = "v2";
    private static final long FREE_SPACE_MARGIN = 1024L * 1024 * 1024;

    /** Result message of the last data copy (for a toast), or null. */
    public static String lastDataMessage = null;

    public static File getMirrorDir(Context context) {
        return new File(context.getFilesDir(), "kenshi_game");
    }

    private static boolean isBinary(File file) {
        String name = file.getName().toLowerCase(Locale.ENGLISH);
        for (String ext : BINARY_EXTENSIONS) if (name.endsWith(ext)) return true;
        return false;
    }

    /** Returns the mirror directory, or null on failure. */
    public static File sync(Context context, File srcDir, ProgressListener listener) {
        return sync(context, srcDir, listener, false);
    }

    /**
     * @param copyData also copy the whole "data" folder (game assets) instead of linking it.
     *     Shared storage goes through Android's FUSE daemon: every directory scan Wine makes
     *     for case-insensitive lookups is very slow there, and Kenshi opens tens of thousands
     *     of files while loading. In private storage the same loading is much faster.
     */
    public static File sync(Context context, File srcDir, ProgressListener listener, boolean copyData) {
        lastDataMessage = null;
        File dstDir = getMirrorDir(context);
        try {
            File marker = new File(dstDir, ".kenshi_source");
            String previous = marker.isFile() ? new String(Files.readAllBytes(marker.toPath())).trim() : "";
            if (!previous.equals(srcDir.getAbsolutePath())) {
                deleteRecursive(dstDir);
            }
            if (!dstDir.isDirectory() && !dstDir.mkdirs()) return null;
            Files.write(marker.toPath(), srcDir.getAbsolutePath().getBytes());

            HashMap<File, Boolean> cache = new HashMap<>();
            int[] copied = {0};
            File srcData = KenshiSetup.findFileIgnoreCase(srcDir, DATA_DIR);
            boolean dataCopied = srcData != null && srcData.isDirectory() && syncDataFolder(dstDir, srcData, listener, copyData);
            if (dataCopied) cache.put(srcData, Boolean.TRUE); // never replace the copied folder with a link
            syncDir(srcDir, dstDir, cache, listener, copied, dataCopied ? srcData.getName() : null);
            installRuntimeDlls(context, dstDir, listener);
            return dstDir;
        }
        catch (IOException e) {
            e.printStackTrace();
            return null;
        }
    }

    /**
     * kenshi_x64.exe imports mfc100u.dll (Visual C++ 2010 MFC), which Winlator's vcrun2010
     * component does not ship: without it Wine fails with "mfc100u.dll not found" (c0000135)
     * and the game closes a few seconds after start. The MFC runtime (from Microsoft's
     * VC++ 2010 SP1 x64 redistributable) is placed next to the exe, where Wine looks first.
     * DLLs already present in the user's install folder are left alone.
     */
    private static void installRuntimeDlls(Context context, File dstDir, ProgressListener listener) {
        for (String name : RUNTIME_DLLS) {
            if (new File(dstDir, name).isFile()) continue;
            if (listener != null) listener.onProgress("runtime Visual C++ 2010 (MFC)", 0);
            File tmp = new File(context.getCacheDir(), "kenshi_runtime");
            try {
                deleteRecursive(tmp);
            }
            catch (IOException e) {}
            tmp.mkdirs();
            if (com.winlator.core.TarCompressorUtils.extract(com.winlator.core.TarCompressorUtils.Type.ZSTD, context, "kenshi/mfc100_x64.tzst", tmp)) {
                File[] files = tmp.listFiles();
                if (files != null) {
                    for (File f : files) {
                        File d = new File(dstDir, f.getName());
                        // replace only missing files or our own symlinks, never a DLL shipped with the game
                        if (Files.isSymbolicLink(d.toPath()) || !d.exists()) {
                            d.delete();
                            f.renameTo(d);
                        }
                    }
                }
            }
            try {
                deleteRecursive(tmp);
            }
            catch (IOException e) {}
            return;
        }
    }

    /**
     * Copies (or, with copyData false, un-copies) the "data" folder. The copy is done once and
     * marked complete; later launches don't rescan the shared storage (slow over FUSE).
     * Returns true if the mirror holds a complete real copy of the folder.
     */
    private static boolean syncDataFolder(File dstDir, File srcData, ProgressListener listener, boolean copyData) throws IOException {
        File dstData = new File(dstDir, srcData.getName());
        File marker = new File(dstDir, DATA_MARKER);
        boolean isRealDir = dstData.isDirectory() && !Files.isSymbolicLink(dstData.toPath());

        File copying = new File(dstDir, DATA_MARKER + ".partial");
        if (!copyData) {
            if (isRealDir && (marker.isFile() || copying.isFile())) {
                // free the space taken by a previous copy; syncDir() recreates the link
                deleteRecursive(dstData);
                marker.delete();
                copying.delete();
            }
            return false;
        }
        if (isRealDir && isCompleteCopy(marker)) {
            makeCaseInsensitive(dstDir, dstData, marker, copying);
            return true;
        }
        if (isRealDir && !copying.isFile()) {
            // a real folder that is not (or not reliably) our copy: an older mirror whose "data"
            // held binaries, i.e. a folder of symlinks to shared storage. Remove it (links are
            // not followed) and copy from scratch, otherwise the links would be taken as copies.
            deleteRecursive(dstData);
            marker.delete();
            isRealDir = false;
        }

        ArrayList<File> files = new ArrayList<>();
        long total = listFiles(srcData, files);
        long free = dstDir.getUsableSpace();
        long alreadyCopied = isRealDir ? sizeOf(dstData) : 0;
        if (total - alreadyCopied + FREE_SPACE_MARGIN > free) {
            lastDataMessage = String.format(Locale.ITALIAN, "Spazio insufficiente per copiare i dati di gioco (%.1f GB, liberi %.1f GB): restano collegati, caricamenti lenti", total / 1e9, free / 1e9);
            if (isRealDir && copying.isFile()) { // never leave a half copy in place of the real folder
                deleteRecursive(dstData);
                copying.delete();
            }
            return false;
        }
        if (!isRealDir && listener != null && !listener.confirmDataCopy(total, free)) return false;

        if (Files.isSymbolicLink(dstData.toPath())) Files.delete(dstData.toPath());
        Files.write(copying.toPath(), new byte[0]);
        makeCaseInsensitive(dstDir, dstData, null, copying);
        Path srcRoot = srcData.toPath();
        Path dstRoot = dstData.toPath();
        long done = 0;
        long lastReport = 0;
        for (File f : files) {
            Path rel = srcRoot.relativize(f.toPath());
            File d = dstRoot.resolve(rel).toFile();
            // never write through a link into the user's install folder
            if (Files.isSymbolicLink(d.toPath())) Files.delete(d.toPath());
            if (f.isDirectory()) {
                if (!d.isDirectory() && !d.mkdirs()) throw new IOException("mkdir " + d);
                continue;
            }
            File parent = d.getParentFile();
            if (parent != null && !parent.isDirectory()) parent.mkdirs();
            long size = f.length();
            if (!d.isFile() || d.length() != size) {
                Path tmp = new File(d.getPath() + ".part").toPath();
                Files.copy(f.toPath(), tmp, StandardCopyOption.REPLACE_EXISTING);
                Files.move(tmp, d.toPath(), StandardCopyOption.REPLACE_EXISTING);
                d.setLastModified(f.lastModified());
            }
            done += size;
            if (listener != null && (done - lastReport > 16L * 1024 * 1024 || done == total)) {
                listener.onDataProgress(done, total);
                lastReport = done;
            }
        }
        Files.write(marker.toPath(), (DATA_MARKER_VERSION + " " + total).getBytes());
        copying.delete();
        lastDataMessage = String.format(Locale.ITALIAN, "Dati di gioco copiati in memoria interna (%.1f GB)", total / 1e9);
        return true;
    }

    /** Result of the last attempt to make the data copy case-insensitive (for the debug log). */
    public static String casefoldStatus = "not tried";

    /**
     * Makes the copied data folder case-insensitive (casefold flag, as used by Android for
     * shared storage). Kenshi asks for many files with a different case than on disk; in a
     * case-sensitive folder Wine then reads the whole folder for every such file, which made
     * loading take minutes. The flag can only be set on an empty folder: the files are moved
     * (not copied) into a new casefolded folder, which then replaces the old one.
     */
    private static void makeCaseInsensitive(File dstDir, File dstData, File marker, File copying) throws IOException {
        File tmp = new File(dstDir, DATA_DIR + ".casefold");
        if (tmp.exists()) deleteRecursive(tmp);
        if (dstData.isDirectory() && KenshiNative.isCasefold(dstData.getPath()) == 1) {
            casefoldStatus = "yes";
            return;
        }
        if (!tmp.mkdir()) {
            casefoldStatus = "no (mkdir failed)";
            return;
        }
        int res = KenshiNative.setCasefold(tmp.getPath());
        if (res < 0 || KenshiNative.isCasefold(tmp.getPath()) != 1) {
            casefoldStatus = "not supported (" + (res < 0 ? KenshiNative.errnoName(res) : "flag not kept") + ")";
            deleteRecursive(tmp);
            return;
        }
        if (dstData.isDirectory()) {
            if (marker != null) {
                // if interrupted, the next launch completes the copy from the install folder
                Files.write(copying.toPath(), new byte[0]);
                marker.delete();
            }
            moveTree(dstData, tmp);
            deleteRecursive(dstData); // only names that differ just by case are left
        }
        Files.move(tmp.toPath(), dstData.toPath());
        if (marker != null) {
            Files.write(marker.toPath(), (DATA_MARKER_VERSION + " " + sizeOf(dstData)).getBytes());
            copying.delete();
        }
        casefoldStatus = "yes (converted now)";
    }

    private static void moveTree(File src, File dst) throws IOException {
        File[] files = src.listFiles();
        if (files == null) return;
        for (File f : files) {
            File d = new File(dst, f.getName());
            if (Files.isSymbolicLink(f.toPath())) continue;
            if (f.isDirectory()) {
                if (!d.isDirectory() && !d.mkdir()) throw new IOException("mkdir " + d);
                moveTree(f, d);
            }
            else if (!d.exists() && !f.getName().endsWith(".part")) {
                Files.move(f.toPath(), d.toPath());
            }
        }
    }

    private static boolean isCompleteCopy(File marker) {
        try {
            return marker.isFile() && new String(Files.readAllBytes(marker.toPath())).startsWith(DATA_MARKER_VERSION + " ");
        }
        catch (IOException e) {
            return false;
        }
    }

    /** Collects all files and folders below dir (folders before their content); returns the total size. */
    private static long listFiles(File dir, ArrayList<File> out) {
        long total = 0;
        File[] files = dir.listFiles();
        if (files == null) return 0;
        for (File f : files) {
            out.add(f);
            total += f.isDirectory() ? listFiles(f, out) : f.length();
        }
        return total;
    }

    private static long sizeOf(File dir) {
        long total = 0;
        File[] files = dir.listFiles();
        if (files == null) return 0;
        for (File f : files) total += Files.isSymbolicLink(f.toPath()) ? 0 : (f.isDirectory() ? sizeOf(f) : f.length());
        return total;
    }

    /** True if the mirror holds a complete copy of the game data folder. */
    public static boolean isDataCopied(Context context) {
        return isCompleteCopy(new File(getMirrorDir(context), DATA_MARKER));
    }

    /** Forces the next launch to re-check the copied data against the install folder. */
    public static void invalidateDataCopy(Context context) {
        File mirror = getMirrorDir(context);
        if (new File(mirror, DATA_MARKER).delete()) {
            try {
                Files.write(new File(mirror, DATA_MARKER + ".partial").toPath(), new byte[0]);
            }
            catch (IOException e) {}
        }
    }

    private static boolean containsBinaries(File dir, HashMap<File, Boolean> cache) {
        Boolean cached = cache.get(dir);
        if (cached != null) return cached;
        boolean result = false;
        File[] files = dir.listFiles();
        if (files != null) {
            for (File f : files) {
                if (f.isDirectory() ? containsBinaries(f, cache) : isBinary(f)) {
                    result = true;
                    break;
                }
            }
        }
        cache.put(dir, result);
        return result;
    }

    private static void syncDir(File src, File dst, HashMap<File, Boolean> cache, ProgressListener listener, int[] copied) throws IOException {
        syncDir(src, dst, cache, listener, copied, null);
    }

    private static void syncDir(File src, File dst, HashMap<File, Boolean> cache, ProgressListener listener, int[] copied, String skipName) throws IOException {
        File[] files = src.listFiles();
        if (files == null) return;

        for (File s : files) {
            if (skipName != null && s.getName().equals(skipName)) continue;
            File d = new File(dst, s.getName());
            Path dPath = d.toPath();
            boolean dIsLink = Files.isSymbolicLink(dPath);

            if (s.isDirectory()) {
                if (containsBinaries(s, cache)) {
                    // needs a real folder (with copied binaries inside)
                    if (dIsLink || d.isFile()) Files.delete(dPath);
                    if (!d.isDirectory() && !d.mkdirs()) throw new IOException("mkdir " + d);
                    syncDir(s, d, cache, listener, copied);
                }
                else {
                    if (!dIsLink && d.isDirectory()) continue; // keep an existing real folder (may hold files written by the game)
                    linkTo(s, d, dIsLink);
                }
            }
            else if (isBinary(s)) {
                if (dIsLink) Files.delete(dPath);
                if (!d.isFile() || d.length() != s.length() || d.lastModified() != s.lastModified()) {
                    if (listener != null) listener.onProgress(s.getName(), copied[0]);
                    Files.copy(s.toPath(), dPath, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.COPY_ATTRIBUTES);
                    d.setLastModified(s.lastModified());
                    copied[0]++;
                }
            }
            else {
                if (!dIsLink && d.exists()) continue; // the game replaced the link with its own file: keep it
                linkTo(s, d, dIsLink);
            }
        }
    }

    private static void linkTo(File target, File link, boolean linkExists) throws IOException {
        Path linkPath = link.toPath();
        if (linkExists) {
            if (Files.readSymbolicLink(linkPath).toString().equals(target.getAbsolutePath())) return;
            Files.delete(linkPath);
        }
        Files.createSymbolicLink(linkPath, target.toPath());
    }

    /** Public folder where logs (Wine and the game's own) are exported: Documents/Kenshi. */
    public static File getLogsDir() {
        File dir = new File(android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_DOCUMENTS), "Kenshi");
        if (!dir.isDirectory()) dir.mkdirs();
        return dir;
    }

    /**
     * Files written by the game into the mirror root (logs, crash dumps, configs it re-created)
     * live in private storage: copy them to Documents/Kenshi/game_files so they can be read.
     * Returns the number of exported files.
     */
    /**
     * Copies the game's own logs and crash reports (kenshi.log, Ogre.log, crash dumps...) from
     * the private mirror to Documents/Kenshi/game_files, also from subfolders (not data/mods/save).
     */
    public static int exportGameFiles(Context context) {
        File out = new File(getLogsDir(), "game_files");
        return exportGameFiles(getMirrorDir(context), out, 0);
    }

    private static final String[] EXPORT_SKIP_DIRS = {"data", "mods", "save", "saves", "data.casefold"};

    private static int exportGameFiles(File dir, File out, int depth) {
        File[] files = dir.listFiles();
        if (files == null) return 0;
        int count = 0;
        long recent = System.currentTimeMillis() - 7L * 24 * 3600 * 1000;
        for (File f : files) {
            if (Files.isSymbolicLink(f.toPath()) || f.getName().startsWith(".")) continue;
            String n = f.getName().toLowerCase(Locale.ENGLISH);
            if (f.isDirectory()) {
                boolean skip = depth >= 2;
                for (String d : EXPORT_SKIP_DIRS) if (n.equals(d)) skip = true;
                if (!skip) count += exportGameFiles(f, new File(out, f.getName()), depth + 1);
                continue;
            }
            if (!f.isFile() || isBinary(f) || f.length() > 32L * 1024 * 1024) continue;
            boolean wanted = n.endsWith(".log") || n.endsWith(".txt") || n.endsWith(".dmp") || n.endsWith(".mdmp") || n.endsWith(".cfg") || n.endsWith(".ini");
            if (!wanted || (depth > 0 && f.lastModified() < recent)) continue;
            try {
                if (!out.isDirectory()) out.mkdirs();
                Files.copy(f.toPath(), new File(out, f.getName()).toPath(), StandardCopyOption.REPLACE_EXISTING);
                count++;
            }
            catch (IOException e) {}
        }
        return count;
    }

    private static void deleteRecursive(File file) throws IOException {
        Path path = file.toPath();
        if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) return;
        if (!Files.isSymbolicLink(path) && file.isDirectory()) {
            File[] children = file.listFiles();
            if (children != null) for (File c : children) deleteRecursive(c);
        }
        Files.delete(path);
    }
}
