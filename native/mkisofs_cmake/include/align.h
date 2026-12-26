#ifndef SCHILY_ALIGN_H
#define SCHILY_ALIGN_H

#include <stddef.h>
#include <stdint.h>

#ifndef ALIGN_SHORT
#define ALIGN_SHORT   ((int)__alignof__(short))
#define ALIGN_SMASK   (ALIGN_SHORT - 1)
#define SIZE_SHORT    ((int)sizeof(short))

#define ALIGN_INT     ((int)__alignof__(int))
#define ALIGN_IMASK   (ALIGN_INT - 1)
#define SIZE_INT      ((int)sizeof(int))

#define ALIGN_LONG    ((int)__alignof__(long))
#define ALIGN_LMASK   (ALIGN_LONG - 1)
#define SIZE_LONG     ((int)sizeof(long))

#define ALIGN_LLONG   ((int)__alignof__(long long))
#define ALIGN_LLMASK  (ALIGN_LLONG - 1)
#define SIZE_LLONG    ((int)sizeof(long long))

#define ALIGN_FLOAT   ((int)__alignof__(float))
#define ALIGN_FMASK   (ALIGN_FLOAT - 1)
#define SIZE_FLOAT    ((int)sizeof(float))

#define ALIGN_DOUBLE  ((int)__alignof__(double))
#define ALIGN_DMASK   (ALIGN_DOUBLE - 1)
#define SIZE_DOUBLE   ((int)sizeof(double))

#define ALIGN_PTR     ((int)__alignof__(void *))
#define ALIGN_PMASK   (ALIGN_PTR - 1)
#define SIZE_PTR      ((int)sizeof(void *))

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
