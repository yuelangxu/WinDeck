#define _GNU_SOURCE
#include <stdint.h>
#include <stddef.h>
#include <stdlib.h>
#include <unistd.h>
#include <errno.h>
#include <poll.h>
#include <string.h>
#include <sys/socket.h>
#include <sys/un.h>
#include <time.h>

enum { W=480, H=320, ROWS=16, TIMEOUT_MS=120000 };
static int fd;
static int64_t deadline;
static uint32_t win, gc;
static unsigned depth;
static uint8_t setup[8192];

static int64_t now(void) {
    struct timespec ts;
    if (clock_gettime(CLOCK_MONOTONIC,&ts)) _exit(5);
    return (int64_t)ts.tv_sec*1000 + ts.tv_nsec/1000000;
}

static void transfer(int writing, void *buf, size_t n) {
    unsigned char *p=buf;
    while (n) {
        int64_t ms=deadline-now();
        if (ms<=0) _exit(6);
        struct pollfd q={fd,writing ? POLLOUT:POLLIN,0};
        int r=poll(&q,1,(int)ms);
        if (!r) _exit(6);
        if (r<0 && errno==EINTR) continue;
        if (r<0 || !(q.revents & q.events)) _exit(5);
        ssize_t size=writing ? send(fd,p,n,MSG_NOSIGNAL):read(fd,p,n);
        if (size<0 && (errno==EINTR || errno==EAGAIN)) continue;
        if (size<=0) _exit(5);
        p+=size; n-=(size_t)size;
    }
}

static void packet(void *p,size_t n) {transfer(1,p,n);}
static void receive(void *p,size_t n) {transfer(0,p,n);}
static unsigned short u16(const void *p) {uint16_t x; memcpy(&x,p,2); return x;}
static uint32_t u32(const void *p) {uint32_t x; memcpy(&x,p,4); return x;}
static uint32_t pair(unsigned lo,unsigned hi) {return lo|(hi<<16);}

static int connect_private(const char *path) {
    const char suffix[]="/usr/tmp/.X11-unix/X0";
    size_t n=strlen(path);
    struct sockaddr_un addr={.sun_family=AF_UNIX};
    if (n>=sizeof(addr.sun_path) || n<sizeof(suffix) ||
        (strncmp(path,"/data/data/",11) && strncmp(path,"/data/user/",11)) ||
        strcmp(path+n-(sizeof(suffix)-1),suffix) ||
        strstr(path,"//") || strstr(path,"/../") || strstr(path,"/./")) return 2;
    memcpy(addr.sun_path,path,n+1);
    fd=socket(AF_UNIX,SOCK_STREAM|SOCK_NONBLOCK|SOCK_CLOEXEC,0);
    if (fd<0 || connect(fd,(struct sockaddr*)&addr,offsetof(struct sockaddr_un,sun_path)+n+1)) return 3;
    struct ucred peer;
    socklen_t len=sizeof(peer);
    if (getsockopt(fd,SOL_SOCKET,SO_PEERCRED,&peer,&len) ||
        len!=sizeof(peer) || peer.uid!=getuid()) return 3;
    return 0;
}

static void property(unsigned atom,unsigned type,unsigned bits,unsigned units,const void *data) {
    uint32_t p[15]={0,win,atom,type,bits,units};
    unsigned bytes=units*(bits/8), words=6+(bytes+3)/4;
    if (words>15) _exit(4);
    p[0]=pair(18,words);
    memcpy(&p[6],data,bytes);
    packet(p,4*words);
}

static void initialize(void) {
    uint8_t hello[12]={'l',0,11};
    packet(hello,sizeof hello);
    receive(hello,8);
    unsigned size=u16(hello+6)*4;
    if (hello[0]!=1 || u16(hello+2)!=11 || size>sizeof(setup) || size<72) _exit(4);
    receive(setup,size);
    unsigned offset=32 + ((u16(setup+16)+3)&~3u) + 8*setup[21];
    if (!setup[20] || setup[22] || offset+40>size || u16(setup+18)<W*ROWS+6) _exit(4);
    const uint8_t *s=setup+offset;
    unsigned w=u16(s+20), h=u16(s+22), base=u32(setup+4);
    depth=s[38];
    if (w<W || h<H || w>32767 || h>32767 || !base || (base&3) ||
        (u32(setup+8)&3)!=3 || (depth!=32 && depth!=24)) _exit(4);
    win=base|1; gc=base|2;
    // Override redirect allows direct mapping. Select ButtonPress, Exposure and StructureNotify.
    uint32_t create[]={pair(1|(depth<<8),10),win,u32(s),pair((w-W)/2,(h-H)/2),
                       pair(W,H),pair(0,1),u32(s+32),0xa00,1,0x28004};
    packet(create,sizeof create);
    const uint32_t hints[9]={1u<<6,0,0,0,0,0,0,0,win};
    property(39,31,8,6,"Mosaic");
    property(67,31,8,14,"Mosaic\0Mosaic");
    property(35,35,32,9,hints);
    uint32_t map[]={pair(55,4),gc,win,0,pair(8,2),win};
    packet(map,sizeof map);
}

