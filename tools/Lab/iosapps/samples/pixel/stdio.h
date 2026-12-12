// SPDX-License-Identifier: MIT
typedef struct InputFile FILE;
#define SEEK_SET 0
#define SEEK_END 2
FILE *fopen(const char *name,const char *mode);
int fseek(FILE *f,long offset,int whence);
long ftell(FILE *f);
size_t fread(void *dest,size_t size,size_t count,FILE *f);
int fclose(FILE *f);
// Referenced by the upstream encoder only. No implementations exported.
size_t fwrite(const void *data,size_t size,size_t count,FILE *f);
int ferror(FILE *f);
int fflush(FILE *f);
