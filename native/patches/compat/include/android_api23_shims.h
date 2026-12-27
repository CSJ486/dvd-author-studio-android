#ifndef DVD_AUTHOR_API23_SHIMS_H
#define DVD_AUTHOR_API23_SHIMS_H

#if defined(__ANDROID__)
#include <stdio.h>
#include <sys/types.h>
#include <unistd.h>

#if defined(__LP64__)
#ifndef fseeko64
#define fseeko64 fseeko
#endif
#ifndef ftello64
#define ftello64 ftello
#endif
#elif defined(__ANDROID_API__) && (__ANDROID_API__ < 24)
#ifdef __cplusplus
extern "C" {
#endif
int dvd_compat_fseeko64(FILE *fp, off64_t offset, int whence);
off64_t dvd_compat_ftello64(FILE *fp);
#ifdef __cplusplus
}
#endif
#if defined(__USE_FILE_OFFSET64)
#ifndef fseeko
#define fseeko dvd_compat_fseeko64
#endif
#ifndef ftello
#define ftello dvd_compat_ftello64
#endif
#ifndef fseeko64
#define fseeko64 dvd_compat_fseeko64
#endif
#ifndef ftello64
#define ftello64 dvd_compat_ftello64
#endif
#endif
#endif

#ifndef get_current_dir_name
#define get_current_dir_name() getcwd(NULL, 0)
#endif
#endif

#endif
