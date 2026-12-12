// WinDeck / Direct3D 11, derived from the Mint-GPU-Lab 2x2 texture test
// scp-system-graphics/d3d11-entry/owned.cpp and owned.hlsl.
// Removed the PC-specific PCI and binary allowlist (no longer on that VM).
// Driver identity and module file names are recorded, never assumed from the GPU label.
#define WIN32_LEAN_AND_MEAN
#define NOMINMAX
#include <windows.h>
#include <d3d11.h>
#include <dxgi.h>
#include <wrl/client.h>
#include <algorithm>
#include <cstdio>
#include <cstring>
#include <cwchar>
#include <cstdint>
#include <array>
#include <vector>
#include <cstdarg>
#include <string>
#include "vs.inc"
#include "ps.inc"
#include "view.inc"
using Microsoft::WRL::ComPtr;
static FILE* receipt=nullptr;
static constexpr int W=800,H=450,VW=464;
static DWORD pixels[VW*H];
static bool done=false, passed=false, saved=false, testing=false;
static HFONT font, smallFont, heading, value;
static RECT closeRect={494,381,770,424};
static WCHAR adapterName[180]=L"Waiting for a graphics adapter";
static char detail[130]="Starting Direct3D 11";
static char feature[80]="Shader Model 5";
static int emit(const char *fmt,...){
    if(!receipt)return 0;
    va_list a;va_start(a,fmt);int n=vfprintf(receipt,fmt,a);va_end(a);fflush(receipt);return n;
}
static int failed(const char *s,HRESULT hr,int rc){
    sprintf_s(detail,"%s (0x%08lx)",s,(unsigned long)hr);
    emit("Failure=%s\nHRESULT=0x%08lx\n",s,(unsigned long)hr);
    return rc;
}
static void fileInfo(const char *key, HMODULE dll){
    WCHAR file[1024]={};char utf8[4096]={};
    if(!dll || !GetModuleFileNameW(dll,file,1024))return;
    WideCharToMultiByte(CP_UTF8,0,file,-1,utf8,sizeof utf8,nullptr,nullptr);
    emit("%s=%s\n",key,utf8);
}
static int check(){
    HMODULE d11=LoadLibraryW(L"d3d11.dll"), dxgi=LoadLibraryW(L"dxgi.dll");
    if(!d11||!dxgi)return failed("Load D3D11 and DXGI",HRESULT_FROM_WIN32(ERROR_MOD_NOT_FOUND),2);
    fileInfo("D3D11Module",d11);fileInfo("DXGIModule",dxgi);
    auto makeFactory=reinterpret_cast<decltype(&CreateDXGIFactory1)>(GetProcAddress(dxgi,"CreateDXGIFactory1"));
    auto makeDevice=reinterpret_cast<decltype(&D3D11CreateDevice)>(GetProcAddress(d11,"D3D11CreateDevice"));
    if(!makeFactory||!makeDevice)return failed("Load DXGI exports",E_NOTIMPL,3);
    ComPtr<IDXGIFactory1> factory;HRESULT e=makeFactory(IID_PPV_ARGS(&factory));
    if(FAILED(e))return failed("Create DXGI factory",e,4);
    for(UINT i=0;i<8;i++){
        ComPtr<IDXGIAdapter> a;e=factory->EnumAdapters(i,&a);
        if(FAILED(e))break;
        DXGI_ADAPTER_DESC id={};
        if(SUCCEEDED(a->GetDesc(&id))){
            char utf8[512]={};WideCharToMultiByte(CP_UTF8,0,id.Description,-1,utf8,sizeof utf8,nullptr,nullptr);
            emit("Adapter%u=%s (vendor %04x / device %04x)\n",i,utf8,id.VendorId,id.DeviceId);
        }
    }
    D3D_FEATURE_LEVEL levels[]={D3D_FEATURE_LEVEL_11_1,D3D_FEATURE_LEVEL_11_0,D3D_FEATURE_LEVEL_10_1,D3D_FEATURE_LEVEL_10_0};
    ComPtr<ID3D11Device>d;ComPtr<ID3D11DeviceContext>c;D3D_FEATURE_LEVEL level{};
    e=makeDevice(nullptr,D3D_DRIVER_TYPE_HARDWARE,nullptr,0,levels,4,D3D11_SDK_VERSION,&d,&level,&c);
    if(e==E_INVALIDARG)e=makeDevice(nullptr,D3D_DRIVER_TYPE_HARDWARE,nullptr,0,levels+1,3,D3D11_SDK_VERSION,&d,&level,&c);
    if(FAILED(e))return failed("Create D3D11 device",e,5);
    ComPtr<IDXGIDevice> gd;ComPtr<IDXGIAdapter> adapter;DXGI_ADAPTER_DESC desc{};
    if(FAILED(e=d.As(&gd))||FAILED(e=gd->GetAdapter(&adapter))||FAILED(e=adapter->GetDesc(&desc)))return failed("Device adapter",e,6);
    wcscpy_s(adapterName,desc.Description);
    char utf8[512]={};WideCharToMultiByte(CP_UTF8,0,adapterName,-1,utf8,sizeof utf8,nullptr,nullptr);
    emit("Selected=%s\nVendor=0x%04x\nDevice=0x%04x\nFeatureLevel=0x%04x\n",utf8,desc.VendorId,desc.DeviceId,(unsigned)level);
    fileInfo("WineVulkan",GetModuleHandleW(L"winevulkan.dll"));
    fileInfo("VulkanLoader",GetModuleHandleW(L"vulkan-1.dll"));
    sprintf_s(feature,"Feature level %u.%u    /    SM 5",(unsigned)level>>12,((unsigned)level>>8)&15);
    if(level<D3D_FEATURE_LEVEL_11_0)return failed("Feature level below 11.0",E_NOTIMPL,8);
  static constexpr std::array<unsigned char,16> rgba={209,35,71,255, 11,207,63,255, 51,81,221,255, 247,143,13,255};
  D3D11_TEXTURE2D_DESC src{};src.Width=src.Height=2;src.MipLevels=src.ArraySize=1;src.Format=DXGI_FORMAT_R8G8B8A8_UNORM;src.SampleDesc.Count=1;src.Usage=D3D11_USAGE_IMMUTABLE;src.BindFlags=D3D11_BIND_SHADER_RESOURCE;
  D3D11_SUBRESOURCE_DATA init{rgba.data(),8,16};ComPtr<ID3D11Texture2D> texture,out,read;ComPtr<ID3D11ShaderResourceView> srv;ComPtr<ID3D11RenderTargetView> rtv;
  if(FAILED(e=d->CreateTexture2D(&src,&init,&texture))||FAILED(e=d->CreateShaderResourceView(texture.Get(),nullptr,&srv)))return failed("SourceTexture",e,9);
  src.Width=src.Height=64;src.Usage=D3D11_USAGE_DEFAULT;src.BindFlags=D3D11_BIND_RENDER_TARGET | D3D11_BIND_SHADER_RESOURCE;
  if(FAILED(e=d->CreateTexture2D(&src,nullptr,&out))||FAILED(e=d->CreateRenderTargetView(out.Get(),nullptr,&rtv)))return failed("Target",e,10);
  src.BindFlags=0;src.CPUAccessFlags=D3D11_CPU_ACCESS_READ;src.Usage=D3D11_USAGE_STAGING;if(FAILED(e=d->CreateTexture2D(&src,nullptr,&read)))return failed("Staging",e,11);
  ComPtr<ID3D11VertexShader> vs;ComPtr<ID3D11PixelShader> ps;ComPtr<ID3D11RasterizerState> rs;
  D3D11_RASTERIZER_DESC raster{};raster.FillMode=D3D11_FILL_SOLID;raster.CullMode=D3D11_CULL_NONE;raster.DepthClipEnable=TRUE;
  if(FAILED(e=d->CreateVertexShader(kVs,sizeof(kVs),nullptr,&vs))||FAILED(e=d->CreatePixelShader(kPs,sizeof(kPs),nullptr,&ps))||FAILED(e=d->CreateRasterizerState(&raster,&rs)))return failed("Pipeline",e,12);
  const float clear[]={0,0,0,1};c->ClearRenderTargetView(rtv.Get(),clear);D3D11_VIEWPORT view{0,0,64,64,0,1};c->RSSetViewports(1,&view);c->RSSetState(rs.Get());c->OMSetRenderTargets(1,rtv.GetAddressOf(),nullptr);
  c->VSSetShader(vs.Get(),nullptr,0);c->PSSetShader(ps.Get(),nullptr,0);c->PSSetShaderResources(0,1,srv.GetAddressOf());c->IASetPrimitiveTopology(D3D11_PRIMITIVE_TOPOLOGY_TRIANGLELIST);c->Draw(3,0);c->OMSetRenderTargets(0,nullptr,nullptr);
  c->CopyResource(read.Get(),out.Get());D3D11_MAPPED_SUBRESOURCE mapped{};
  if(FAILED(e=c->Map(read.Get(),0,D3D11_MAP_READ,0,&mapped)))return failed("ReadbackMap",e,13);
  unsigned bad=0;for(unsigned y=0;y<64;y++)for(unsigned x=0;x<64;x++){const auto*p=(const uint8_t*)mapped.pData+y*mapped.RowPitch+4*x;bad+=memcmp(p,&rgba[4*((x/32)+2*(y/32))],4)!=0;}

    c->Unmap(read.Get(),0);
    e=d->GetDeviceRemovedReason();
    emit("SourceTexture=2x2 RGBA8\nFirstTarget=64x64 RGBA8\nPixels=4096\nMismatched=%u\nDeviceStatus=0x%08lx\n",bad,(unsigned long)e);
    if(bad||FAILED(e))return failed("Texture readback mismatch",FAILED(e)?e:E_FAIL,14);
    // Second draw visualizes the actual validated texture with a pixel shader.
    ComPtr<ID3D11Texture2D> visual,staging;
    ComPtr<ID3D11RenderTargetView> imageTarget;
    ComPtr<ID3D11ShaderResourceView> sampled;
    ComPtr<ID3D11PixelShader> shading;
    src.Width=VW;src.Height=H;src.CPUAccessFlags=0;src.Usage=D3D11_USAGE_DEFAULT;src.BindFlags=D3D11_BIND_RENDER_TARGET;
    if(FAILED(e=d->CreateTexture2D(&src,nullptr,&visual)) ||
       FAILED(e=d->CreateRenderTargetView(visual.Get(),nullptr,&imageTarget)) ||
       FAILED(e=d->CreateShaderResourceView(out.Get(),nullptr,&sampled)) ||
       FAILED(e=d->CreatePixelShader(kView,sizeof(kView),nullptr,&shading)))return failed("Create tile view",e,15);
    src.BindFlags=0;src.CPUAccessFlags=D3D11_CPU_ACCESS_READ;src.Usage=D3D11_USAGE_STAGING;
    if(FAILED(e=d->CreateTexture2D(&src,nullptr,&staging)))return failed("Tile staging",e,16);
    view.Width=(float)VW;view.Height=(float)H;
    c->RSSetViewports(1,&view);
    c->OMSetRenderTargets(1,imageTarget.GetAddressOf(),nullptr);
    c->PSSetShader(shading.Get(),nullptr,0);c->PSSetShaderResources(0,1,sampled.GetAddressOf());
    c->Draw(3,0);c->OMSetRenderTargets(0,nullptr,nullptr);c->CopyResource(staging.Get(),visual.Get());
    if(FAILED(e=c->Map(staging.Get(),0,D3D11_MAP_READ,0,&mapped)))return failed("Tile readback",e,17);
    for(unsigned y=0;y<H;y++)for(unsigned x=0;x<VW;x++){
        auto *p=(const uint8_t*)mapped.pData+y*mapped.RowPitch+4*x;
        pixels[y*VW+x]=((DWORD)p[0]<<16)|((DWORD)p[1]<<8)|p[2];
    }
    c->Unmap(staging.Get(),0);
    unsigned correct=0;
    for(int i=0;i<4;i++){
        int x=(i%2)?88:-88, y=(i/2)?88:-88;
        int xx=232+(int)(x*.989949-y*.141421), yy=225+(int)(x*.141421+y*.989949);
        DWORD expect=((DWORD)rgba[i*4]<<16)|((DWORD)rgba[i*4+1]<<8)|rgba[i*4+2];
        if(pixels[yy*VW+xx]==expect)correct++;
    }
    emit("SecondTarget=%dx%d RGBA8\nTileCentersMatched=%u/4\n",VW,H,correct);
    e=d->GetDeviceRemovedReason();
    if(correct!=4||FAILED(e))return failed("Verify tile centers",FAILED(e)?e:E_FAIL,18);
    return 0;
}
static constexpr COLORREF light=RGB(12,28,55), mint=RGB(1,104,98), pale=RGB(46,69,99);
static void box(HDC dc,RECT r,COLORREF col){HBRUSH b=CreateSolidBrush(col);FillRect(dc,&r,b);DeleteObject(b);}
static void label(HDC dc,const char *s,int y,HFONT f,COLORREF col,int l=494,int r=770,UINT flags=DT_LEFT|DT_SINGLELINE|DT_END_ELLIPSIS){
    SetTextColor(dc,col);RECT area={l,y,r,y+(f==value?78:48)};auto old=SelectObject(dc,f);
    DrawTextA(dc,s,-1,&area,flags|DT_NOPREFIX);SelectObject(dc,old);
}
static void render(HDC dc){
    box(dc,{0,0,W,H},RGB(246,249,254));
    SetBkMode(dc,TRANSPARENT);
    if(passed){
        BITMAPINFO info={};info.bmiHeader.biSize=sizeof(BITMAPINFOHEADER);
        info.bmiHeader.biWidth=VW;info.bmiHeader.biHeight=-H;
        info.bmiHeader.biPlanes=1;info.bmiHeader.biBitCount=32;info.bmiHeader.biCompression=BI_RGB;
        SetDIBitsToDevice(dc,0,0,VW,H,0,0,0,H,pixels,&info,DIB_RGB_COLORS);
    }else{
        box(dc,{0,0,VW,H},RGB(221,230,241));
        label(dc,done?"Test incomplete":"Testing shaders",176,heading,light,0,VW,DT_CENTER|DT_SINGLELINE);
        label(dc,detail,233,font,pale,30,VW-30,DT_CENTER|DT_WORDBREAK);
    }
    label(dc,"WINDECK    /    DIRECT3D 11",26,smallFont,mint);
    label(dc,"Shader test",49,heading,light);
    RECT ad={494,101,774,149};auto old=SelectObject(dc,font);SetTextColor(dc,pale);
    DrawTextW(dc,adapterName,-1,&ad,DT_WORDBREAK|DT_END_ELLIPSIS|DT_NOPREFIX);SelectObject(dc,old);
    box(dc,{494,153,770,154},RGB(194,213,231));
    label(dc,passed?"4,096":done?"Failed":"...",162,value,passed?light:RGB(159,47,32));
    label(dc,passed?"of 4,096 pixels matched":"Texture readback",233,font,pale);
    label(dc,feature,264,smallFont,pale);
    if(passed){
        const COLORREF colors[]={RGB(209,35,71),RGB(11,207,63),RGB(51,81,221),RGB(247,143,13)};
        for(int n=0;n<4;n++)box(dc,{494+70*n,303,560+70*n,314},colors[n]);
    }
    label(dc,!done?"Checking both passes...":passed?(saved?"Verified. Report saved.":"Verified. Could not save report."):(saved?"See D3D11-result.txt":"Could not write a report."),329,font,passed?mint:pale,494,770,DT_WORDBREAK);
    box(dc,closeRect,RGB(99,225,204));
    label(dc,done?"Close":"Please wait",392,font,RGB(10,39,50),494,770,DT_CENTER|DT_SINGLELINE);
}
static void paintOpaque(HDC real){
    HDC dc=CreateCompatibleDC(nullptr);
    BITMAPINFO ui={};ui.bmiHeader.biSize=sizeof(BITMAPINFOHEADER);
    ui.bmiHeader.biWidth=W;ui.bmiHeader.biHeight=-H;
    ui.bmiHeader.biPlanes=1;ui.bmiHeader.biBitCount=32;ui.bmiHeader.biCompression=BI_RGB;
    DWORD *p=nullptr;
    HBITMAP bitmap=CreateDIBSection(dc,&ui,DIB_RGB_COLORS,(void**)&p,nullptr,0);
    if(dc && bitmap){
        auto old=SelectObject(dc,bitmap);render(dc);GdiFlush();
        for(int i=0;i<W*H;i++)p[i]|=0xff000000u;
        SetDIBitsToDevice(real,0,0,W,H,0,0,0,H,p,&ui,DIB_RGB_COLORS);
        SelectObject(dc,old);
    }else render(real);
    if(bitmap)DeleteObject(bitmap);
    if(dc)DeleteDC(dc);
}
static LRESULT CALLBACK proc(HWND w,UINT m,WPARAM p,LPARAM l){
    switch(m){
    case WM_ERASEBKGND:return 1;
    case WM_PAINT:{
        PAINTSTRUCT ps;auto dc=BeginPaint(w,&ps);paintOpaque(dc);EndPaint(w,&ps);return 0;
    }
    case WM_LBUTTONUP:{POINT pt={LOWORD(l),HIWORD(l)};if(done&&PtInRect(&closeRect,pt))DestroyWindow(w);return 0;}
    case WM_KEYDOWN:if(p==VK_ESCAPE||p==VK_RETURN)DestroyWindow(w);return 0;
    case WM_DESTROY:PostQuitMessage(0);return 0;
    }
    return DefWindowProcW(w,m,p,l);
}
static HFONT makeFont(int h,int wt){
    return CreateFontW(-h,0,0,0,wt,0,0,0,DEFAULT_CHARSET,OUT_DEFAULT_PRECIS,CLIP_DEFAULT_PRECIS,CLEARTYPE_QUALITY,DEFAULT_PITCH|FF_SWISS,L"Arial");
}
static void testBitmap(){
    HDC dc=CreateCompatibleDC(nullptr);BITMAPINFO b={};b.bmiHeader.biSize=sizeof(BITMAPINFOHEADER);b.bmiHeader.biWidth=W;
    b.bmiHeader.biHeight=-H;b.bmiHeader.biPlanes=1;b.bmiHeader.biBitCount=32;b.bmiHeader.biCompression=BI_RGB;
    void *p=nullptr;HBITMAP bm=CreateDIBSection(dc,&b,DIB_RGB_COLORS,&p,nullptr,0);if(!bm||!dc)return;
    auto old=SelectObject(dc,bm);paintOpaque(dc);GdiFlush();
    constexpr DWORD offset=sizeof(BITMAPFILEHEADER)+sizeof(BITMAPINFOHEADER);
    BITMAPFILEHEADER hdr={0x4D42,offset+W*H*4,0,0,offset};
    FILE *f=nullptr;if(!fopen_s(&f,"D3D11-PC-test.bmp","wb")){
        fwrite(&hdr,1,sizeof(hdr),f);fwrite(&b.bmiHeader,1,sizeof(b.bmiHeader),f);fwrite(p,1,W*H*4,f);fclose(f);
    }
    SelectObject(dc,old);DeleteObject(bm);DeleteDC(dc);
}
int WINAPI wWinMain(HINSTANCE app,HINSTANCE,PWSTR args,int){
    testing=wcsstr(args,L"/test")!=nullptr;
    SetProcessDPIAware();
    WCHAR path[MAX_PATH]={};auto n=GetModuleFileNameW(nullptr,path,MAX_PATH);
    if(n>0&&n<MAX_PATH){
        std::wstring name(path);name.resize(name.find_last_of(L"\\/")+1);
        name+=testing?L"D3D11-PC-test.txt":L"D3D11-result.txt";
        _wfopen_s(&receipt,name.c_str(),L"w");
    }
    SYSTEMTIME t;GetSystemTime(&t);
    emit("WinDeck D3D11 1.1\nUTC=%04u-%02u-%02uT%02u:%02u:%02uZ\n",t.wYear,t.wMonth,t.wDay,t.wHour,t.wMinute,t.wSecond);
    emit("Mode=%s\n",testing?"hidden host test":"windowed");
    font=makeFont(17,500);smallFont=makeFont(15,600);heading=makeFont(37,700);value=makeFont(56,700);
    HWND window=nullptr;
    if(!testing){
        WNDCLASSW wc={};wc.hInstance=app;wc.lpfnWndProc=proc;wc.lpszClassName=L"WinDeckPixelProof";wc.hCursor=LoadCursor(nullptr,IDC_ARROW);
        if(!RegisterClassW(&wc))return 30;
        DWORD style=WS_CAPTION|WS_SYSMENU|WS_MINIMIZEBOX;
        RECT bounds={0,0,W,H};AdjustWindowRect(&bounds,style,FALSE);
        int width=bounds.right-bounds.left,height=bounds.bottom-bounds.top;
        window=CreateWindowW(wc.lpszClassName,L"Direct3D 11  /  WinDeck",style,
            std::max(0,(GetSystemMetrics(SM_CXSCREEN)-width)/2),std::max(0,(GetSystemMetrics(SM_CYSCREEN)-height)/2),
            width,height,nullptr,nullptr,app,nullptr);
        if(!window)return 31;
        ShowWindow(window,SW_SHOWNORMAL);UpdateWindow(window);
    }
    int result=check();done=true;passed=result==0;
    emit("Result=%s\nAn offscreen texture and shader check. No game frame rate or physical GPU is established by this test alone.\n",passed?"PASS":"FAIL");
    if(receipt){bool ok=!ferror(receipt);saved=fclose(receipt)==0&&ok;receipt=nullptr;}
    if(testing)testBitmap();
    else{
        InvalidateRect(window,nullptr,FALSE);UpdateWindow(window);
        MSG m={};
        while(GetMessageW(&m,nullptr,0,0)>0){TranslateMessage(&m);DispatchMessageW(&m);}
    }
    DeleteObject(font);DeleteObject(smallFont);DeleteObject(heading);DeleteObject(value);
    return result?result:saved?0:32;
}


