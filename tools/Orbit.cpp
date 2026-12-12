// WinDeck / Orbit. Win32 Direct3D 9 throughput and readback test, x64.
// Frame-gap sampling, QueryPerformanceCounter and percentile selection adapted
// from the local ReactOS-ARM64-Android/guest-tools/FrameCadenceProbe/FrameCadenceProbe.c.
// This probe measures uncapped application Present throughput, not panel refresh.
// /test runs headless with a short sampling window and exits after report creation.
#define WIN32_LEAN_AND_MEAN
#define NOMINMAX
#include <windows.h>
#include <d3d9.h>
#include <cmath>
#include <cstdlib>
#include <cstdio>
#include <algorithm>
#include <vector>
#include <cstring>
#include <cwchar>
#include <string>
#include <cstdint>
#include "DeckText.h"

constexpr int W=800, H=450, VW=468, VH=450;
constexpr unsigned STEPS=512, SIDES=32, TRIS=STEPS*SIDES*2;
constexpr unsigned MAX_FRAMES=12000;
constexpr float TAU=6.28318530718f;
static HWND body;
static IDirect3DTexture9 *panel;
static bool refreshPanel=true;
static bool updatePanel();
static HFONT smallFont, normalFont, headingFont, valueFont;
static bool testing, stopped, finished, passed, saved;
static LARGE_INTEGER Frequency, Samples[MAX_FRAMES];
static unsigned completed, bright, changed;
static double elapsed, fps, p50, p95, p99;
static int progress;
static char adapter[512]="Waiting for Direct3D", status[150]="Starting the renderer";
static D3DADAPTER_IDENTIFIER9 ident;
static IDirect3D9 *api;
static IDirect3DDevice9 *gpu;
static IDirect3DVertexBuffer9 *vertices;
static IDirect3DIndexBuffer9 *indices;
static std::vector<DWORD> finalImage;
static HRESULT hr;
static const char *operation="Initialization";
static constexpr COLORREF mainText=RGB(12,28,55), accent=RGB(1,104,98), dim=RGB(46,69,99);
static RECT closeButton={495,378,765,423};

