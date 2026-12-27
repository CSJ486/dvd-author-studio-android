#ifndef _GNU_SOURCE
#define _GNU_SOURCE
#endif
#include <ctype.h>
#include <dirent.h>
#include <errno.h>
#include <fnmatch.h>
#include <glob.h>
#include <iconv.h>
#include <langinfo.h>
#include <limits.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <strings.h>
#include <sys/stat.h>
#include <unistd.h>

#if defined(__ANDROID__) && !defined(__LP64__) && (__ANDROID_API__ < 24)
int dvd_compat_fseeko64(FILE *fp, off64_t offset, int whence) {
    if (!fp) {
        errno = EINVAL;
        return -1;
    }
    if (whence == SEEK_SET && offset >= 0 && offset <= (off64_t)LONG_MAX) {
        if (fflush(fp) != 0) {
            return -1;
        }
        return fseek(fp, (long)offset, SEEK_SET);
    }
    int fd = fileno(fp);
    if (fd < 0) {
        return -1;
    }
    if (fflush(fp) != 0) {
        return -1;
    }
    off64_t res = lseek64(fd, offset, whence);
    return (res == (off64_t)-1) ? -1 : 0;
}

off64_t dvd_compat_ftello64(FILE *fp) {
    if (!fp) {
        errno = EINVAL;
        return (off64_t)-1;
    }
    int saved_errno = errno;
    long pos = ftell(fp);
    if (pos >= 0) {
        return (off64_t)pos;
    }
    if (errno != EOVERFLOW) {
        return (off64_t)-1;
    }
    errno = saved_errno;
    int fd = fileno(fp);
    if (fd < 0) {
        return (off64_t)-1;
    }
    if (fflush(fp) != 0) {
        return (off64_t)-1;
    }
    return lseek64(fd, 0, SEEK_CUR);
}
#endif


#if defined(__ANDROID__) && (__ANDROID_API__ < 26)
static char kCompatUtf8[] = "UTF-8";
static char kCompatEmpty[] = "";

char *nl_langinfo(nl_item item) {
    switch (item) {
        case CODESET:
            return kCompatUtf8;
        default:
            return kCompatEmpty;
    }
}

int getsubopt(char **optionp, char *const *tokens, char **valuep) {
    if (!optionp || !*optionp || **optionp == '\0') {
        if (valuep) {
            *valuep = NULL;
        }
        return -1;
    }

    char *name = *optionp;
    char *endp = name;
    while (*endp != '\0' && *endp != ',') {
        endp++;
    }

    char *eq = (char *)memchr(name, '=', (size_t)(endp - name));
    size_t name_len = eq ? (size_t)(eq - name) : (size_t)(endp - name);
    int has_more = (*endp == ',');
    *endp = '\0';
    *optionp = has_more ? (endp + 1) : endp;

    if (tokens) {
        for (int i = 0; tokens[i] != NULL; ++i) {
            if (strncmp(tokens[i], name, name_len) == 0 && tokens[i][name_len] == '\0') {
                if (valuep) {
                    *valuep = eq ? (eq + 1) : NULL;
                }
                return i;
            }
        }
    }

    if (valuep) {
        *valuep = name;
    }
    return -1;
}
#endif

#if defined(__ANDROID__) && (__ANDROID_API__ < 28)

typedef enum {
    ENC_INVALID = 0,
    ENC_UTF8,
    ENC_ASCII,
    ENC_LATIN1,
    ENC_UTF16BE,
    ENC_UTF16LE
} compat_enc_t;

typedef struct {
    compat_enc_t from;
    compat_enc_t to;
    int ignore_errors;
} compat_iconv_desc_t;

static void normalize_enc_name(const char *src, char *dst, size_t dst_cap, int *ignore_out) {
    size_t j = 0;
    if (!src) {
        dst[0] = '\0';
        return;
    }
    const char *slash = strstr(src, "//");
    if (slash && ignore_out) {
        if (strcasestr(slash, "IGNORE") != NULL || strcasestr(slash, "TRANSLIT") != NULL) {
            *ignore_out = 1;
        }
    }
    for (size_t i = 0; src[i] != '\0' && j + 1 < dst_cap; ++i) {
        if (src[i] == '/' && src[i + 1] == '/') {
            break;
        }
        unsigned char ch = (unsigned char)src[i];
        if (isalnum(ch)) {
            dst[j++] = (char)toupper(ch);
        }
    }
    dst[j] = '\0';
}

