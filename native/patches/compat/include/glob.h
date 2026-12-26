#ifndef DVD_AUTHOR_COMPAT_GLOB_H
#define DVD_AUTHOR_COMPAT_GLOB_H

#include_next <glob.h>

#if defined(__ANDROID__) && (__ANDROID_API__ < 28)
#ifdef __cplusplus
extern "C" {
#endif

int glob(const char *pattern, int flags, int (*errfunc)(const char *epath, int eerrno), glob_t *pglob);
void globfree(glob_t *pglob);

#ifdef __cplusplus
}
#endif
#endif

#endif
