package com.winlator.kenshi;

import android.content.Context;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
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
    private static final String[] BINARY_EXTENSIONS = {".exe", ".dll", ".asi", ".drv", ".ocx", ".ax", ".cpl", ".sys"};

    public interface ProgressListener {
        void onProgress(String fileName, int copied);
    }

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
            syncDir(srcDir, dstDir, cache, listener, copied);
            return dstDir;
        }
        catch (IOException e) {
            e.printStackTrace();
            return null;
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
        File[] files = src.listFiles();
        if (files == null) return;

        for (File s : files) {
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