static compat_enc_t parse_encoding(const char *name, int *ignore_out) {
    char norm[64];
    normalize_enc_name(name, norm, sizeof(norm), ignore_out);
    if (strcmp(norm, "UTF8") == 0 || strcmp(norm, "CUTF8") == 0 || strcmp(norm, "") == 0) {
        return ENC_UTF8;
    }
    if (strcmp(norm, "ASCII") == 0 || strcmp(norm, "USASCII") == 0 || strcmp(norm, "ANSIX341968") == 0) {
        return ENC_ASCII;
    }
    if (strcmp(norm, "ISO88591") == 0 || strcmp(norm, "LATIN1") == 0 || strcmp(norm, "88591") == 0 ||
        strcmp(norm, "L1") == 0 || strcmp(norm, "CP819") == 0) {
        return ENC_LATIN1;
    }
    if (strcmp(norm, "UTF16BE") == 0 || strcmp(norm, "UCS2BE") == 0 || strcmp(norm, "UTF16") == 0 ||
        strcmp(norm, "UCS2") == 0) {
        return ENC_UTF16BE;
    }
    if (strcmp(norm, "UTF16LE") == 0 || strcmp(norm, "UCS2LE") == 0) {
        return ENC_UTF16LE;
    }
    return ENC_INVALID;
}

iconv_t iconv_open(const char *tocode, const char *fromcode) {
    int ignore = 0;
    compat_enc_t from = parse_encoding(fromcode, &ignore);
    compat_enc_t to = parse_encoding(tocode, &ignore);
    if (from == ENC_INVALID || to == ENC_INVALID) {
        errno = EINVAL;
        return (iconv_t)-1;
    }
    compat_iconv_desc_t *desc = (compat_iconv_desc_t *)calloc(1, sizeof(compat_iconv_desc_t));
    if (!desc) {
        errno = ENOMEM;
        return (iconv_t)-1;
    }
    desc->from = from;
    desc->to = to;
    desc->ignore_errors = ignore;
    return (iconv_t)(void *)desc;
}

static int decode_next_cp(compat_enc_t enc, const unsigned char *in, size_t avail, uint32_t *cp_out, size_t *used_out) {
    if (avail == 0) {
        return 0;
    }
    switch (enc) {
        case ENC_ASCII:
            if (in[0] >= 0x80U) {
                return -1;
            }
            *cp_out = in[0];
            *used_out = 1;
            return 1;
        case ENC_LATIN1:
            *cp_out = in[0];
            *used_out = 1;
            return 1;
        case ENC_UTF8: {
            unsigned char b0 = in[0];
            if (b0 < 0x80U) {
                *cp_out = b0;
                *used_out = 1;
                return 1;
            } else if ((b0 & 0xE0U) == 0xC0U) {
                if (avail < 2) return -2;
                if ((in[1] & 0xC0U) != 0x80U) return -1;
                uint32_t cp = ((uint32_t)(b0 & 0x1FU) << 6) | (uint32_t)(in[1] & 0x3FU);
                if (cp < 0x80U) return -1;
                *cp_out = cp;
                *used_out = 2;
                return 1;
            } else if ((b0 & 0xF0U) == 0xE0U) {
                if (avail < 3) return -2;
                if ((in[1] & 0xC0U) != 0x80U || (in[2] & 0xC0U) != 0x80U) return -1;
                uint32_t cp = ((uint32_t)(b0 & 0x0FU) << 12) | ((uint32_t)(in[1] & 0x3FU) << 6) | (uint32_t)(in[2] & 0x3FU);
                if (cp < 0x800U || (cp >= 0xD800U && cp <= 0xDFFFU)) return -1;
                *cp_out = cp;
                *used_out = 3;
                return 1;
            } else if ((b0 & 0xF8U) == 0xF0U) {
                if (avail < 4) return -2;
                if ((in[1] & 0xC0U) != 0x80U || (in[2] & 0xC0U) != 0x80U || (in[3] & 0xC0U) != 0x80U) return -1;
                uint32_t cp = ((uint32_t)(b0 & 0x07U) << 18) | ((uint32_t)(in[1] & 0x3FU) << 12) |
                              ((uint32_t)(in[2] & 0x3FU) << 6) | (uint32_t)(in[3] & 0x3FU);
                if (cp < 0x10000U || cp > 0x10FFFFU) return -1;
                *cp_out = cp;
                *used_out = 4;
                return 1;
            }
            return -1;
        }
        case ENC_UTF16BE:
        case ENC_UTF16LE: {
            if (avail < 2) return -2;
            uint16_t w1 = (enc == ENC_UTF16BE)
                              ? (uint16_t)(((uint16_t)in[0] << 8) | in[1])
                              : (uint16_t)(((uint16_t)in[1] << 8) | in[0]);
            if (w1 >= 0xD800U && w1 <= 0xDBFFU) {
                if (avail < 4) return -2;
                uint16_t w2 = (enc == ENC_UTF16BE)
                                  ? (uint16_t)(((uint16_t)in[2] << 8) | in[3])
                                  : (uint16_t)(((uint16_t)in[3] << 8) | in[2]);
                if (w2 < 0xDC00U || w2 > 0xDFFFU) return -1;
                *cp_out = 0x10000U + (((uint32_t)(w1 - 0xD800U) << 10) | (uint32_t)(w2 - 0xDC00U));
                *used_out = 4;
                return 1;
            } else if (w1 >= 0xDC00U && w1 <= 0xDFFFU) {
                return -1;
            }
            *cp_out = w1;
            *used_out = 2;
            return 1;
        }
        default:
            return -1;
    }
}

