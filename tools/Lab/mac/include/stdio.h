typedef struct File FILE;
extern FILE *__stdoutp,*__stdinp,*__stderrp;
#define stdin __stdinp
#define stderr __stderrp
#define EOF (-1)
int getchar(void);
FILE *freopen(const char *, const char *, FILE *);
int feof(FILE *);
int fprintf(FILE *,const char *,...);
#define stdout __stdoutp
int printf(const char *,...);
int putchar(int);
int fflush(FILE *);
int ferror(FILE *);
