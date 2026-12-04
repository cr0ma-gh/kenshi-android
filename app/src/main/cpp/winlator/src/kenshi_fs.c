// Kenshi launcher helpers: case-insensitive (casefold) folders on the app's own storage.
// Wine looks up a file with the exact name first; if the case differs it reads the whole
// directory to compare names case-insensitively. Kenshi asks for thousands of files with a
// different case than on disk, so loading spent minutes rescanning big folders. In a
// casefolded directory (f2fs/ext4 feature used by Android for shared storage) the exact-name
// lookup already succeeds.
#include <jni.h>
#include <errno.h>
#include <fcntl.h>
#include <unistd.h>
#include <sys/ioctl.h>
#include <linux/fs.h>

#ifndef FS_CASEFOLD_FL
#define FS_CASEFOLD_FL 0x40000000
#endif

static int getFlags(const char* path, int* fd, int* flags) {
    *fd = open(path, O_RDONLY | O_DIRECTORY | O_CLOEXEC);
    if (*fd < 0) return -errno;
    if (ioctl(*fd, FS_IOC_GETFLAGS, flags) < 0) {
        int err = -errno;
        close(*fd);
        return err;
    }
    return 0;
}

// returns 1 if casefolded, 0 if not, negative errno on error
JNIEXPORT jint JNICALL
Java_com_winlator_kenshi_KenshiNative_isCasefold(JNIEnv* env, jclass clazz, jstring jpath) {
    const char* path = (*env)->GetStringUTFChars(env, jpath, NULL);
    int fd, flags = 0;
    int res = getFlags(path, &fd, &flags);
    (*env)->ReleaseStringUTFChars(env, jpath, path);
    if (res < 0) return res;
    close(fd);
    return (flags & FS_CASEFOLD_FL) ? 1 : 0;
}

// sets the casefold flag on an empty directory; returns 0 or negative errno
JNIEXPORT jint JNICALL
Java_com_winlator_kenshi_KenshiNative_setCasefold(JNIEnv* env, jclass clazz, jstring jpath) {
    const char* path = (*env)->GetStringUTFChars(env, jpath, NULL);
    int fd, flags = 0;
    int res = getFlags(path, &fd, &flags);
    (*env)->ReleaseStringUTFChars(env, jpath, path);
    if (res < 0) return res;
    if (!(flags & FS_CASEFOLD_FL)) {
        flags |= FS_CASEFOLD_FL;
        if (ioctl(fd, FS_IOC_SETFLAGS, &flags) < 0) res = -errno;
    }
    close(fd);
    return res;
}
