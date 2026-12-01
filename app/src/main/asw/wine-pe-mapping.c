#define _GNU_SOURCE
#define _LARGEFILE64_SOURCE
#include <errno.h>
#include <sys/mman.h>
#include <sys/syscall.h>
#include <unistd.h>

static void *map_view(void *addr, size_t length, int prot, int flags, int fd, off64_t offset)
{
    unsigned char signature[2];
    if (prot == (PROT_READ | PROT_WRITE) && (flags & MAP_TYPE) == MAP_PRIVATE &&
        (flags & MAP_FIXED) && !(flags & MAP_ANONYMOUS) && fd >= 0 &&
        pread(fd, signature, sizeof(signature), 0) == sizeof(signature) &&
        signature[0] == 'M' && signature[1] == 'Z') {
        errno = ENODEV;
        return MAP_FAILED;
    }
    return (void *)syscall(SYS_mmap, addr, length, prot, flags, fd, offset);
}

void *mmap(void *addr, size_t length, int prot, int flags, int fd, off_t offset)
{
    return map_view(addr, length, prot, flags, fd, offset);
}

void *mmap64(void *addr, size_t length, int prot, int flags, int fd, off64_t offset)
{
    return map_view(addr, length, prot, flags, fd, offset);
}