static int encode_cp(compat_enc_t enc, uint32_t cp, unsigned char *out, size_t cap, size_t *written_out, int *non_rev) {
    switch (enc) {
        case ENC_ASCII:
            if (cap < 1) return -2;
            if (cp > 0x7FU) {
                out[0] = '?';
                *written_out = 1;
                *non_rev = 1;
                return 1;
            }
            out[0] = (unsigned char)cp;
            *written_out = 1;
            return 1;
        case ENC_LATIN1:
            if (cap < 1) return -2;
            if (cp > 0xFFU) {
                out[0] = '?';
                *written_out = 1;
                *non_rev = 1;
                return 1;
            }
            out[0] = (unsigned char)cp;
            *written_out = 1;
            return 1;
        case ENC_UTF8:
            if (cp < 0x80U) {
                if (cap < 1) return -2;
                out[0] = (unsigned char)cp;
                *written_out = 1;
            } else if (cp < 0x800U) {
                if (cap < 2) return -2;
                out[0] = (unsigned char)(0xC0U | (cp >> 6));
                out[1] = (unsigned char)(0x80U | (cp & 0x3FU));
                *written_out = 2;
            } else if (cp < 0x10000U) {
                if (cap < 3) return -2;
                out[0] = (unsigned char)(0xE0U | (cp >> 12));
                out[1] = (unsigned char)(0x80U | ((cp >> 6) & 0x3FU));
                out[2] = (unsigned char)(0x80U | (cp & 0x3FU));
                *written_out = 3;
            } else {
                if (cap < 4) return -2;
                out[0] = (unsigned char)(0xF0U | (cp >> 18));
                out[1] = (unsigned char)(0x80U | ((cp >> 12) & 0x3FU));
                out[2] = (unsigned char)(0x80U | ((cp >> 6) & 0x3FU));
                out[3] = (unsigned char)(0x80U | (cp & 0x3FU));
                *written_out = 4;
            }
            return 1;
        case ENC_UTF16BE:
        case ENC_UTF16LE:
            if (cp <= 0xFFFFU) {
                if (cap < 2) return -2;
                uint16_t w = (uint16_t)cp;
                if (enc == ENC_UTF16BE) {
                    out[0] = (unsigned char)(w >> 8);
                    out[1] = (unsigned char)(w & 0xFFU);
                } else {
                    out[0] = (unsigned char)(w & 0xFFU);
                    out[1] = (unsigned char)(w >> 8);
                }
                *written_out = 2;
            } else {
                if (cap < 4) return -2;
                uint32_t v = cp - 0x10000U;
                uint16_t w1 = (uint16_t)(0xD800U + (v >> 10));
                uint16_t w2 = (uint16_t)(0xDC00U + (v & 0x3FFU));
                if (enc == ENC_UTF16BE) {
                    out[0] = (unsigned char)(w1 >> 8);
                    out[1] = (unsigned char)(w1 & 0xFFU);
                    out[2] = (unsigned char)(w2 >> 8);
                    out[3] = (unsigned char)(w2 & 0xFFU);
                } else {
                    out[0] = (unsigned char)(w1 & 0xFFU);
                    out[1] = (unsigned char)(w1 >> 8);
                    out[2] = (unsigned char)(w2 & 0xFFU);
                    out[3] = (unsigned char)(w2 >> 8);
                }
                *written_out = 4;
            }
            return 1;
        default:
            return -1;
    }
}