static const uint32_t palettes[][6]={
    {0x162b49,0xff7656,0xffcd52,0x37c7ae,0xffefd1,0x477cde},
    {0x25214a,0xe56cac,0xffad6e,0x9689ff,0xffe0db,0x49cfe1},
    {0x0c3437,0x53ad80,0xb5df60,0xf2b453,0xfff4cc,0x2f8187},
    {0x331d36,0xd44160,0xf78c56,0x8d5caa,0xffddaa,0x47b5ae}
};
static const uint8_t letters[26][7]={
    ['A'-65]={14,17,17,31,17,17,17}, ['C'-65]={15,16,16,16,16,16,15},
    ['E'-65]={31,16,16,30,16,16,31}, ['I'-65]={31,4,4,4,4,4,31},
    ['L'-65]={16,16,16,16,16,16,31}, ['M'-65]={17,27,21,21,17,17,17},
    ['O'-65]={14,17,17,17,17,17,14}, ['P'-65]={30,17,17,30,16,16,16},
    ['R'-65]={30,17,17,30,20,18,17}, ['S'-65]={15,16,16,14,1,1,30},
    ['T'-65]={31,4,4,4,4,4,4}
};
static void label(uint32_t *row, int x,int y,int scale,const char *s,uint32_t color) {
    if (y<0 || y>=scale*7) return;
    for (;*s;s++,x+=scale*7) {
        if (*s==' ') continue;
        unsigned bits=letters[*s-'A'][y/scale];
        for (int j=0;j<5*scale;j++)
            if (bits&(16u>>(j/scale))) row[x+j]=color|0xff000000u;
    }
}
static int sq(int t) {return t*t;}
static uint32_t tile(int x,int y,const uint32_t *pal) {
    static const uint8_t pattern[18][3]={
        {0,1,2},{3,4,0},{5,0,3},{2,4,5},{1,3,1},{4,1,0},
        {6,4,5},{2,1,2},{0,5,4},{4,3,0},{7,2,4},{1,5,3},
        {3,3,0},{5,4,1},{6,2,3},{0,0,1},{2,5,0},{7,4,2}
    };
    const uint8_t *t=pattern[(y/72)*6+x/72];
    x%=72;y%=72;
    int d=sq(x-36)+sq(y-36),inside;
    switch(t[0]){
        case 0:inside=d<29*29;break;
        case 1:inside=x+y<72;break;
        case 2:inside=sq(x)+sq(y)<72*72;break;
        case 3:inside=abs(x-36)+abs(y-36)<36;break;
        case 4:inside=d<35*35 && d>19*19;break;
        case 5:inside=(x+y)%36<18;break;
        case 6:inside=sq(x-72)+sq(y-72)<72*72;break;
        default:inside=(x<36)==(y<36);break;
    }
    return pal[t[1+inside]];
}

static void draw(unsigned theme) {
    const uint32_t *pal=palettes[theme];
    static uint32_t msg[6+W*ROWS];
    msg[0]=pair(72|(2u<<8),6+W*ROWS);
    msg[1]=win;msg[2]=gc;msg[3]=pair(W,ROWS);msg[5]=depth<<8;
    for (int top=0;top<H;top+=ROWS) {
        msg[4]=pair(0,top);
        for (int i=0;i<ROWS;i++) {
            int y=top+i;
            uint32_t *row=&msg[6+i*W];
            for (int x=0;x<W;x++) {
                uint32_t color=pal[0];
                if (y>=56 && y<272 && x>=24 && x<456) color=tile(x-24,y-56,pal);
                else if (y<56 && x>=416) {
                    int dx=abs(x-442),dy=abs(y-28);
                    if (dx*dx+dy*dy<19*19) color=pal[1];
                    if (dx<10 && dy<10 && abs(dx-dy)<=2) color=pal[0];
                } else if (y>=272 && x>=352 && x<456) {
                    unsigned dot=(x-352)/26;
                    if (sq((x-352)%26-13)+sq(y-296)<sq(dot==theme?8:5))
                        color=pal[dot==theme?2:5];
                }
                row[x]=color|0xff000000u;
            }
            label(row,24,y-17,3,"MOSAIC",pal[4]);
            label(row,24,y-289,2,"TAP TO RECOLOR",pal[4]);
        }
        packet(msg,sizeof msg);
    }
    // A reply to GetInputFocus confirms the preceding PutImage requests were processed.
    uint32_t sync=pair(43,1);
    packet(&sync,sizeof sync);
}

int main(int argc,char **argv) {
    if (argc!=2) return 2;
    deadline=now()+TIMEOUT_MS;
    int err=connect_private(argv[1]);
    if (err) return err;
    initialize();
    unsigned theme=0,changed=0,ready=0,paint=0;
    for (;;) {
        uint8_t ev[32];
        receive(ev,sizeof ev);
        unsigned type=ev[0]&127;
        if (type==0) return 7;
        if (type==1) {
            if (u32(ev+4)) return 7;
            if (!ready) {write(1,"READY\n",6);ready=1;}
            else if (!changed && paint) {write(1,"CHANGED\n",8);changed=1;}
        } else if (type==12 && u32(ev+4)==win && !u16(ev+16)) draw(theme);
        else if (type==4 && u32(ev+12)==win) {
            int x=(int16_t)u16(ev+24), y=(int16_t)u16(ev+26);
            if (x<0 || y<0 || x>=W || y>=H) continue;
            if (ev[1]==3 || (ev[1]==1 && x>=416 && y<64)) break;
            if (ev[1]!=1) continue;
            theme=(theme+1)&3;
            paint=1;
            draw(theme);
        } else if ((type==17 || type==18) && u32(ev+8)==win) break;
    }
    close(fd);
    return 0;
}

