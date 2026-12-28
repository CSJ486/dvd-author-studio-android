#ifndef SCHILY_ANDROID_XCONFIG_H
#define SCHILY_ANDROID_XCONFIG_H

#define PROTOTYPES 1
#define HAVE_PROTOTYPES 1
#define HAVE_STDIO_H 1
#define HAVE_STDARG_H 1
#define HAVE_STDLIB_H 1
#define HAVE_STRING_H 1
#define HAVE_STRINGS_H 1
#define HAVE_UNISTD_H 1
#define HAVE_STDINT_H 1
#define HAVE_INTTYPES_H 1
#define HAVE_STDBOOL_H 1
#define HAVE_LIMITS_H 1
#define HAVE_FLOAT_H 1
#define HAVE_STDDEF_H 1
#define HAVE_ERRNO_H 1
#define HAVE_CTYPE_H 1
#define HAVE_WCHAR_H 1
#define HAVE_WCTYPE_H 1
#define HAVE_LOCALE_H 1
#define HAVE_LANGINFO_H 1
#define HAVE_DIRENT_H 1
#define HAVE_FCNTL_H 1
#define HAVE_TERMIOS_H 1
#define HAVE_POLL_H 1
#define HAVE_PWD_H 1
#define HAVE_GRP_H 1
#define HAVE_SIGNAL_H 1
#define HAVE_TIME_H 1
#define HAVE_UTIME_H 1
#define HAVE_FNMATCH_H 1
#define HAVE_REGEX_H 1
#define HAVE_GETOPT_H 1
#define HAVE_ALLOCA_H 1
#define HAVE_MALLOC_H 1
#define HAVE_MEMORY_H 1
#define HAVE_GLOB_H 1
#define HAVE_ICONV_H 1
#define HAVE_LIBGEN_H 1
#define HAVE_MATH_H 1

#define HAVE_SYS_TYPES_H 1
#define HAVE_SYS_STAT_H 1
#define HAVE_SYS_TIME_H 1
#define HAVE_SYS_TIMES_H 1
#define HAVE_SYS_PARAM_H 1
#define HAVE_SYS_WAIT_H 1
#define HAVE_SYS_IOCTL_H 1
#define HAVE_SYS_MMAN_H 1
#define HAVE_SYS_MOUNT_H 1
#define HAVE_SYS_VFS_H 1
#define HAVE_SYS_STATVFS_H 1
#define HAVE_SYS_SELECT_H 1
#define HAVE_SYS_UTSNAME_H 1
#define HAVE_SYS_RESOURCE_H 1
#define HAVE_SYS_SOCKET_H 1
#define HAVE_SYS_SYSMACROS_H 1
#define HAVE_NETINET_IN_H 1
#define HAVE_ARPA_INET_H 1

#define STDC_HEADERS 1
#define TIME_WITH_SYS_TIME 1
#define HAVE_ALLOCA 1
#define HAVE_LONG_LONG 1

/* LP64 on arm64-v8a / x86_64; ILP32 (+ _FILE_OFFSET_BITS=64) on armeabi-v7a */
#define BITFIELDS_LTOH 1
#ifdef __CHAR_UNSIGNED__
#define CHAR_IS_UNSIGNED 1
#endif
#define SIZEOF_CHAR 1
#define SIZEOF_SHORT_INT 2
#define SIZEOF_INT 4
#define SIZEOF_LONG_LONG 8
#define SIZEOF_FLOAT 4
#define SIZEOF_DOUBLE 8
#define SIZEOF_UID_T 4
#define SIZEOF_GID_T 4
#define SIZEOF_PID_T 4
#define SIZEOF_WCHAR_T 4
#define SIZEOF_WINT_T 4
#define SIZEOF_INTMAX_T 8
#define SIZEOF_UINTMAX_T 8
#define SIZEOF_OFF64_T 8
#define SIZEOF_NLINK_T 4
#define SIZEOF_SHORT 2

