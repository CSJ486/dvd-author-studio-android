#ifndef DVD_AUTHOR_COMPAT_ICONV_H
#define DVD_AUTHOR_COMPAT_ICONV_H

#include_next <iconv.h>

#if defined(__ANDROID__) && (__ANDROID_API__ < 28)
#include <stddef.h>
#ifdef __cplusplus
extern "C" {
#endif

iconv_t iconv_open(const char *tocode, const char *fromcode);
size_t iconv(iconv_t cd, char **inbuf, size_t *inbytesleft, char **outbuf, size_t *outbytesleft);
int iconv_close(iconv_t cd);

#ifdef __cplusplus
}
#endif
#endif

#endif
