#ifndef SCHILY_ALIGN_H
#define SCHILY_ALIGN_H

#include <stddef.h>
#include <stdint.h>

#if !defined(__LP64__) && !defined(__ILP32__)
#error "native/mkisofs_cmake/include/align.h targets LP64 (arm64-v8a, x86_64) and ILP32 (armeabi-v7a) Android ABIs"
#endif

#ifndef ALIGN_SHORT
/* Plain integer literals so ALIGN_* and SIZE_* work in #if preprocessor expressions */
#define ALIGN_SHORT   2
#define ALIGN_SMASK   1
#define SIZE_SHORT    2

#define ALIGN_INT     4
#define ALIGN_IMASK   3
#define SIZE_INT      4

#if defined(__LP64__)
#define ALIGN_LONG    8
#define ALIGN_LMASK   7
#define SIZE_LONG     8
#else
#define ALIGN_LONG    4
#define ALIGN_LMASK   3
#define SIZE_LONG     4
#endif

#define ALIGN_LLONG   8
#define ALIGN_LLMASK  7
#define SIZE_LLONG    8

#define ALIGN_FLOAT   4
#define ALIGN_FMASK   3
#define SIZE_FLOAT    4

#define ALIGN_DOUBLE  8
#define ALIGN_DMASK   7
#define SIZE_DOUBLE   8

#if defined(__LP64__)
#define ALIGN_PTR     8
#define ALIGN_PMASK   7
#define SIZE_PTR      8
#else
#define ALIGN_PTR     4
#define ALIGN_PMASK   3
#define SIZE_PTR      4
#endif

#if defined(__STDC_VERSION__) && __STDC_VERSION__ >= 201112L
_Static_assert(sizeof(short) == SIZE_SHORT && __alignof__(short) == ALIGN_SHORT, "short");
_Static_assert(sizeof(int) == SIZE_INT && __alignof__(int) == ALIGN_INT, "int");
_Static_assert(sizeof(long) == SIZE_LONG && __alignof__(long) == ALIGN_LONG, "long");
_Static_assert(sizeof(long long) == SIZE_LLONG && __alignof__(long long) == ALIGN_LLONG, "llong");
_Static_assert(sizeof(float) == SIZE_FLOAT && __alignof__(float) == ALIGN_FLOAT, "float");
_Static_assert(sizeof(double) == SIZE_DOUBLE && __alignof__(double) == ALIGN_DOUBLE, "double");
_Static_assert(sizeof(void *) == SIZE_PTR && __alignof__(void *) == ALIGN_PTR, "ptr");
#endif

#define align_short(x)  ((short *)(((uintptr_t)(x) + ALIGN_SMASK) & ~((uintptr_t)ALIGN_SMASK)))
#define align_int(x)    ((int *)(((uintptr_t)(x) + ALIGN_IMASK) & ~((uintptr_t)ALIGN_IMASK)))
#define align_long(x)   ((long *)(((uintptr_t)(x) + ALIGN_LMASK) & ~((uintptr_t)ALIGN_LMASK)))
#define align_llong(x)  ((long long *)(((uintptr_t)(x) + ALIGN_LLMASK) & ~((uintptr_t)ALIGN_LLMASK)))
#define align_float(x)  ((float *)(((uintptr_t)(x) + ALIGN_FMASK) & ~((uintptr_t)ALIGN_FMASK)))
#define align_double(x) ((double *)(((uintptr_t)(x) + ALIGN_DMASK) & ~((uintptr_t)ALIGN_DMASK)))
#define align_ptr(x)    ((void *)(((uintptr_t)(x) + ALIGN_PMASK) & ~((uintptr_t)ALIGN_PMASK)))

#define xaligned(a, s)      ((((uintptr_t)(a)) & (s)) == 0)
#define x2aligned(a, b, s)  (((((uintptr_t)(a)) | ((uintptr_t)(b))) & (s)) == 0)

#define saligned(a)         xaligned(a, ALIGN_SMASK)
#define s2aligned(a, b)     x2aligned(a, b, ALIGN_SMASK)

#define ialigned(a)         xaligned(a, ALIGN_IMASK)
#define i2aligned(a, b)     x2aligned(a, b, ALIGN_IMASK)

#define laligned(a)         xaligned(a, ALIGN_LMASK)
#define l2aligned(a, b)     x2aligned(a, b, ALIGN_LMASK)

#define llaligned(a)        xaligned(a, ALIGN_LLMASK)
#define ll2aligned(a, b)    x2aligned(a, b, ALIGN_LLMASK)

#define faligned(a)         xaligned(a, ALIGN_FMASK)
#define f2aligned(a, b)     x2aligned(a, b, ALIGN_FMASK)

#define daligned(a)         xaligned(a, ALIGN_DMASK)
#define d2aligned(a, b)     x2aligned(a, b, ALIGN_DMASK)

#define paligned(a)         xaligned(a, ALIGN_PMASK)
#define p2aligned(a, b)     x2aligned(a, b, ALIGN_PMASK)
#endif

#endif