#if defined(__LP64__)
#define SIZEOF_LONG_INT 8
#define SIZEOF_CHAR_P 8
#define SIZEOF_LONG_DOUBLE 16
#define SIZEOF_OFF_T 8
#define SIZEOF_SIZE_T 8
#define SIZEOF_TIME_T 8
#define SIZEOF_DEV_T 8
#define SIZEOF_INO_T 8
#define SIZEOF_MODE_T 4
#define SIZEOF_PTRDIFF_T 8
#define SIZEOF_SSIZE_T 8
#define SIZEOF_INTPTR_T 8
#define SIZEOF_UINTPTR_T 8
#define SIZEOF_CLOCK_T 8
#define SIZEOF_SUSECONDS_T 8
#define SIZEOF_BLKCNT_T 8
#define SIZEOF_BLKSIZE_T 8
#define SIZEOF_VOID_P 8
#define SIZEOF_LONG 8
#else
#define SIZEOF_LONG_INT 4
#define SIZEOF_CHAR_P 4
#if defined(__arm__)
#define SIZEOF_LONG_DOUBLE 8
#else
#define SIZEOF_LONG_DOUBLE 12
#endif
#if defined(__USE_FILE_OFFSET64) || (defined(_FILE_OFFSET_BITS) && (_FILE_OFFSET_BITS == 64))
#define SIZEOF_OFF_T 8
#else
#define SIZEOF_OFF_T 4
#endif
#define SIZEOF_SIZE_T 4
#define SIZEOF_TIME_T 4
#define SIZEOF_DEV_T 4
#define SIZEOF_INO_T 4
#define SIZEOF_MODE_T 2
#define SIZEOF_PTRDIFF_T 4
#define SIZEOF_SSIZE_T 4
#define SIZEOF_INTPTR_T 4
#define SIZEOF_UINTPTR_T 4
#define SIZEOF_CLOCK_T 4
#define SIZEOF_SUSECONDS_T 4
#define SIZEOF_BLKCNT_T 4
#define SIZEOF_BLKSIZE_T 4
#define SIZEOF_VOID_P 4
#define SIZEOF_LONG 4
#endif

#define HAVE_INT8_T 1
#define HAVE_INT16_T 1
#define HAVE_INT32_T 1
#define HAVE_INT64_T 1
#define HAVE_UINT8_T 1
#define HAVE_UINT16_T 1
#define HAVE_UINT32_T 1
#define HAVE_UINT64_T 1
#define HAVE_INTPTR_T 1
#define HAVE_UINTPTR_T 1
#define HAVE_INTMAX_T 1
#define HAVE_UINTMAX_T 1

#define HAVE_LARGEFILES 1
#define USE_LARGEFILES 1
#define HAVE_FSEEKO 1
#define HAVE_FTELLO 1
#define HAVE_PREAD 1
#define HAVE_PWRITE 1
#define HAVE_MMAP 1
#define HAVE_MUNMAP 1

#define HAVE_SNPRINTF 1
#define HAVE_VSNPRINTF 1
#define HAVE_ASPRINTF 1
#define HAVE_VASPRINTF 1
#define HAVE_DPRINTF 1
#define HAVE_GETLINE 1
#define HAVE_GETDELIM 1
#define HAVE_STRDUP 1
#define HAVE_STRNDUP 1
#define HAVE_STRNLEN 1
#define HAVE_STRLCPY 1
#define HAVE_STRLCAT 1
#define HAVE_STRERROR 1
#define HAVE_STRERROR_R 1
#define HAVE_STRCASECMP 1
#define HAVE_STRNCASECMP 1
#define HAVE_STRTOLL 1
#define HAVE_STRTOULL 1
#define HAVE_STRTOIMAX 1
#define HAVE_STRTOUMAX 1
#define HAVE_MEMCPY 1
#define HAVE_MEMMOVE 1
#define HAVE_MEMCHR 1
#define HAVE_MEMSET 1
#undef HAVE_BCMP
#undef HAVE_BCOPY
#undef HAVE_BZERO

#define HAVE_GETCWD 1
#define HAVE_GETTIMEOFDAY 1
#define HAVE_SELECT 1
#define HAVE_POLL 1
#define HAVE_LSTAT 1
#define HAVE_STAT 1
#define HAVE_FSTAT 1
#define HAVE_READLINK 1
#define HAVE_SYMLINK 1
#define HAVE_CHMOD 1
#define HAVE_FCHMOD 1
#define HAVE_CHOWN 1
#define HAVE_FCHOWN 1
#define HAVE_FCHDIR 1
#define HAVE_OPENAT 1
#define HAVE_FSTATAT 1
#define HAVE_UNLINKAT 1
#define HAVE_RENAMEAT 1
#define HAVE_MKDIRAT 1
#define HAVE_MKFIFO 1
#define HAVE_MKNOD 1
#define HAVE_ACCESS 1
#define HAVE_UNAME 1
#define HAVE_WAITPID 1
#define HAVE_FORK 1
#define HAVE_VFORK 1
#define HAVE_PIPE 1
#define HAVE_DUP 1
#define HAVE_DUP2 1
#define HAVE_FCNTL 1
#define HAVE_FSYNC 1
#define HAVE_USLEEP 1
#define HAVE_NANOSLEEP 1
#define HAVE_SLEEP 1
#define HAVE_PUTENV 1
#define HAVE_SETENV 1
#define HAVE_UNSETENV 1
#define HAVE_MKSTEMP 1
#define HAVE_MKDTEMP 1
#define HAVE_REALPATH 1
#define HAVE_GETENV 1
#define HAVE_SETLOCALE 1
#define HAVE_MBRTOWC 1
#define HAVE_WCRTOMB 1
#define HAVE_ISWPRINT 1
#define HAVE_WCWIDTH 1
#define HAVE_FNMATCH 1
#define HAVE_SIGACTION 1
#define HAVE_SIGPROCMASK 1
#define HAVE_SIGSETJMP 1
#define HAVE_GETPAGESIZE 1
#define HAVE_SYSCONF 1
#define HAVE_PATHCONF 1
#define HAVE_FPATHCONF 1
#define HAVE_GETRLIMIT 1
#define HAVE_SETRLIMIT 1
#define HAVE_TZSET 1
#define HAVE_TIMEGM 1
#define HAVE_LOCALTIME_R 1
#define HAVE_GMTIME_R 1
#define HAVE_STATVFS 1
#define HAVE_FSTATVFS 1
#define HAVE_BASENAME 1
#define HAVE_DIRNAME 1
#define HAVE_RENAME 1
#define HAVE_GETHOSTNAME 1
#define HAVE_SETHOSTNAME 1
#define HAVE_FDATASYNC 1
#define HAVE_LCHOWN 1
#define HAVE_FTRUNCATE 1
#define HAVE_TRUNCATE 1
#define HAVE_UTIMES 1
#define HAVE_UTIMENSAT 1
#define HAVE_FUTIMENS 1
#define HAVE_STRCASESTR 1
#define HAVE_MEMRCHR 1
#define HAVE_MEMMEM 1
#define HAVE_STPCPY 1
#define HAVE_STPNCPY 1
#define HAVE_STRSIGNAL 1
#define HAVE_DIRFD 1
#define HAVE_SCANDIR 1
#define HAVE_ALPHASORT 1
#define HAVE_FFS 1
#define HAVE_WCSLEN 1
#define HAVE_WCSDUP 1

