/* Original small Linux SDL2 drawing pad for endpoint and persistence tests.
 * No other files, third-party graphics, fonts, or network connections. */
#include <SDL.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#define LIMIT 8192u
typedef struct { uint16_t x,y; uint8_t pen,thick,start,reserved; } Point;
typedef struct { uint32_t magic,count,pen,thick; } Header;
static Header page={0x314B4E49,0,0,1};
static Point points[LIMIT];
static const Uint32 palette[]={0x1463ca,0xf05b55,0xe59916,0x078872,0x1a2a40};
static const int thickness[]={1,3,6};
static SDL_Renderer *r;
static char path[512];

static int load(void) {
    const char *home=getenv("HOME");
    if (!home || !*home || snprintf(path,sizeof(path),"%s/Ink.dat",home)>=(int)sizeof(path)) return 0;
    FILE *f=fopen(path,"rb");
    if (!f) return 1;
    int ok=fread(&page,sizeof(page),1,f)==1 && page.magic==0x314B4E49 &&
        page.count<=LIMIT && page.pen<5 && page.thick<3 &&
        fread(points,sizeof(Point),page.count,f)==page.count && fgetc(f)==EOF && !ferror(f);
    for (uint32_t k=0;ok && k<page.count;k++) {
        Point p=points[k];
        ok=p.x<640 && p.y>=56 && p.y<360 && p.pen<5 && p.thick<3 &&
            p.start<=1 && (k || p.start) && !p.reserved;
    }
    fclose(f);
    return ok;
}
static int save(void) {
    FILE *f=fopen(path,"wb");
    if (!f) return 0;
    int ok=fwrite(&page,sizeof(page),1,f)==1 && fwrite(points,sizeof(Point),page.count,f)==page.count;
    return fclose(f)==0 && ok;
}
static void color(Uint32 c) {
    SDL_SetRenderDrawColor(r,(Uint8)(c>>16),(Uint8)(c>>8),(Uint8)c,255);
}
static void box(int x,int y,int w,int h) {
    SDL_Rect b={x,y,w,h};
    SDL_RenderFillRect(r,&b);
}
static void disc(int x,int y,int radius) {
    for (int j=-radius;j<=radius;j++) {
        int i=radius;
        while (i*i+j*j>radius*radius) i--;
        SDL_RenderDrawLine(r,x-i,y+j,x+i,y+j);
    }
}
static void line(int x,int y,int x1,int y1,int radius) {
    int ax=abs(x1-x),ay=-abs(y1-y),sx=x<x1?1:-1,sy=y<y1?1:-1,err=ax+ay;
    for (;;) {
        disc(x,y,radius);
        if (x==x1 && y==y1) break;
        int k=2*err;
        if (k>=ay) {err+=ay; x+=sx;}
        if (k<=ax) {err+=ax; y+=sy;}
    }
}
static void segment(unsigned i) {
    Point p=points[i],a=points[p.start?i:i-1];
    color(palette[p.pen]);
    line(a.x,a.y,p.x,p.y,thickness[p.thick]);
}
static void toolbar(void) {
    color(0xffffff);
    box(0,0,640,51);
    color(0xd4dfeb);
    box(0,51,640,1);
    box(296,11,1,30);
    box(553,11,1,30);
    for (unsigned k=0;k<5;k++) {
        int x=34+55*k;
        color(palette[k]);
        if (page.pen==k) {
            disc(x,25,19);
            color(0xffffff);
            disc(x,25,16);
            color(palette[k]);
        }
        disc(x,25,13);
    }
    for (unsigned k=0;k<3;k++) {
        int x=356+67*k;
        if (k==page.thick) {color(0xe5edfa); disc(x,25,19);}
        color(palette[page.pen]);
        line(x-9,30,x+9,20,thickness[k]);
    }
    color(page.count ? 0x243b57 : 0xc0cada);
    line(580,23,590,14,2);
    line(580,23,590,32,2);
    line(581,23,601,23,2);
    line(601,23,607,29,2);
    line(607,29,607,36,2);
    if (page.count==LIMIT) {color(0xf05b55);box(0,50,640,2);}
}
static void render(void) {
    color(0xf8fafc);
    SDL_RenderClear(r);
    color(0xd4dfeb);
    for (int y=66;y<360;y+=20)
        for (int x=10;x<640;x+=20) box(x,y,2,2);
    for (unsigned i=0;i<page.count;i++) segment(i);
    toolbar();
}
int main(int argc,char **argv) {
    (void)argc;
    (void)argv;
    if (!load()) return 4;
    if (SDL_Init(SDL_INIT_VIDEO)<0) return 2;
    SDL_Window *w=SDL_CreateWindow("Ink pad",0,0,640,360,0);
    if (!w || !(r=SDL_CreateRenderer(w,-1,SDL_RENDERER_SOFTWARE))) return 3;
    int down=0,dirty=1;
    render();
    for (;;) {
        if (dirty) SDL_RenderPresent(r);
        dirty=0;
        SDL_Event e={0};
        if (!SDL_WaitEvent(&e)) return 5;
        if (e.type==SDL_QUIT) break;
        if (e.type==SDL_MOUSEBUTTONUP) down=0;
        int first=e.type==SDL_MOUSEBUTTONDOWN;
        if (!first && !(down && e.type==SDL_MOUSEMOTION)) continue;
        int x=first ? e.button.x : e.motion.x;
        int y=first ? e.button.y : e.motion.y;
        if (first && y<56) {
            if (x>=7 && x<282) page.pen=(x-7)/55;
            else if (x>=323 && x<524) page.thick=(x-323)/67;
            else if (x>=553 && page.count) {
                do page.count--; while (page.count && !points[page.count].start);
                render();
            }
            toolbar();
            dirty=1;
            down=0;
        } else if (y>=56 && page.count<LIMIT) {
            if (page.count && !first && x==points[page.count-1].x && y==points[page.count-1].y) continue;
            points[page.count]=(Point){x,y,page.pen,page.thick,first,0};
            segment(page.count++);
            if (page.count==1 || page.count==LIMIT) toolbar();
            down=dirty=1;
        }
    }
    int ok=save();
    SDL_DestroyRenderer(r);
    SDL_DestroyWindow(w);
    SDL_Quit();
    return ok ? 0 : 6;
}
