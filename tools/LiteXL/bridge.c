/* WinDeck Lite XL display and input module. Loaded only by the fixed profile.
 * SDL and the editor are the original Alpine binaries. No host path parameters. */
#include <stdint.h>
#include <stdlib.h>
#include <stdio.h>
#include <string.h>
#include <unistd.h>
#include <errno.h>
#include <SDL.h>
#include <lua.h>
#include <lauxlib.h>
#include "meta.h"

enum { MAX_W=960,MAX_H=640,MAX_TEXT=4096 };
enum { VIEW=1, TAP, INPUT, UNDO, REDO, STAGE, ACK, CLOSE, BACKSPACE, SCROLL, WORD,
       ALL, LEFT, RIGHT, UP, DOWN, ENTER, PRESS, MOVE, RELEASE, SYNC, KEY, COPY, CUT, FIND, SELECT };
struct request {
    uint32_t magic,seq,op;
    int32_t a,b;
    uint32_t len;
};
struct response {
    uint32_t magic,seq,code,flags,width,height,line,column,length;
    int32_t x,y;
    uint32_t step,top,bottom,count,bytes;
};
_Static_assert(sizeof(struct request)==24 && sizeof(struct response)==64,"wire");
static SDL_Window *window;
static uint32_t window_id;
static uint32_t seq;
static int width,height;
static uint32_t last[MAX_W*MAX_H],data[MAX_W*MAX_H+2*MAX_H+16];
static size_t taken;
static char text[MAX_TEXT+1];