size_t iconv(iconv_t cd, char **inbuf, size_t *inbytesleft, char **outbuf, size_t *outbytesleft) {
    if (cd == (iconv_t)-1 || cd == NULL) {
        errno = EBADF;
        return (size_t)-1;
    }
    if (!inbuf || !*inbuf) {
        return 0;
    }
    if (!inbytesleft || !outbuf || !*outbuf || !outbytesleft) {
        errno = EINVAL;
        return (size_t)-1;
    }

    compat_iconv_desc_t *desc = (compat_iconv_desc_t *)(void *)cd;
    size_t non_rev_count = 0;

    while (*inbytesleft > 0) {
        uint32_t cp = 0;
        size_t used = 0;
        int dec = decode_next_cp(desc->from, (const unsigned char *)*inbuf, *inbytesleft, &cp, &used);
        if (dec == -2) {
            errno = EINVAL;
            return (size_t)-1;
        }
        if (dec < 0) {
            if (desc->ignore_errors) {
                *inbuf += 1;
                *inbytesleft -= 1;
                non_rev_count += 1;
                continue;
            }
            errno = EILSEQ;
            return (size_t)-1;
        }
        size_t written = 0;
        int non_rev = 0;
        int enc = encode_cp(desc->to, cp, (unsigned char *)*outbuf, *outbytesleft, &written, &non_rev);
        if (enc == -2) {
            errno = E2BIG;
            return (size_t)-1;
        }
        if (enc < 0) {
            errno = EILSEQ;
            return (size_t)-1;
        }
        if (non_rev) {
            non_rev_count += 1;
        }
        *inbuf += used;
        *inbytesleft -= used;
        *outbuf += written;
        *outbytesleft -= written;
    }
    return non_rev_count;
}

int iconv_close(iconv_t cd) {
    if (cd == (iconv_t)-1 || cd == NULL) {
        errno = EBADF;
        return -1;
    }
    free(cd);
    return 0;
}

static int glob_str_cmp(const void *a, const void *b) {
    const char *const *sa = (const char *const *)a;
    const char *const *sb = (const char *const *)b;
    return strcmp(*sa, *sb);
}

