/* WinDeck private SDL2 adapter. Linux/AArch64 musl, never Bionic.
 * Only the fixed, single-window profiles in DeskTouchCatalog are supported.
 * No guest graphics or application logic is supplied by this library. */
#define _GNU_SOURCE
#include <SDL.h>
#include <dlfcn.h>
#include <unistd.h>
#include <stdint.h>
#include <stdlib.h>
#include <stdio.h>
#include <dirent.h>
#include <sys/stat.h>
#include <string.h>
#include <errno.h>

#define REAL(fn) ((__typeof__(&fn))resolve(#fn))
static void *resolve(const char *name) {
    void *p=dlsym(RTLD_NEXT,name);
    if (!p) _exit(61);
    return p;
}
static int output;
__attribute__((constructor))
static void boot(void) {
    output=dup(STDOUT_FILENO);
    if (output<3 || dup2(STDERR_FILENO,STDOUT_FILENO)<0) _exit(60);
}

/* Alpine ships the app with a compile-time prefix. The CWD is the read-only
 * verified tree. The only redirected paths belong to the packaged application.
 * This relocation is not a security boundary. */
static const char *local(const char *name) {
    const char prefix[]="/usr/share/lbreakouthd";
    if (name && !strncmp(name,prefix,sizeof(prefix)-1) &&
        (name[sizeof(prefix)-1]=='/' || !name[sizeof(prefix)-1])) return name+1;
    return name;
}
FILE *fopen(const char *path,const char *mode) { return REAL(fopen)(local(path),mode); }
DIR *opendir(const char *path) { return REAL(opendir)(local(path)); }
int stat(const char *path,struct stat *buf) { return REAL(stat)(local(path),buf); }

typedef struct { uint32_t serial,op,x,y,held; } Input;
static Input pending;
static int screen_w,screen_h,mx,my,dx,dy,active;
static Uint32 window_id,serial,lost,buttons;
static Uint8 keys[SDL_NUM_SCANCODES];
static SDL_Renderer *live;
static void send_all(const void *p,size_t n) {
    const unsigned char *b=p;
    while (n) {
        ssize_t k=write(output,b,n);
        if (k<0 && errno==EINTR) continue;
        if (k<=0) _exit(62);
        b+=k;
        n-=k;
    }
}
static void push(SDL_Event *e) {
    if (SDL_PushEvent(e)<0) _exit(63);
}
static void pointer(int op,int x,int y) {
    if (x<0 || x>=screen_w || y<0 || y>=screen_h) _exit(64);
    SDL_Event e={0};
    e.type=SDL_MOUSEMOTION;
    e.motion.windowID=window_id;
    e.motion.xrel=active ? x-mx : 0;
    e.motion.yrel=active ? y-my : 0;
    if (buttons) {
        dx+=e.motion.xrel;
        dy+=e.motion.yrel;
    }
    mx=e.motion.x=x;
    my=e.motion.y=y;
    active=1;
    e.motion.state=buttons;
    push(&e);
    if (op==3) return;
    SDL_Event b={0};
    buttons=op==1 ? SDL_BUTTON_LMASK : 0;
    b.type=buttons ? SDL_MOUSEBUTTONDOWN : SDL_MOUSEBUTTONUP;
    b.button.state=buttons ? SDL_PRESSED : SDL_RELEASED;
    b.button.button=SDL_BUTTON_LEFT;
    b.button.clicks=1;
    b.button.windowID=window_id;
    b.button.x=x;
    b.button.y=y;
    push(&b);
}
static void dispatch(void) {
    Input q=pending;
    pending=(Input){0};
    if (!q.op) return;
    if (q.op<=3) {
        pointer(q.op,q.x,q.y);
        return;
    }
    if (q.op==4 || q.op==5) {
        if (q.x!=SDL_SCANCODE_RETURN && q.x!=SDL_SCANCODE_ESCAPE &&
            q.x!=SDL_SCANCODE_UP && q.x!=SDL_SCANCODE_DOWN) _exit(66);
        SDL_Event e={0};
        e.type=q.op==4 ? SDL_KEYDOWN : SDL_KEYUP;
        e.key.windowID=window_id;
        e.key.state=keys[q.x]=q.op==4 ? SDL_PRESSED : SDL_RELEASED;
        e.key.keysym.scancode=(SDL_Scancode)q.x;
        e.key.keysym.sym=SDL_GetKeyFromScancode(q.x);
        push(&e);
        return;
    }
    if (q.op==6 || q.op==7) {
        if (buttons) pointer(2,mx,my);
        for (int k=0;k<SDL_NUM_SCANCODES;k++) {
            if (!keys[k]) continue;
            keys[k]=0;
            SDL_Event up={0};
            up.type=SDL_KEYUP;
            up.key.windowID=window_id;
            up.key.keysym.scancode=(SDL_Scancode)k;
            up.key.keysym.sym=SDL_GetKeyFromScancode(k);
            push(&up);
        }
        dx=dy=0;
        if (q.op==7) {
            SDL_Event quit={0};
            quit.type=SDL_QUIT;
            push(&quit);
        }
        return;
    }
    _exit(67);
}
Uint32 SDL_GetTicks(void) { return REAL(SDL_GetTicks)()-lost; }
static void exchange(const void *pixels,int y,int rows) {
    const int stride=(screen_w+1)&~1;
    uint32_t header[]={0x31544457,++serial,(uint32_t)screen_w,(uint32_t)screen_h,
                      (uint32_t)y,(uint32_t)rows};
    send_all(header,sizeof header);
    if (rows) send_all(pixels,(size_t)stride*rows*2);
    if (pending.op) dispatch();
    Uint32 at=REAL(SDL_GetTicks)();
    unsigned char *p=(unsigned char *)&pending;
    size_t n=sizeof pending;
    while (n) {
        ssize_t k=read(0,p,n);
        if (k<0 && errno==EINTR) continue;
        if (k<=0) _exit(65);
        p+=k;
        n-=k;
    }
    if (pending.serial!=serial || pending.held>1) _exit(65);
    if (pending.held) lost+=REAL(SDL_GetTicks)()-at;
}
int SDL_PollEvent(SDL_Event *e) {
    if (pending.op) dispatch();
    return REAL(SDL_PollEvent)(e);
}
int SDL_WaitEvent(SDL_Event *e) {
    for (;;) {
        if (SDL_PollEvent(e)) return 1;
        exchange(NULL,0,0);
    }
}
Uint32 SDL_GetMouseState(int *x,int *y) {
    if (!active) return REAL(SDL_GetMouseState)(x,y);
    if (x) *x=mx;
    if (y) *y=my;
    return buttons;
}
Uint32 SDL_GetRelativeMouseState(int *x,int *y) {
    if (x) *x=dx;
    if (y) *y=dy;
    dx=dy=0;
    return buttons;
}
const Uint8 *SDL_GetKeyboardState(int *n) {
    if (n) *n=SDL_NUM_SCANCODES;
    return keys;
}
int SDL_SetWindowFullscreen(SDL_Window *w,Uint32 flags) {
    (void)flags;
    return REAL(SDL_SetWindowFullscreen)(w,0);
}
int SDL_GetCurrentDisplayMode(int d,SDL_DisplayMode *m) {
    int result=REAL(SDL_GetCurrentDisplayMode)(d,m);
    if (!result) { m->w=640; m->h=360; m->refresh_rate=60; }
    return result;
}
SDL_Window *SDL_CreateWindow(const char *t,int x,int y,int w,int h,Uint32 flags) {
    if (!w && !h) { w=640; h=360; }
    if (!((w==640 && h==360) || (w==853 && h==480))) _exit(68);
    SDL_Window *win=REAL(SDL_CreateWindow)(t,x,y,w,h,flags&~(SDL_WINDOW_FULLSCREEN_DESKTOP|SDL_WINDOW_OPENGL));
    if (win) window_id=SDL_GetWindowID(win);
    return win;
}
SDL_Renderer *SDL_CreateRenderer(SDL_Window *w,int i,Uint32 flags) {
    (void)i;
    (void)flags;
    if (live) _exit(70);
    live=REAL(SDL_CreateRenderer)(w,-1,SDL_RENDERER_SOFTWARE|SDL_RENDERER_TARGETTEXTURE);
    return live;
}
void SDL_DestroyRenderer(SDL_Renderer *r) {
    REAL(SDL_DestroyRenderer)(r);
    if (r==live) {
        live=NULL;
        screen_w=screen_h=0;
        active=buttons=dx=dy=0;
    }
}
/* The software renderer owns attached textures. Ignore redundant texture
 * cleanup from global destructors once the single renderer is gone. */
