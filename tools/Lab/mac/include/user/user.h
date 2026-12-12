// Map the xv6 descriptor-based fprintf signature to Darwin dprintf.
long read(int fd,void *dst,unsigned long size);
long write(int fd,const void *src,unsigned long size);
int open(const char *name,int flags,...);
int close(int fd);
char *strchr(const char *s,int c);
int printf(const char *format,...);
int dprintf(int fd,const char *format,...);
#define fprintf dprintf
__attribute__((noreturn)) void exit(int code);