static void send_all(const void *ptr,size_t n) {
    const char *at=ptr;
    while(n) {
        ssize_t s=write(STDOUT_FILENO,at,n);
        if(s<0 && errno==EINTR)continue;
        if(s<=0)_exit(32);
        n-=(size_t)s; at+=s;
    }
}
static void read_all(void *ptr,size_t n) {
    char *at=ptr;
    while(n) {
        ssize_t s=read(STDIN_FILENO,at,n);
        if(s<0 && errno==EINTR)continue;
        if(s<=0)_exit(30);
        n-=(size_t)s; at+=s;
    }
}
static int receive(lua_State *L) {
    struct request q;
    read_all(&q,sizeof(q));
    if(q.magic!=0x32514c58 || q.seq!=++seq || !q.op || q.op>SELECT ||
       (seq==1 && q.op!=VIEW) || q.len>MAX_TEXT || (q.op==FIND && q.len>256))_exit(31);
    /* A bounded display name may accompany the initial VIEW and positive
       ACK. It is never used for a filesystem operation. */
    int label=(q.op==VIEW && seq==1) || (q.op==ACK && q.a==1);
    if(label) {
        if(q.len>512)_exit(31);
    } else if((q.len!=0)!=(q.op==INPUT || q.op==FIND))_exit(31);
    if(q.op==VIEW && (q.a<240 || q.a>MAX_W || q.b<160 || q.b>MAX_H))_exit(31);
    if(q.op==ACK && q.a!=0 && q.a!=1)_exit(31);
    if(q.op==SCROLL && (q.a<-4096 || q.a>4096 || q.b<-4096 || q.b>4096))_exit(31);
    if(q.len) {
        read_all(text,q.len);
        for(uint32_t n=0;n<q.len;n++) {
            unsigned char c=text[n];
            if(label && (c<32 || c=='/' || c=='\\'))_exit(31);
            if((c<32 && c!=9 && c!=10) || c==127)_exit(31);
        }
    }
    lua_pushinteger(L,q.op);lua_pushinteger(L,q.a);lua_pushinteger(L,q.b);
    lua_pushlstring(L,text,q.len);
    return 4;
}
static SDL_Surface *surface(void) {
    SDL_Surface *s=SDL_GetWindowSurface(window);
    if(!s || s->w<240 || s->h<160 || s->w>MAX_W || s->h>MAX_H ||
       s->pitch<s->w*4 || s->format->BytesPerPixel!=4 ||
       s->format->Rmask!=0x00ff0000 || s->format->Gmask!=0x0000ff00 ||
       s->format->Bmask!=0xff || !s->pixels)_exit(35);
    return s;
}
static int size_window(lua_State *L) {
    int w=(int)luaL_checkinteger(L,1),h=(int)luaL_checkinteger(L,2);
    if(w<240 || w>MAX_W || h<160 || h>MAX_H)_exit(33);
    SDL_SetWindowSize(window,w,h);
    SDL_ShowWindow(window);
    SDL_StartTextInput();
    SDL_Surface *s=surface();
    if(s->w!=w || s->h!=h)_exit(34);
    width=height=0;
    return 0;
}
static void emit(uint32_t n) {
    if(taken>=sizeof(data)/sizeof(*data))_exit(38);
    data[taken++]=n;
}
static size_t copies(const uint32_t *row,size_t pos,size_t end) {
    size_t n=pos+1;
    while(n<end && row[n]==row[pos])n++;
    return n-pos;
}
static void pack(struct response *h, const uint32_t *row,size_t start,size_t end) {
    size_t p=0;
    while(p<end) {
        size_t run=copies(row,p,end);
        emit((uint32_t)(start+p));
        if(run>=6) {
            emit((uint32_t)-(int32_t)run);
            emit(row[p]|0xff000000u);
            p+=run;
        } else {
            size_t first=p;p+=run;
            while(p<end) {
                run=copies(row,p,end);
                if(run>=6)break;
                p+=run;
            }
            emit((uint32_t)(p-first));
            for(size_t j=first;j<p;j++)emit(row[j]|0xff000000u);
        }
        h->count++;
    }
}
static int frame(lua_State *L) {
    SDL_Surface *s=surface();
    struct response h={
        .magic=0x32524c58,.seq=seq,.code=luaL_checkinteger(L,1),.flags=luaL_checkinteger(L,2),
        .width=s->w,.height=s->h,.line=luaL_checkinteger(L,3),.column=luaL_checkinteger(L,4),
        .length=luaL_checkinteger(L,5),.x=luaL_checkinteger(L,6),.y=luaL_checkinteger(L,7),
        .step=luaL_checkinteger(L,8),.top=luaL_checkinteger(L,9),.bottom=luaL_checkinteger(L,10)};
    int full=s->w!=width || s->h!=height;
    width=s->w;height=s->h;taken=0;
    if(SDL_LockSurface(s)<0)_exit(36);
    for(int y=0;y<height;y++) {
        const uint32_t *row=(const uint32_t *)((const uint8_t*)s->pixels+y*s->pitch);
        uint32_t *old=last+y*width;
        size_t n=(size_t)width*sizeof(uint32_t);
        if(!full && !memcmp(old,row,n))continue;
        memcpy(old,row,n);
        pack(&h,row,(size_t)y*width,width);
    }
    SDL_UnlockSurface(s);
    h.bytes=(uint32_t)taken*4;
    size_t n=0;
    const char *clipboard=luaL_checklstring(L,11,&n);
    if(n>32768 || ((h.code==7)!=(n>0)))_exit(40);
    state.extra=(uint32_t)n;state.lines=(uint32_t)luaL_checkinteger(L,12);
    state.heap=(uint32_t)luaL_checkinteger(L,13);
    send_all(&h,sizeof(h));
    send_all(&state,32+state.left+state.right+state.marked);
    send_all(clipboard,n);
    send_all(data,h.bytes);
    return 0;
}
static void push(SDL_Event *event) {
    if(SDL_PushEvent(event)!=1)_exit(37);
}
static int pointer(lua_State *L) {
    int op=luaL_checkinteger(L,1),x=luaL_checkinteger(L,2),y=luaL_checkinteger(L,3);
    if(x<0 || x>=width || y<0 || y>=height)_exit(39);
    SDL_Event e={0};
    if(op==MOVE) {
        e.type=SDL_MOUSEMOTION;
        e.motion.windowID=window_id;e.motion.state=SDL_BUTTON_LMASK;
        e.motion.x=x;e.motion.y=y;
        push(&e);return 0;
    }
    e.button.windowID=window_id;
    e.button.button=SDL_BUTTON_LEFT;e.button.x=x;e.button.y=y;
    e.button.clicks=op==WORD ? 2:1;
    if(op!=RELEASE) {
        e.type=SDL_MOUSEBUTTONDOWN;e.button.state=SDL_PRESSED;push(&e);
    }
    if(op!=PRESS) {
        e.type=SDL_MOUSEBUTTONUP;e.button.state=SDL_RELEASED;push(&e);
    }
    return 0;
}
static int input(lua_State *L) {
    size_t len;
    const char *p=luaL_checklstring(L,1,&len);
    if(!len || len>MAX_TEXT)_exit(39);
    while(len) {
        SDL_Event e={0};
        e.type=SDL_TEXTINPUT;e.text.windowID=window_id;
        size_t n=len<sizeof(e.text.text)?len:sizeof(e.text.text)-1;
        while(n<len && n && (p[n]&0xc0)==0x80)n--;
        if(!n)_exit(39);
        memcpy(e.text.text,p,n);e.text.text[n]=0;
        push(&e);len-=n;p+=n;
    }
    return 0;
}
__attribute__((visibility("default"))) int luaopen_wdbridge(lua_State *L) {
    const char *driver=SDL_GetCurrentVideoDriver();
    if(!driver || strcmp(driver,"dummy"))_exit(41);
    for(window_id=1;window_id<=16;window_id++)if((window=SDL_GetWindowFromID(window_id)))break;
    if(!window)_exit(42);
    static const luaL_Reg hooks[]={{"receive",receive},{"frame",frame},{"size",size_window},
                                  {"pointer",pointer},{"input",input},
                                  {"context",ime_snapshot},{"seek",ime_seek},{NULL,NULL}};
    luaL_newlib(L,hooks);
    return 1;
}
