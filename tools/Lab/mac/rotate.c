extern int putchar(int);
extern int puts(const char *);
static const char * volatile usage = "Enter text to rotate by 13 letters.";

int main(int argc, char **argv) {
    if (argc < 2) {
        puts(usage);
        return 64;
    }
    unsigned changed = 0;
    for (const unsigned char *p = (const unsigned char *)argv[1]; *p; p++) {
        unsigned c = *p;
        unsigned lower = c | 32;
        if (lower >= 'a' && lower <= 'z') {
            c = lower < 'n' ? c + 13 : c - 13;
            changed++;
        }
        putchar(c);
    }
    putchar(10);
    return changed & 255;
}
