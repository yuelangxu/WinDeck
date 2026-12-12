// SPDX-License-Identifier: MIT
// Original headless image loader. The host previews a snapshot at CGImage creation.
#define QOI_IMPLEMENTATION
#include "qoi.h"

typedef void *Handle;
Handle CGDataProviderCreateWithData(void *,const void *,size_t,void (*)(void *,const void *,size_t));
Handle CGColorSpaceCreateDeviceRGB(void);
Handle CGImageCreate(size_t,size_t,size_t,size_t,size_t,Handle,unsigned,Handle,const double *,_Bool,int);
void CGImageRelease(Handle);
void CGColorSpaceRelease(Handle);
void CGDataProviderRelease(Handle);
enum { alphaLast=3, order32Big=0x4000 };
int main(void) {
    qoi_desc desc;
    void *rgba=qoi_read("Input.qoi",&desc,4);
    if(!rgba)return 1;
    size_t row=4*desc.width;
    Handle data=CGDataProviderCreateWithData(NULL,rgba,row*desc.height,NULL);
    Handle rgb=CGColorSpaceCreateDeviceRGB();
    Handle image=CGImageCreate(desc.width,desc.height,8,32,row,rgb,alphaLast|order32Big,data,NULL,0,0);
    if(!image)return 2;
    CGImageRelease(image);
    CGColorSpaceRelease(rgb);
    CGDataProviderRelease(data);
    free(rgba);
    return 0;
}
