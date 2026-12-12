// WinDeck guest-only /paste entry point. It uses the Wine clipboard inside
// the running workspace. No command line text and no Android clipboard read.
#pragma once
static int pasteDeckText() {
    wchar_t module[MAX_PATH]{};
    if(!GetModuleFileNameW(nullptr,module,MAX_PATH) || _wcsicmp(module,L"D:\\Bench\\Orbit.exe")!=0) return 10;
    HANDLE f=CreateFileW(L"D:\\Bench\\typing.tmp", GENERIC_READ|DELETE,0,nullptr,
                         OPEN_EXISTING,FILE_FLAG_DELETE_ON_CLOSE,nullptr);
    if(f==INVALID_HANDLE_VALUE) return 11;
    DWORD size=GetFileSize(f,nullptr);
    if(!size || size>65536 || (size&1)){CloseHandle(f);return 12;}
    HGLOBAL mem=GlobalAlloc(GMEM_MOVEABLE|GMEM_ZEROINIT,size+2);
    void* raw=mem?GlobalLock(mem):nullptr;
    DWORD got=0;
    bool complete=raw && ReadFile(f,raw,size,&got,nullptr) && got==size;
    CloseHandle(f);
    if(raw) GlobalUnlock(mem);
    if(!complete){if(mem)GlobalFree(mem);return 13;}
    HWND owner=CreateWindowW(L"STATIC",nullptr,0,0,0,0,0,HWND_MESSAGE,nullptr,nullptr,nullptr);
    int result=14;
    if(owner){
        for(int i=0;i<10;i++){
            if(!OpenClipboard(owner)){Sleep(30);continue;}
            bool copied=EmptyClipboard() && SetClipboardData(CF_UNICODETEXT,mem);
            CloseClipboard();
            if(copied){
                mem=nullptr;
                INPUT keys[4]{};
                for(int k=0;k<4;k++){
                    keys[k].type=INPUT_KEYBOARD;
                    keys[k].ki.wVk=(k==0 || k==3)?VK_CONTROL:'V';
                    keys[k].ki.dwFlags=k>=2?KEYEVENTF_KEYUP:0;
                }
                result=SendInput(4,keys,sizeof(INPUT))==4?0:15;
                Sleep(350);
            }
            break;
        }
        DestroyWindow(owner);
    }
    if(mem)GlobalFree(mem);
    return result;
}