void SDL_DestroyTexture(SDL_Texture *t) {
    if (live) REAL(SDL_DestroyTexture)(t);
}
void SDL_RenderPresent(SDL_Renderer *r) {
    static uint16_t *current,*previous;
    int w=0,h=0;
    if (SDL_GetRendererOutputSize(r,&w,&h)<0 ||
        !((w==640 && h==360) || (w==853 && h==480))) _exit(68);
    int stride=(w+1)&~1;
    int reset=w!=screen_w || h!=screen_h;
    if (reset) {
        free(current);
        free(previous);
        current=calloc(stride*h,2);
        previous=calloc(stride*h,2);
        screen_w=w;
        screen_h=h;
    }
    if (!current || !previous ||
        SDL_RenderReadPixels(r,NULL,SDL_PIXELFORMAT_RGB565,current,stride*2)<0) _exit(69);
    REAL(SDL_RenderPresent)(r);
    int start=0,end=h;
    if (!reset) {
        while (start<end && !memcmp(current+start*stride,previous+start*stride,stride*2)) start++;
        while (start<end && !memcmp(current+(end-1)*stride,previous+(end-1)*stride,stride*2)) end--;
    }
    exchange(current+start*stride,start,end-start);
    uint16_t *tmp=previous;
    previous=current;
    current=tmp;
}

/* No host audio route. Report no playback device and avoid an idle mixer thread. */
SDL_AudioDeviceID SDL_OpenAudioDevice(const char *device,int capture,const SDL_AudioSpec *want,
                                      SDL_AudioSpec *got,int changes) {
    (void)device;
    (void)capture;
    (void)want;
    (void)got;
    (void)changes;
    SDL_SetError("No audio device in this profile.");
    return 0;
}
