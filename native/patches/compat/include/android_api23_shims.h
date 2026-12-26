#ifndef DVD_AUTHOR_API23_SHIMS_H
#define DVD_AUTHOR_API23_SHIMS_H

#if defined(__ANDROID__) && defined(__LP64__) && (__ANDROID_API__ < 24)
#include <stdio.h>
#include <sys/types.h>
#include <unistd.h>
#ifndef fseeko64
#define fseeko64 fseeko
#endif
#ifndef ftello64
#define ftello64 ftello
#endif
#ifndef get_current_dir_name
#define get_current_dir_name() getcwd(NULL, 0)
#endif
#endif

#endif