struct V {
    float x,y,z;
    V operator+(V a)const{return {x+a.x,y+a.y,z+a.z};}
    V operator-(V a)const{return {x-a.x,y-a.y,z-a.z};}
    V operator*(float d)const{return {x*d,y*d,z*d};}
    float dot(V a)const{return x*a.x+y*a.y+z*a.z;}
    V cross(V a)const{return {y*a.z-z*a.y,z*a.x-x*a.z,x*a.y-y*a.x};}
    V unit()const{return *this*(1.f/std::sqrt(dot(*this)));}
};
struct Vertex { V pos; DWORD color; };
struct Sky { float x,y,z,rhw; DWORD color; };
static V path(float u) {
    float radius=1.10f+.46f*std::cos(3*u);
    return {radius*std::cos(2*u), radius*std::sin(2*u), .64f*std::sin(3*u)};
}
static DWORD rgb(V c) {
    auto channel=[](float x)->DWORD{return (DWORD)std::clamp(x,0.f,255.f);};
    return D3DCOLOR_XRGB(channel(c.x),channel(c.y),channel(c.z));
}
template<class T> static void drop(T *&ptr){ if(ptr){ptr->Release();ptr=nullptr;} }
#define CHECK(call) do{operation=#call;hr=(call);if(FAILED(hr))return false;}while(0)
static bool createScene() {
    operation="Direct3DCreate9";
    api=Direct3DCreate9(D3D_SDK_VERSION);
    if(!api){hr=E_FAIL;return false;}
    CHECK(api->GetAdapterIdentifier(0,0,&ident));
    sprintf_s(adapter,"%s",ident.Description);
    D3DPRESENT_PARAMETERS pp={};
    pp.Windowed=TRUE; pp.hDeviceWindow=body; pp.BackBufferWidth=W; pp.BackBufferHeight=H;
    pp.BackBufferFormat=D3DFMT_X8R8G8B8; pp.SwapEffect=D3DSWAPEFFECT_DISCARD;
    pp.EnableAutoDepthStencil=TRUE; pp.AutoDepthStencilFormat=D3DFMT_D16;
    pp.PresentationInterval=D3DPRESENT_INTERVAL_IMMEDIATE;
    CHECK(api->CreateDevice(0,D3DDEVTYPE_HAL,body,D3DCREATE_HARDWARE_VERTEXPROCESSING,&pp,&gpu));
    CHECK(gpu->CreateTexture(W-VW,H,1,D3DUSAGE_DYNAMIC,D3DFMT_X8R8G8B8,D3DPOOL_DEFAULT,&panel,nullptr));
    CHECK(gpu->SetRenderState(D3DRS_LIGHTING,FALSE));
    CHECK(gpu->SetRenderState(D3DRS_CULLMODE,D3DCULL_NONE));
    CHECK(gpu->SetTextureStageState(0,D3DTSS_COLOROP,D3DTOP_SELECTARG1));
    CHECK(gpu->SetTextureStageState(0,D3DTSS_COLORARG1,D3DTA_DIFFUSE));
    CHECK(gpu->SetTextureStageState(0,D3DTSS_ALPHAOP,D3DTOP_DISABLE));
    CHECK(gpu->CreateVertexBuffer(STEPS*SIDES*sizeof(Vertex),D3DUSAGE_WRITEONLY,
          D3DFVF_XYZ|D3DFVF_DIFFUSE,D3DPOOL_DEFAULT,&vertices,nullptr));
    CHECK(gpu->CreateIndexBuffer(TRIS*3*sizeof(WORD),D3DUSAGE_WRITEONLY,
          D3DFMT_INDEX16,D3DPOOL_DEFAULT,&indices,nullptr));
    Vertex *v; WORD *i;
    CHECK(vertices->Lock(0,0,(void**)&v,0));
    CHECK(indices->Lock(0,0,(void**)&i,0));
    for(unsigned s=0;s<STEPS;s++){
        float u=TAU*s/STEPS;
        V p=path(u), t=(path(u+.0001f)-path(u-.0001f)).unit();
        V a=t.cross({0,0,1}).unit(), b=t.cross(a).unit();
        float m=.5f+.5f*std::sin(2*u+.9f);
        V pigment=V{82,69,245}*(1-m)+V{28,236,207}*m;
        float warm=std::pow(.5f+.5f*std::cos(u-4.4f),8.f);
        pigment=pigment*(1-warm)+V{255,112,82}*warm;
        for(unsigned k=0;k<SIDES;k++){
            float theta=TAU*k/SIDES;
            V n=a*std::cos(theta)+b*std::sin(theta);
            float diffuse=.29f+.76f*std::max(0.f,n.dot({-.53f,.70f,-.47f}));
            float spec=std::pow(std::max(0.f,n.dot({-.34f,.43f,-.835f})),16.f);
            float rim=std::pow(1.f-std::abs(n.z),2.8f);
            V color=pigment*diffuse+V{194,219,244}*spec+V{53,65,95}*rim;
            if(s%128==0 || s%128==1)color=color*.4f+V{135,170,170};
            *v++={p+n*.284f,rgb(color)};
            WORD x=(WORD)(s*SIDES+k), y=(WORD)(((s+1)%STEPS)*SIDES+k);
            WORD z=(WORD)(s*SIDES+(k+1)%SIDES), w=(WORD)(((s+1)%STEPS)*SIDES+(k+1)%SIDES);
            *i++=x;*i++=y;*i++=z;*i++=z;*i++=y;*i++=w;
        }
    }
    CHECK(vertices->Unlock());
    CHECK(indices->Unlock());
    return true;
}
static bool draw(float angle) {
    const Sky backdrop[4]={{-.5f,-.5f,.99f,1,0xff162643},{VW-.5f,-.5f,.99f,1,0xff0c1630},
                       {-.5f,VH-.5f,.99f,1,0xff081328},{VW-.5f,VH-.5f,.99f,1,0xff162443}};
    float c=std::cos(angle),s=std::sin(angle),q=.46f*std::sin(angle*.7f),a=std::cos(q),b=std::sin(q);
    D3DMATRIX tr={};
    tr._11=c*.48f;tr._12=s*a*.5f;tr._13=s*b*.23f;
    tr._21=-s*.48f;tr._22=c*a*.5f;tr._23=c*b*.23f;
    tr._32=-b*.50f;tr._33=a*.23f;
    tr._43=.5f;tr._44=1;
    if(refreshPanel && !updatePanel())return false;
    D3DVIEWPORT9 vp={0,0,W,H,0,1};
    CHECK(gpu->SetViewport(&vp));
    CHECK(gpu->SetTexture(0,nullptr));
    CHECK(gpu->SetTextureStageState(0,D3DTSS_COLORARG1,D3DTA_DIFFUSE));
    CHECK(gpu->Clear(0,nullptr,D3DCLEAR_TARGET|D3DCLEAR_ZBUFFER,0xff0a1123,1.f,0));
    CHECK(gpu->BeginScene());
    CHECK(gpu->SetRenderState(D3DRS_ZENABLE,D3DZB_FALSE));
    CHECK(gpu->SetFVF(D3DFVF_XYZRHW|D3DFVF_DIFFUSE));
    CHECK(gpu->DrawPrimitiveUP(D3DPT_TRIANGLESTRIP,2,backdrop,sizeof(Sky)));
    vp.Width=VW;
    CHECK(gpu->SetViewport(&vp));
    CHECK(gpu->SetRenderState(D3DRS_ZENABLE,D3DZB_TRUE));
    CHECK(gpu->SetTransform(D3DTS_WORLD,&tr));
    CHECK(gpu->SetFVF(D3DFVF_XYZ|D3DFVF_DIFFUSE));
    CHECK(gpu->SetStreamSource(0,vertices,0,sizeof(Vertex)));
    CHECK(gpu->SetIndices(indices));
    CHECK(gpu->DrawIndexedPrimitive(D3DPT_TRIANGLELIST,0,0,STEPS*SIDES,0,TRIS));
    vp.Width=W;
    CHECK(gpu->SetViewport(&vp));
    struct Quad { float x,y,z,rhw,u,v; };
    const Quad rect[4]={{VW-.5f,-.5f,0,1,0,0},{W-.5f,-.5f,0,1,1,0},
                        {VW-.5f,H-.5f,0,1,0,1},{W-.5f,H-.5f,0,1,1,1}};
    CHECK(gpu->SetRenderState(D3DRS_ZENABLE,D3DZB_FALSE));
    CHECK(gpu->SetFVF(D3DFVF_XYZRHW|D3DFVF_TEX1));
    CHECK(gpu->SetTexture(0,panel));
    CHECK(gpu->SetTextureStageState(0,D3DTSS_COLORARG1,D3DTA_TEXTURE));
    CHECK(gpu->DrawPrimitiveUP(D3DPT_TRIANGLESTRIP,2,rect,sizeof(Quad)));
    CHECK(gpu->SetTexture(0,nullptr));
    CHECK(gpu->EndScene());
    return true;
}
static bool readBack(std::vector<DWORD> &pixels) {
    IDirect3DSurface9 *src=nullptr,*cpu=nullptr;
    CHECK(gpu->GetBackBuffer(0,0,D3DBACKBUFFER_TYPE_MONO,&src));
    hr=gpu->CreateOffscreenPlainSurface(W,H,D3DFMT_X8R8G8B8,D3DPOOL_SYSTEMMEM,&cpu,nullptr);
    if(SUCCEEDED(hr))hr=gpu->GetRenderTargetData(src,cpu);
    D3DLOCKED_RECT lr={};
    if(SUCCEEDED(hr))hr=cpu->LockRect(&lr,nullptr,D3DLOCK_READONLY);
    operation="Read back render target";
    if(SUCCEEDED(hr)){
        pixels.resize(VW*VH);
        for(int row=0;row<VH;row++)std::memcpy(&pixels[row*VW],(BYTE*)lr.pBits+row*lr.Pitch,VW*4);
        cpu->UnlockRect();
    }
    drop(cpu);drop(src);
    return SUCCEEDED(hr);
}
static bool present(){
    CHECK(gpu->Present(nullptr,nullptr,nullptr,nullptr));return true;
}
static bool validate() {
    std::vector<DWORD> before,after;
    if(!draw(0.f)||!readBack(before)||!present()||!draw(.73f)||!readBack(after)||!present())return false;
    for(size_t n=0;n<after.size();n++){
        if((after[n]&0xffffff)!=(before[n]&0xffffff))changed++;
        if(GetGValue(after[n])>120 || GetRValue(after[n])>150 || GetBValue(after[n])>150)bright++;
    }
    if(bright<1000 || changed<3000){operation="3D image validation";hr=E_FAIL;return false;}
    return true;
}
static void fill(HDC dc,RECT r,COLORREF color) {
    HBRUSH br=CreateSolidBrush(color);FillRect(dc,&r,br);DeleteObject(br);
}
static void label(HDC dc,const char *t,int y,HFONT f,COLORREF color,int x=495,int right=772,
                  UINT align=DT_LEFT|DT_SINGLELINE|DT_END_ELLIPSIS) {
    RECT r={x,y,right,y+(f==valueFont?78:50)};
    SetTextColor(dc,color);
    HGDIOBJ was=SelectObject(dc,f);
    DrawTextA(dc,t,-1,&r,align|DT_NOPREFIX);
    SelectObject(dc,was);
}
static void renderText(HDC dc){
    SetBkMode(dc,TRANSPARENT);
    fill(dc,{0,0,W,H},RGB(246,249,254));
    label(dc,"WINDECK    /    DIRECT3D 9",25,smallFont,accent);
    label(dc,"Orbit",52,headingFont,mainText);
    label(dc,adapter,99,normalFont,dim,495,769,DT_WORDBREAK|DT_END_ELLIPSIS);
    fill(dc,{495,145,765,146},RGB(194,213,231));
    char text[128];
    if(completed>1)sprintf_s(text,"%.1f",fps);else strcpy_s(text,"--");
    label(dc,text,155,valueFont,mainText,493,682);
    label(dc,"Present/s",182,normalFont,dim,680,764,DT_SINGLELINE|DT_RIGHT);
    if(completed>1)sprintf_s(text,"%u calls    /    %.2f s",completed,elapsed);
    else strcpy_s(text,"32,768 triangles per frame");
    label(dc,text,224,normalFont,dim);
    if(passed)sprintf_s(text,"P95 %.2f ms     P99 %.2f ms",p95,p99);
    else strcpy_s(text,"Application submissions");
    label(dc,text,251,smallFont,dim);
    fill(dc,{495,294,765,299},RGB(194,213,231));
    COLORREF state=finished&&!passed?RGB(159,47,32):accent;
    fill(dc,{495,294,495+270*progress/100,299},state);
    label(dc,status,313,normalFont,state,495,765,DT_WORDBREAK);
    fill(dc,closeButton,RGB(99,225,204));
    label(dc,finished?"Close":"Cancel test",390,normalFont,RGB(10,39,50),495,765,DT_CENTER|DT_SINGLELINE);
}
// Single top-level HWND for DXVK. Android WSI can reject a child HWND.
// Refresh the panel texture only when the displayed measurements change.
static bool updatePanel(){
    HDC dc=CreateCompatibleDC(nullptr);
    BITMAPINFO b={};b.bmiHeader.biSize=sizeof(BITMAPINFOHEADER);
    b.bmiHeader.biWidth=W-VW;b.bmiHeader.biHeight=-H;b.bmiHeader.biPlanes=1;
    b.bmiHeader.biBitCount=32;b.bmiHeader.biCompression=BI_RGB;
    DWORD *bytes=nullptr;
    HBITMAP bm=CreateDIBSection(dc,&b,DIB_RGB_COLORS,(void**)&bytes,nullptr,0);
    if(!dc || !bm){if(dc)DeleteDC(dc);if(bm)DeleteObject(bm);hr=E_OUTOFMEMORY;operation="Create panel";return false;}
    auto old=SelectObject(dc,bm);SetViewportOrgEx(dc,-VW,0,nullptr);
    renderText(dc);GdiFlush();
    for(int i=0;i<(W-VW)*H;i++)bytes[i]|=0xff000000u;
    D3DLOCKED_RECT lock={};
    hr=panel->LockRect(0,&lock,nullptr,D3DLOCK_DISCARD);
    if(SUCCEEDED(hr)){
        for(int y=0;y<H;y++)std::memcpy((BYTE*)lock.pBits+y*lock.Pitch,bytes+y*(W-VW),(W-VW)*4);
        hr=panel->UnlockRect(0);
    }
    SelectObject(dc,old);DeleteObject(bm);DeleteDC(dc);
    refreshPanel=false;operation="Write dashboard texture";return SUCCEEDED(hr);
}
static void completedPanel(HDC real){
        // Draw into a fully opaque top-down XRGB DIB. Some compositors
        // interpret zero alpha in solid GDI brushes as a transparent area.
        HDC dc=CreateCompatibleDC(nullptr);
        BITMAPINFO ui={};ui.bmiHeader.biSize=sizeof(BITMAPINFOHEADER);
        ui.bmiHeader.biWidth=W;ui.bmiHeader.biHeight=-H;
        ui.bmiHeader.biPlanes=1;ui.bmiHeader.biBitCount=32;ui.bmiHeader.biCompression=BI_RGB;
        DWORD *p=nullptr;
        HBITMAP bitmap=CreateDIBSection(dc,&ui,DIB_RGB_COLORS,(void**)&p,nullptr,0);
        if(dc && bitmap){
            auto old=SelectObject(dc,bitmap);
            renderText(dc);GdiFlush();
            for(int i=0;i<W*H;i++)p[i]|=0xff000000u;
            SetDIBitsToDevice(real,0,0,W,H,0,0,0,H,p,&ui,DIB_RGB_COLORS);
            SelectObject(dc,old);
        }else renderText(real);
        if(bitmap)DeleteObject(bitmap);
        if(dc)DeleteDC(dc);
        if(finished && !finalImage.empty()){
            BITMAPINFO bi={};bi.bmiHeader.biSize=sizeof(BITMAPINFOHEADER);
            bi.bmiHeader.biWidth=VW;bi.bmiHeader.biHeight=-VH;bi.bmiHeader.biPlanes=1;
            bi.bmiHeader.biBitCount=32;bi.bmiHeader.biCompression=BI_RGB;
            SetDIBitsToDevice(real,0,0,VW,VH,0,0,0,VH,finalImage.data(),&bi,DIB_RGB_COLORS);
        } else {
            fill(real,{0,0,VW,VH},RGB(221,230,241));
            label(real,finished?"Direct3D unavailable":"Preparing 3D scene",195,headingFont,mainText,0,VW,DT_CENTER|DT_SINGLELINE);
            if(finished)label(real,operation,250,smallFont,dim,32,VW-32,DT_CENTER|DT_WORDBREAK);
        }
    }
