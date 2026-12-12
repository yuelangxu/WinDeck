typedef int wint_t;
#define WEOF (-1)
int wcwidth(int value);
wint_t getwchar(void);
wint_t putwchar(wint_t value);
