#ifndef DVD_AUTHOR_COMPAT_LANGINFO_H
#define DVD_AUTHOR_COMPAT_LANGINFO_H

#include_next <langinfo.h>

#if defined(__ANDROID__) && (__ANDROID_API__ < 26)
#ifdef __cplusplus
extern "C" {
#endif

char *nl_langinfo(nl_item item);

#ifdef __cplusplus
}
#endif
#endif

#endif