int glob(const char *pattern, int flags, int (*errfunc)(const char *epath, int eerrno), glob_t *pglob) {
    if (!pattern || !pglob) {
        return GLOB_ABORTED;
    }
    if ((flags & GLOB_APPEND) == 0) {
        pglob->gl_pathc = 0;
        pglob->gl_pathv = NULL;
        if ((flags & GLOB_DOOFFS) == 0) {
            pglob->gl_offs = 0;
        }
    }

    size_t offs = (flags & GLOB_DOOFFS) ? pglob->gl_offs : 0;
    size_t old_count = pglob->gl_pathc;

    const char *slash = strrchr(pattern, '/');
    char *dir_path = NULL;
    const char *base_pat = pattern;
    if (slash) {
        size_t dir_len = (size_t)(slash - pattern);
        if (dir_len == 0) {
            dir_path = strdup("/");
        } else {
            dir_path = (char *)malloc(dir_len + 1);
            if (!dir_path) return GLOB_NOSPACE;
            memcpy(dir_path, pattern, dir_len);
            dir_path[dir_len] = '\0';
        }
        base_pat = slash + 1;
    } else {
        dir_path = strdup(".");
        if (!dir_path) return GLOB_NOSPACE;
    }

    DIR *dp = opendir(dir_path);
    size_t cap = old_count + offs + 16;
    char **list = (char **)realloc(pglob->gl_pathv, cap * sizeof(char *));
    if (!list) {
        if (dp) closedir(dp);
        free(dir_path);
        return GLOB_NOSPACE;
    }
    if ((flags & GLOB_APPEND) == 0) {
        for (size_t i = 0; i < offs; ++i) {
            list[i] = NULL;
        }
    }
    pglob->gl_pathv = list;

    if (!dp) {
        int saved_err = errno;
        if (errfunc && errfunc(dir_path, saved_err) != 0) {
            free(dir_path);
            return GLOB_ABORTED;
        }
        free(dir_path);
        if ((flags & GLOB_NOCHECK) != 0) {
            char *copy = strdup(pattern);
            if (!copy) return GLOB_NOSPACE;
            pglob->gl_pathv[offs + old_count] = copy;
            pglob->gl_pathc = old_count + 1;
            pglob->gl_pathv[offs + pglob->gl_pathc] = NULL;
            return 0;
        }
        pglob->gl_pathv[offs + old_count] = NULL;
        return GLOB_NOMATCH;
    }

    size_t added = 0;
    struct dirent *entry = NULL;
    while ((entry = readdir(dp)) != NULL) {
        if (strcmp(entry->d_name, ".") == 0 || strcmp(entry->d_name, "..") == 0) {
            if (base_pat[0] != '.') {
                continue;
            }
        }
        int fn_flags = FNM_PERIOD;
        if ((flags & GLOB_NOESCAPE) != 0) {
            fn_flags |= FNM_NOESCAPE;
        }
        if (fnmatch(base_pat, entry->d_name, fn_flags) == 0) {
            size_t path_len = (slash ? strlen(dir_path) + 1 : 0) + strlen(entry->d_name) + 2;
            char *full = (char *)malloc(path_len);
            if (!full) {
                closedir(dp);
                free(dir_path);
                return GLOB_NOSPACE;
            }
            if (slash) {
                if (strcmp(dir_path, "/") == 0) {
                    snprintf(full, path_len, "/%s", entry->d_name);
                } else {
                    snprintf(full, path_len, "%s/%s", dir_path, entry->d_name);
                }
            } else {
                snprintf(full, path_len, "%s", entry->d_name);
            }
            if ((flags & GLOB_MARK) != 0) {
                struct stat st;
                if (stat(full, &st) == 0 && S_ISDIR(st.st_mode)) {
                    strcat(full, "/");
                }
            }
            if (offs + old_count + added + 2 >= cap) {
                cap *= 2;
                char **grown = (char **)realloc(pglob->gl_pathv, cap * sizeof(char *));
                if (!grown) {
                    free(full);
                    closedir(dp);
                    free(dir_path);
                    return GLOB_NOSPACE;
                }
                pglob->gl_pathv = grown;
            }
            pglob->gl_pathv[offs + old_count + added] = full;
            added++;
        }
    }
    closedir(dp);
    free(dir_path);

    if (added == 0) {
        if ((flags & GLOB_NOCHECK) != 0) {
            char *copy = strdup(pattern);
            if (!copy) return GLOB_NOSPACE;
            pglob->gl_pathv[offs + old_count] = copy;
            pglob->gl_pathc = old_count + 1;
            pglob->gl_pathv[offs + pglob->gl_pathc] = NULL;
            return 0;
        }
        pglob->gl_pathv[offs + old_count] = NULL;
        return GLOB_NOMATCH;
    }

    if ((flags & GLOB_NOSORT) == 0 && added > 1) {
        qsort(pglob->gl_pathv + offs + old_count, added, sizeof(char *), glob_str_cmp);
    }
    pglob->gl_pathc = old_count + added;
    pglob->gl_pathv[offs + pglob->gl_pathc] = NULL;
    return 0;
}

void globfree(glob_t *pglob) {
    if (!pglob || !pglob->gl_pathv) {
        return;
    }
    size_t total = pglob->gl_offs + pglob->gl_pathc;
    for (size_t i = pglob->gl_offs; i < total; ++i) {
        free(pglob->gl_pathv[i]);
    }
    free(pglob->gl_pathv);
    pglob->gl_pathv = NULL;
    pglob->gl_pathc = 0;
}

#endif