static void paint(HWND w){
    PAINTSTRUCT ps;HDC real=BeginPaint(w,&ps);
    if(!gpu || finished){
        completedPanel(real);
    }
    EndPaint(w,&ps);
}
static LRESULT CALLBACK WindowProc(HWND w,UINT msg,WPARAM wp,LPARAM lp) {
    switch(msg){
        case WM_ERASEBKGND:return 1;
        case WM_PAINT:paint(w);return 0;
        case WM_LBUTTONUP:{
            POINT pt={LOWORD(lp),HIWORD(lp)};
            if(w==body && PtInRect(&closeButton,pt))stopped=true;
            return 0;
        }
        case WM_KEYDOWN: if(wp==VK_ESCAPE || (finished&&wp==VK_RETURN))stopped=true;return 0;
        case WM_CLOSE:stopped=true;return 0;
    }
    return DefWindowProcW(w,msg,wp,lp);
}
static void PumpMessages(){
    MSG m;
    while(PeekMessageW(&m,nullptr,0,0,PM_REMOVE)){
        if(m.message==WM_QUIT)stopped=true;
        TranslateMessage(&m);DispatchMessageW(&m);
    }
}
static void updateUI(){
    refreshPanel=true;
    if(gpu&&!finished)return;
    if(!testing){InvalidateRect(body,nullptr,FALSE);UpdateWindow(body);}
}
static double Milliseconds(LONGLONG ticks){return 1000.0*(double)ticks/(double)Frequency.QuadPart;}
static int CompareLongLong(const void *left,const void *right) {
    LONGLONG a=*(const LONGLONG*)left,b=*(const LONGLONG*)right;
    return (a>b)-(a<b);
}
static void metrics() {
    if(completed<2)return;
    unsigned count=completed-1u;
    std::vector<LONGLONG> gaps(count);
    for(unsigned i=0;i<count;i++)gaps[i]=Samples[i+1].QuadPart-Samples[i].QuadPart;
    qsort(gaps.data(),count,sizeof(gaps[0]),CompareLongLong);
    p50=Milliseconds(gaps[(count-1u)*50u/100u]);
    p95=Milliseconds(gaps[(count-1u)*95u/100u]);
    p99=Milliseconds(gaps[(count-1u)*99u/100u]);
}
static bool run() {
    if(!QueryPerformanceFrequency(&Frequency)||!Frequency.QuadPart){hr=E_FAIL;return false;}
    if(!createScene()||!validate())return false;
    strcpy_s(status,"Readback passed. Warming up...");
    updateUI();
    LARGE_INTEGER start,now;
    QueryPerformanceCounter(&start);
    do{
        PumpMessages();if(stopped)return false;
        QueryPerformanceCounter(&now);
        if(!draw(.73f+float(Milliseconds(now.QuadPart-start.QuadPart)*.00085))||!present())return false;
    }while(Milliseconds(now.QuadPart-start.QuadPart)<(testing?200.:1500.));
    strcpy_s(status,"Measuring 3D throughput");
    double lastUpdate=0,limit=testing?1.5:10.;
    QueryPerformanceCounter(&start);
    while(completed<MAX_FRAMES && elapsed<limit){
        PumpMessages();if(stopped)return false;
        if(!draw(2.f+float(elapsed)*.86f)||!present())return false;
        QueryPerformanceCounter(&Samples[completed]);completed++;
        elapsed=Milliseconds(Samples[completed-1].QuadPart-start.QuadPart)*.001;
        fps=elapsed>0?completed/elapsed:0;
        if(elapsed-lastUpdate>.25){
            progress=(int)std::min(100.,100.*elapsed/limit);
            updateUI();lastUpdate=elapsed;
        }
    }
    metrics();
    if(completed<2){operation="Insufficient timing samples";hr=E_FAIL;return false;}
    if(!draw(.29f)||!readBack(finalImage)||!present())return false;
    progress=100;
    return true;
}
static bool writeReport() {
    WCHAR file[MAX_PATH];DWORD length=GetModuleFileNameW(nullptr,file,MAX_PATH);
    if(!length||length>=MAX_PATH)return false;
    auto name=std::wstring(file);
    name.resize(name.find_last_of(L"\\/")+1);
    name+=testing?L"Orbit-PC-test.txt":L"Orbit-result.txt";
    FILE *f=nullptr;if(_wfopen_s(&f,name.c_str(),L"w")||!f)return false;
    SYSTEMTIME ts;GetSystemTime(&ts);
    fprintf(f,"WinDeck Orbit 1.2\nUTC=%04u-%02u-%02uT%02u:%02u:%02uZ\nResult=%s\n",
        ts.wYear,ts.wMonth,ts.wDay,ts.wHour,ts.wMinute,ts.wSecond,passed?"PASS":"FAIL");
    fprintf(f,"Mode=%s\nAPI=Direct3D9 HAL\nAdapter=%s\nVendor=0x%04lx\nDevice=0x%04lx\nDriver=%s\n",
        testing?"hidden smoke test":"windowed",adapter,ident.VendorId,ident.DeviceId,ident.Driver);
    if(!passed)fprintf(f,"FailedStep=%s\nHRESULT=0x%08lx\n",operation,(unsigned long)hr);
    fprintf(f,"TopLevelWindow=1\nRenderTarget=800x450\nSceneViewport=%dx%d\nTriangles=%u\nReadbackBrightPixels=%u\nReadbackChangedPixels=%u\n",
        VW,VH,TRIS,bright,changed);
    fprintf(f,"PresentCount=%u\nElapsedSeconds=%.6f\nPresentsPerSecond=%.3f\nGapP50ms=%.4f\nGapP95ms=%.4f\nGapP99ms=%.4f\n",
        completed,elapsed,fps,p50,p95,p99);
    fprintf(f,"Uncapped application Present rate, independent of physical panel Hz. A proxy adapter name alone does not establish hardware acceleration.\n");
    bool ok=!ferror(f);return fclose(f)==0 && ok;
}
static HFONT font(int h,int weight){
    return CreateFontW(-h,0,0,0,weight,0,0,0,DEFAULT_CHARSET,OUT_DEFAULT_PRECIS,CLIP_DEFAULT_PRECIS,
        CLEARTYPE_QUALITY,DEFAULT_PITCH|FF_SWISS,L"Arial");
}
static void testBitmap(){
    HDC dc=CreateCompatibleDC(nullptr);BITMAPINFO b={};b.bmiHeader.biSize=sizeof(BITMAPINFOHEADER);b.bmiHeader.biWidth=W;
    b.bmiHeader.biHeight=-H;b.bmiHeader.biPlanes=1;b.bmiHeader.biBitCount=32;b.bmiHeader.biCompression=BI_RGB;
    void *p=nullptr;HBITMAP bm=CreateDIBSection(dc,&b,DIB_RGB_COLORS,&p,nullptr,0);if(!bm||!dc)return;
    auto old=SelectObject(dc,bm);completedPanel(dc);GdiFlush();
    constexpr DWORD offset=sizeof(BITMAPFILEHEADER)+sizeof(BITMAPINFOHEADER);
    BITMAPFILEHEADER hdr={0x4D42,offset+W*H*4,0,0,offset};
    FILE *f=nullptr;if(!fopen_s(&f,"Orbit-PC-test.bmp","wb")){
        fwrite(&hdr,1,sizeof(hdr),f);fwrite(&b.bmiHeader,1,sizeof(b.bmiHeader),f);fwrite(p,1,W*H*4,f);fclose(f);
    }
    SelectObject(dc,old);DeleteObject(bm);DeleteDC(dc);
}
int WINAPI wWinMain(HINSTANCE app,HINSTANCE,PWSTR args,int) {
    if(!wcscmp(args,L"/paste"))return pasteDeckText();
    testing=wcsstr(args,L"/test")!=nullptr;
    SetProcessDPIAware();
    WNDCLASSW wc={};wc.hInstance=app;wc.lpfnWndProc=WindowProc;wc.lpszClassName=L"WinDeckOrbit";
    wc.hCursor=LoadCursor(nullptr,IDC_ARROW);
    if(!RegisterClassW(&wc))return 2;
    DWORD style=WS_CAPTION|WS_SYSMENU|WS_MINIMIZEBOX;
    RECT bounds={0,0,W,H};AdjustWindowRect(&bounds,style,FALSE);
    int width=bounds.right-bounds.left,height=bounds.bottom-bounds.top;
    body=CreateWindowW(wc.lpszClassName,L"Orbit  /  WinDeck",style,
        std::max(0,(GetSystemMetrics(SM_CXSCREEN)-width)/2),std::max(0,(GetSystemMetrics(SM_CYSCREEN)-height)/2),
        width,height,nullptr,nullptr,app,nullptr);
    if(!body)return 3;
    smallFont=font(15,600);normalFont=font(17,500);headingFont=font(38,700);valueFont=font(48,700);
    if(!testing){ShowWindow(body,SW_SHOWNORMAL);UpdateWindow(body);}
    passed=run();
    if(!stopped){
        saved=writeReport();
        if(passed)strcpy_s(status,saved?"3D verified. App rate only.":"3D verified. Report unavailable.");
        else sprintf_s(status,"Test failed (0x%08lx)",(unsigned long)hr);
    }
    drop(panel);drop(vertices);drop(indices);drop(gpu);drop(api);
    finished=true;
    if(testing)testBitmap();
    if(!testing && !stopped){
        updateUI();
        while(!stopped){PumpMessages();if(!stopped)WaitMessage();}
    }
    DestroyWindow(body);
    DeleteObject(smallFont);DeleteObject(normalFont);DeleteObject(headingFont);DeleteObject(valueFont);
    return passed&&saved?0:1;
}