#define HAVE_VA_COPY 1
#define HAVE_C99_VARIADIC_MACROS 1
#define HAVE_GNU_VARIADIC_MACROS 1
#define HAVE_STDINT_TYPES 1
#define HAVE_ST_BLKSIZE 1
#define HAVE_ST_BLOCKS 1
#define HAVE_ST_RDEV 1
#define HAVE_STRUCT_STAT_ST_MTIM_TV_NSEC 1
#define HAVE_STRUCT_TIMESPEC 1
#define HAVE_STRUCT_TIMEZONE 1
/* Undef so cdrtools always falls back to stat/lstat instead of trusting d_type (DT_UNKNOWN on Android FUSE/sdcardfs) */
#undef HAVE_DIRENT_D_TYPE
#define HAVE_ENVIRON 1
#define HAVE_DECL_ENVIRON 1

/* Provided by libandroid_compat.a at API 23 */
#define HAVE_ICONV 1
#define USE_ICONV 1
#define HAVE_NL_LANGINFO 1
#define HAVE_GLOB 1

/* Disable desktop ACL / xattr / libcap / gettext extensions unavailable in NDK API 23 */
#undef HAVE_SYS_ACL_H
#undef HAVE_ACL_LIBACL_H
#undef HAVE_LIB_ACL
#undef HAVE_ATTR_XATTR_H
#undef HAVE_SYS_XATTR_H
#undef HAVE_SYS_CAPABILITY_H
#undef HAVE_LIBINTL_H
#undef USE_NLS

/* Target triplet & path defaults (normally passed by Schily Makefiles) */
#ifndef HOST_CPU
#  if defined(__aarch64__)
#    define HOST_CPU "aarch64"
#  elif defined(__x86_64__)
#    define HOST_CPU "x86_64"
#  elif defined(__arm__)
#    define HOST_CPU "arm"
#  elif defined(__i386__)
#    define HOST_CPU "i386"
#  else
#    define HOST_CPU "unknown"
#  endif
#endif

#ifndef HOST_VENDOR
#  if defined(__ANDROID__)
#    define HOST_VENDOR "android"
#  else
#    define HOST_VENDOR "unknown"
#  endif
#endif

#ifndef HOST_OS
#  if defined(__ANDROID__)
#    define HOST_OS "linux-android"
#  elif defined(__linux__)
#    define HOST_OS "linux-gnu"
#  else
#    define HOST_OS "unknown"
#  endif
#endif

#ifndef HOST_SUB
#define HOST_SUB ""
#endif

#ifndef INS_BASE
#define INS_BASE "/usr"
#endif

#ifndef INS_RBASE
#define INS_RBASE ""
#endif

#ifndef TEXT_DOMAIN
#define TEXT_DOMAIN "mkisofs"
#endif

#ifndef MAGIC
#define MAGIC "/etc/magic"
#endif

/* POSIX device nodes available on Android */
#define HAVE__DEV_TTY 1
#define HAVE__DEV_NULL 1
#define HAVE__DEV_ZERO 1

#ifndef DEV_NULL
#define DEV_NULL "/dev/null"
#endif
#ifndef DEV_TTY
#define DEV_TTY "/dev/tty"
#endif
#ifndef DEV_ZERO
#define DEV_ZERO "/dev/zero"
#endif

#endif
