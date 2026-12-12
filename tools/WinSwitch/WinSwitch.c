// SPDX-License-Identifier: GPL-3.0-only
// One shot, windowless app control inside WinDeck's Wine desktop.
#define UNICODE
#define _UNICODE
#define WIN32_LEAN_AND_MEAN
#include <windows.h>
#define LEN(x) (sizeof(x)/sizeof((x)[0]))

static WCHAR image[32768], cls[256];
static DWORD pid, length, shellPid;
static HWND front, smallest, next, first;
static DWORD smallPid, nextPid, firstPid;
static BOOL frontIsApp;

static const WCHAR *const systemApps[] = {
    L"explorer.exe", L"winhandler.exe", L"wfm.exe", L"winswitch.exe", L"windowprobe.exe",
    L"desklink.exe", L"services.exe", L"wineboot.exe", L"winemenubuilder.exe",
    L"winedevice.exe", L"winefile.exe", L"winedbg.exe", L"wineconsole.exe",
    L"winecfg.exe", L"winebrowser.exe", L"winevdm.exe", L"winemine.exe",
    L"start.exe", L"plugplay.exe", L"svchost.exe", L"rpcss.exe", L"tabtip.exe",
    L"csrss.exe", L"system.exe", L"winlogon.exe", L"wininit.exe", L"smss.exe",
    L"taskmgr.exe", L"ctfmon.exe", L"conhost.exe", L"control.exe", L"cmd.exe",
    L"rundll32.exe", L"dllhost.exe", L"lsass.exe", L"regedit.exe", L"dwm.exe",
    L"taskhostw.exe", L"werfault.exe", L"osk.exe", L"magnify.exe", L"sihost.exe",
    L"shellexperiencehost.exe", L"searchhost.exe", L"startmenuexperiencehost.exe"
};
static const WCHAR *const utilities[] = {
    L"#32768", L"#32769", L"#32770", L"#32771", L"#32772", L"Progman", L"WorkerW",
    L"Shell_TrayWnd", L"Shell_SecondaryTrayWnd", L"NotifyIconOverflowWindow",
    L"CabinetWClass", L"ExploreWClass", L"TaskSwitcherWnd", L"MultitaskingViewFrame",
    L"IME", L"MSCTFIME UI", L"tooltips_class32", L"SysShadow", L"SysDragImage",
    L"Windows.UI.Core.CoreWindow", L"ApplicationFrameWindow", L"OLEMainThreadWndClass",
    L"ConsoleWindowClass", L"WineConsole", L"WinHandler", L"WinDeckDeskLink", L"Ghost"
};
// Keep the fixed games and graphics probes at their native resolution even if
// a particular build adds a thick border to the window.
static const WCHAR *const fixedApps[] = {
    L"powder.exe", L"fifteen.exe", L"mines.exe", L"orbit.exe", L"d3d11.exe"
};

static BOOL same(const WCHAR *s, const WCHAR *key) {
    return CompareStringOrdinal(s, -1, key, -1, TRUE) == CSTR_EQUAL;
}
static BOOL listed(const WCHAR *s, const WCHAR *const *items, DWORD count) {
    for (DWORD i = 0; i < count; ++i) if (same(s, items[i])) return TRUE;
    return FALSE;
}

// Fail closed when the window's owner or class cannot be identified. A regular
// editor such as Notepad is an application even if it lives in System32.
enum { SWITCH_APP = 0, SIZE_APP = 1, FRAME_APP = 2 };
static DWORD identify(HWND h, int mode) {
    if (!h || h == GetDesktopWindow() || h == GetShellWindow() || !IsWindowVisible(h) ||
        !IsWindowEnabled(h) || h != GetAncestor(h, GA_ROOT) || GetWindow(h, GW_OWNER) ||
        !GetWindowThreadProcessId(h, &pid) || !pid || pid == GetCurrentProcessId() ||
        pid == shellPid || pid == 4) return 0;
    DWORD style = (DWORD)GetWindowLongW(h, GWL_STYLE);
    DWORD ex = (DWORD)GetWindowLongW(h, GWL_EXSTYLE);
    if ((style & WS_CHILD) || (ex & (WS_EX_TOOLWINDOW | WS_EX_NOACTIVATE)) ||
        !GetClassNameW(h, cls, LEN(cls)) || listed(cls, utilities, LEN(utilities))) return 0;
    if ((style & WS_POPUP) && !(style & WS_CAPTION) && !(ex & WS_EX_APPWINDOW)) return 0;
    HANDLE p = OpenProcess(PROCESS_QUERY_LIMITED_INFORMATION, FALSE, pid);
    if (!p) return 0;
    length = LEN(image);
    BOOL ok = QueryFullProcessImageNameW(p, 0, image, &length);
    CloseHandle(p);
    if (!ok || length < 5 || !same(image + length - 4, L".exe")) return 0;
    DWORD i = length;
    while (i && image[i-1] != '\\' && image[i-1] != '/') --i;
    if (mode == FRAME_APP && (same(image+i,L"clock.exe") ||
        same(image+i,L"winefile.exe") || same(image+i,L"taskmgr.exe"))) return pid;
    if (mode == SIZE_APP) {
        if (listed(image+i, fixedApps, LEN(fixedApps))) return 0;
        // Allow these ordinary Wine tools to resize without adding them to
        // the global switch/close list.
        if (same(image+i,L"winefile.exe") || same(image+i,L"taskmgr.exe")) return pid;
    }
    if (listed(image+i, systemApps, LEN(systemApps))) return 0;
    if (length >= 11 && CompareStringOrdinal(image, 11, L"C:\\Windows\\", 11, TRUE) == CSTR_EQUAL &&
        !same(image+i,L"notepad.exe") && !same(image+i,L"wordpad.exe") &&
        !same(image+i,L"calc.exe") && !same(image+i,L"mspaint.exe")) return 0;
    return pid;
}

static DWORD app(HWND h) { return identify(h, SWITCH_APP); }

static BOOL CALLBACK visit(HWND h, LPARAM unused) {
    (void)unused;
    DWORD id = app(h);
    if (!id) return TRUE;
    if (h == front) { frontIsApp = TRUE; return TRUE; }
    if (!first) { first = h; firstPid = id; }
    // Use a stable ring. Re-sorting by z-order on every click would only
    // alternate between the two most recent apps in a three-window session.
    if (!smallest || (ULONG_PTR)h < (ULONG_PTR)smallest) { smallest = h; smallPid = id; }
    if ((ULONG_PTR)h > (ULONG_PTR)front && (!next || (ULONG_PTR)h < (ULONG_PTR)next)) {
        next = h;
        nextPid = id;
    }
    return TRUE;
}

static DWORD focus(HWND h, DWORD id) {
    if (!id || !h || app(h) != id) return ERROR_NOT_FOUND;
    if (IsIconic(h)) ShowWindow(h, SW_RESTORE);
    if (app(h) != id) return ERROR_NOT_FOUND;
    if (!SetForegroundWindow(h)) return ERROR_ACCESS_DENIED;
    if (GetForegroundWindow() == h) BringWindowToTop(h);
    return 0;
}
static BOOL space(WCHAR c) { return c == L' ' || c == L'\t'; }
static const WCHAR *skip(const WCHAR *s) { while (space(*s)) ++s; return s; }

// Accept only bounded, non-zero decimal integers separated by whitespace.
static BOOL number(const WCHAR **cursor, DWORD limit, DWORD *out) {
    if (!space(**cursor)) return FALSE;
    const WCHAR *s = skip(*cursor);
    DWORD n = 0, digits = 0;
    while (*s >= L'0' && *s <= L'9') {
        DWORD d = *s++ - L'0';
        if (++digits > 10 || n > (limit - d) / 10) return FALSE;
        n = n * 10 + d;
    }
    if (!n) return FALSE;
    *cursor = s;
    *out = n;
    return TRUE;
}

// Remember only the removed bits. Preserve the system menu command path
// (WM_CLOSE), visible state, active menu and application-owned child windows.
#define CHROME (WS_CAPTION | WS_THICKFRAME | WS_MINIMIZEBOX | WS_MAXIMIZEBOX)
#define STYLE_KEY L"WinDeck.Frame.Original.1"
#define DELTA_KEY L"WinDeck.Frame.Margins.1"
static DWORD original(HWND h) {
    return (DWORD)(ULONG_PTR)GetPropW(h, STYLE_KEY) & CHROME;
}
static DWORD resizable(HWND h) {
    if (h != GetForegroundWindow() || IsIconic(h) || IsZoomed(h)) return 0;
    DWORD style = (DWORD)GetWindowLongW(h, GWL_STYLE);
    DWORD historic = style & WS_CAPTION ? style : original(h);
    if ((historic & (WS_THICKFRAME | WS_CAPTION)) != (WS_THICKFRAME | WS_CAPTION) ||
        (style & (WS_POPUP | WS_CHILD | WS_DISABLED)) ||
        (GetWindowLongW(h, GWL_EXSTYLE) & WS_EX_DLGMODALFRAME)) return 0;
    return identify(h, SIZE_APP);
}

static BOOL nearSize(LONG x, LONG y) {
    return x >= -2 && x <= 2 && y >= -2 && y <= 2;
}

// Size in Wine outer-window pixels. Keep the current position unless it
// would leave the work area. Let Wine negotiate WM_WINDOWPOSCHANGING and
// recompute the client, menu, backing store and input coordinates itself.
static DWORD resizeWindow(const WCHAR *args) {
    // As in launch(), use process-lifetime storage for the single request.
    // This windowless helper has no CRT and never services a second command.
    static const WCHAR *s;
    static DWORD handle, requestedWidth, requestedHeight;
    static RECT outer, client, current;
    static MONITORINFO info;
    static MINMAXINFO bounds;
    static DWORD_PTR result;
    s = args;
    if (!number(&s, MAXDWORD, &handle) || !number(&s, 32767, &requestedWidth) ||
        !number(&s, 32767, &requestedHeight) || *skip(s)) return ERROR_INVALID_PARAMETER;
    HWND h = (HWND)(ULONG_PTR)handle;
    DWORD id = resizable(h);
    if (!id) return ERROR_NOT_FOUND;

    info.cbSize = sizeof(info);
    if (!GetWindowRect(h, &outer) || !GetClientRect(h, &client) ||
        !GetMonitorInfoW(MonitorFromWindow(h, MONITOR_DEFAULTTONEAREST), &info))
        return ERROR_INVALID_DATA;
    LONG ow = outer.right - outer.left, oh = outer.bottom - outer.top;
    LONG cw = client.right - client.left, ch = client.bottom - client.top;
    LONG width = (LONG)requestedWidth, height = (LONG)requestedHeight;
    if (cw <= 0 || ch <= 0 || ow < cw || oh < ch || ow > 32767 || oh > 32767)
        return ERROR_INVALID_DATA;
    if (nearSize(width - ow, height - oh)) return ERROR_SUCCESS;

    RECT area = info.rcWork;
    LONG aw = area.right - area.left, ah = area.bottom - area.top;
    if (aw < 1 || ah < 1 || aw > 32767 || ah > 32767) return ERROR_INVALID_DATA;
    bounds.ptReserved.x = bounds.ptReserved.y = 0;
    bounds.ptMaxPosition.x = area.left;
    bounds.ptMaxPosition.y = area.top;
    bounds.ptMaxSize.x = aw;
    bounds.ptMaxSize.y = ah;
    bounds.ptMinTrackSize.x = GetSystemMetrics(SM_CXMINTRACK);
    bounds.ptMinTrackSize.y = GetSystemMetrics(SM_CYMINTRACK);
    bounds.ptMaxTrackSize.x = GetSystemMetrics(SM_CXMAXTRACK);
    bounds.ptMaxTrackSize.y = GetSystemMetrics(SM_CYMAXTRACK);
    if (!SendMessageTimeoutW(h, WM_GETMINMAXINFO, 0, (LPARAM)&bounds,
            SMTO_BLOCK | SMTO_ABORTIFHUNG | SMTO_ERRORONEXIT, 250, &result))
        return ERROR_TIMEOUT;
    LONG minW = max(bounds.ptMinTrackSize.x, ow - cw + 1);
    LONG minH = max(bounds.ptMinTrackSize.y, oh - ch + 1);
    LONG maxW = min(aw, bounds.ptMaxTrackSize.x);
    LONG maxH = min(ah, bounds.ptMaxTrackSize.y);
    if (minW > maxW || minH > maxH || (minW == maxW && minH == maxH))
        return ERROR_NOT_SUPPORTED;
    width = max(minW, min(width, maxW));
    height = max(minH, min(height, maxH));
    if (nearSize(width - ow, height - oh)) return ERROR_SUCCESS;
    LONG x = max(area.left, min(outer.left, area.right - width));
    LONG y = max(area.top, min(outer.top, area.bottom - height));
    // The application may have moved, closed or opened a dialog during the
    // cross-process query. Never fall back to a different foreground window.
    if (id != resizable(h) || !GetWindowRect(h, &current) || !EqualRect(&outer, &current))
        return ERROR_NOT_FOUND;
    UINT flags = SWP_NOACTIVATE | SWP_NOZORDER | SWP_NOOWNERZORDER | SWP_ASYNCWINDOWPOS;
    if (x == outer.left && y == outer.top) flags |= SWP_NOMOVE;
    return SetWindowPos(h, NULL, x, y, width, height, flags) ? ERROR_SUCCESS : ERROR_GEN_FAILURE;
}

// Temporary changes to ordinary top-level windows in the Wine desktop.
// The app remains the owner of its menu, client area and input processing.
typedef struct {
    LONG w, h, cw, ch, left, top, menu;
    DWORD style;
} Metrics;
typedef struct {
    DWORD version, hwnd, restore, error;
    Metrics before, after;
} FrameReply;
static FrameReply reply;
static RECT bounds, body, barItem;
static POINT origin;
static MENUBARINFO bar;
static BOOL metrics(HWND h, Metrics *m) {
    if (!GetWindowRect(h, &bounds) || !GetClientRect(h, &body)) return FALSE;
    origin.x = body.left; origin.y = body.top;
    if (!ClientToScreen(h, &origin)) return FALSE;
    m->w = bounds.right - bounds.left; m->h = bounds.bottom - bounds.top;
    m->cw = body.right - body.left; m->ch = body.bottom - body.top;
    m->left = origin.x - bounds.left; m->top = origin.y - bounds.top;
    m->style = (DWORD)GetWindowLongW(h, GWL_STYLE);
    m->menu = 0;
    if (GetMenu(h)) {
        bar.cbSize = sizeof(bar);
        if (GetMenuBarInfo(h, OBJID_MENU, 0, &bar) && bar.rcBar.top >= bounds.top &&
            bar.rcBar.top < origin.y && bar.rcBar.bottom > bar.rcBar.top)
            m->menu = origin.y - bar.rcBar.top;
        else if (GetMenuItemRect(h, GetMenu(h), 0, &barItem) &&
                 barItem.top >= bounds.top && barItem.top < origin.y)
            m->menu = origin.y - barItem.top;
        else m->menu = GetSystemMetrics(SM_CYMENU);
    }
    return m->cw > 0 && m->ch > 0 && m->w >= m->cw && m->h >= m->ch &&
        m->w <= 32767 && m->h <= 32767 && m->menu >= 0 && m->menu <= m->top;
}
// A compact game initially placed at (0,0) centers some wider child dialogs to
// negative coordinates. Leave room in Wine for the child. DeskHost independently
// controls the visible Android frame. Do not disturb saved non-origin positions.
static void giveRoom(HWND h,LONG width,LONG height) {
    static RECT old;
    static MONITORINFO info;
    if(!GetWindowRect(h,&old)||old.left!=0||old.top!=0)return;
    info.cbSize=sizeof(info);
    if(!GetMonitorInfoW(MonitorFromWindow(h,MONITOR_DEFAULTTONEAREST),&info))return;
    LONG w=info.rcWork.right-info.rcWork.left, bh=info.rcWork.bottom-info.rcWork.top;
    if(width<=0||height<=0||width*3>w*2||height*3>bh*2)return;
    if(h!=GetForegroundWindow()||!IsWindowVisible(h)||!IsWindowEnabled(h))return;
    SetWindowPos(h,NULL,info.rcWork.left+(w-width)/2,info.rcWork.top+(bh-height)/2,0,0,
        SWP_NOSIZE|SWP_NOACTIVATE|SWP_NOZORDER|SWP_NOOWNERZORDER);
}

// Only an already visible, owned, foreground Wine dialog can be recovered.
// Resolve its actual bounds here; the caller cannot supply coordinates or sizes.
static DWORD keepDialog(const WCHAR *args) {
    static const WCHAR *s;
    static DWORD handle,ownerId,dialogId,again;
    static RECT bounds,current;
    static MONITORINFO info;
    s=args;
    if(!number(&s,MAXDWORD,&handle)||!handle||*skip(s))return ERROR_INVALID_PARAMETER;
    HWND h=(HWND)(ULONG_PTR)handle;
    HWND owner=GetWindow(h,GW_OWNER);
    if(!owner||owner==h||owner==GetDesktopWindow()||owner==GetShellWindow()||
       h!=GetForegroundWindow()||h!=GetAncestor(h,GA_ROOT)||!IsWindowEnabled(h)||
       !IsWindowVisible(h)||IsZoomed(h)||IsIconic(h)||!GetWindowRect(h,&bounds))return ERROR_NOT_FOUND;
    DWORD style=(DWORD)GetWindowLongW(h,GWL_STYLE);
    if((style&WS_CHILD)||(style&WS_CAPTION)!=WS_CAPTION||
       !GetWindowThreadProcessId(h,&dialogId)||!GetWindowThreadProcessId(owner,&ownerId)||
       !dialogId||dialogId!=ownerId||dialogId==shellPid||dialogId==GetCurrentProcessId())return ERROR_NOT_FOUND;
    info.cbSize=sizeof(info);
    if(!GetMonitorInfoW(MonitorFromWindow(h,MONITOR_DEFAULTTONEAREST),&info))return ERROR_GEN_FAILURE;
    LONG width=bounds.right-bounds.left,height=bounds.bottom-bounds.top;
    if(width<60||height<30||width>info.rcWork.right-info.rcWork.left||
       height>info.rcWork.bottom-info.rcWork.top)return ERROR_NOT_SUPPORTED;
    LONG x=max(info.rcWork.left,min(bounds.left,info.rcWork.right-width));
    LONG y=max(info.rcWork.top,min(bounds.top,info.rcWork.bottom-height));
    if(x==bounds.left&&y==bounds.top)return ERROR_SUCCESS;
    if(h!=GetForegroundWindow()||owner!=GetWindow(h,GW_OWNER)||
        !GetWindowThreadProcessId(h,&again)||again!=dialogId||
        !GetWindowRect(h,&current)||!EqualRect(&bounds,&current))return ERROR_NOT_FOUND;
    return SetWindowPos(h,NULL,x,y,0,0,SWP_NOSIZE|SWP_NOACTIVATE|SWP_NOZORDER|
            SWP_NOOWNERZORDER|SWP_ASYNCWINDOWPOS)?ERROR_SUCCESS:ERROR_GEN_FAILURE;
}
static BOOL reflow(HWND h, DWORD bits, LONG w, LONG height) {
    DWORD style = (DWORD)GetWindowLongW(h, GWL_STYLE);
    SetLastError(0);
    if (!SetWindowLongW(h,GWL_STYLE,(LONG)((style & ~CHROME) | (bits & CHROME))) && GetLastError())
        return FALSE;
    return SetWindowPos(h,NULL,0,0,w,height,SWP_FRAMECHANGED | SWP_NOMOVE |
        SWP_NOACTIVATE | SWP_NOZORDER | SWP_NOOWNERZORDER);
}
static void forgetFrame(HWND h) {
    RemovePropW(h,STYLE_KEY);
    RemovePropW(h,DELTA_KEY);
}
static DWORD setFrame(HWND h, BOOL restore) {
    Metrics *m = &reply.before, *a = &reply.after;
    DWORD id = identify(h,FRAME_APP);
    DWORD ex = (DWORD)GetWindowLongW(h,GWL_EXSTYLE);
    if (!id || IsIconic(h) || IsZoomed(h) || (ex & (WS_EX_DLGMODALFRAME | WS_EX_CLIENTEDGE |
            WS_EX_LAYERED | WS_EX_TRANSPARENT | WS_EX_STATICEDGE)) ||
            (!restore && h != GetForegroundWindow())) return ERROR_NOT_FOUND;
    static DWORD_PTR pong;
    if (!SendMessageTimeoutW(h, WM_NULL, 0, 0, SMTO_ABORTIFHUNG | SMTO_BLOCK | SMTO_ERRORONEXIT,
            350, &pong)) return ERROR_TIMEOUT;
    if (!metrics(h,m) || (m->style & (WS_POPUP | WS_CHILD | WS_DISABLED))) return ERROR_INVALID_DATA;
    DWORD bits = original(h);
    DWORD margin = (DWORD)(ULONG_PTR)GetPropW(h,DELTA_KEY);
    LONG w, height;
    HMENU menu = GetMenu(h);
    if (restore) {
        if (!bits || !margin || (m->style & WS_CAPTION)) return ERROR_NOT_FOUND;
        w = m->w + LOWORD(margin);
        height = m->h + HIWORD(margin);
    } else {
        if (bits || margin || (m->style & WS_CAPTION) != WS_CAPTION ||
                m->left <= 0 || m->top - m->menu < 12 || m->cw < 80 || m->ch < 20)
            return ERROR_NOT_SUPPORTED;
        w = m->cw; height = m->ch + m->menu;
        if (w >= m->w || height >= m->h) return ERROR_INVALID_DATA;
    }
    if (id != identify(h,FRAME_APP) || m->style != (DWORD)GetWindowLongW(h,GWL_STYLE) ||
        (!restore && h != GetForegroundWindow())) return ERROR_NOT_FOUND;
    if (!restore) {
        if (!SetPropW(h,STYLE_KEY,(HANDLE)(ULONG_PTR)(m->style & CHROME))) return ERROR_ACCESS_DENIED;
        if (!SetPropW(h,DELTA_KEY,(HANDLE)(ULONG_PTR)MAKELONG(m->w-w,m->h-height))) {
            forgetFrame(h); return ERROR_ACCESS_DENIED;
        }
    }
    // The actual client dimensions, not a particular font/theme, are the invariant.
    BOOL changed = reflow(h,restore ? bits : 0,w,height);
    BOOL measured = metrics(h,a);
    if (changed && measured && GetMenu(h)==menu && a->cw==m->cw && a->ch==m->ch &&
            a->menu==m->menu && (a->style & CHROME)==(restore ? bits : 0) &&
            (restore || (!a->left && a->top==a->menu && a->w==a->cw && a->h==a->ch+a->menu))) {
        if (restore) forgetFrame(h);
        else giveRoom(h,w,height);
        RedrawWindow(h,NULL,NULL,RDW_FRAME | RDW_INVALIDATE | RDW_ALLCHILDREN);
        return ERROR_SUCCESS;
    }
    static DWORD owner;
    if (GetWindowThreadProcessId(h,&owner) && owner==id) {
        reflow(h,m->style,m->w,m->h);
        if (!restore) forgetFrame(h);
    }
    return ERROR_INVALID_DATA;
}

// One bounded, nonce-scoped binary reply, published after the geometry settles.
static DWORD frameWindow(const WCHAR *args, BOOL restore) {
    static WCHAR temp[64], dest[64];
    static DWORD written;
    if (!GetProcAddress(GetModuleHandleW(L"ntdll.dll"),"wine_get_version")) return ERROR_NOT_SUPPORTED;
    static const WCHAR *s;
    s=args;
    if (!number(&s,MAXDWORD,&reply.hwnd) || !space(*s)) return ERROR_INVALID_PARAMETER;
    s=skip(s);
    if (lstrlenW(s)!=14) return ERROR_INVALID_PARAMETER;
    for (int i=0;i<14;i++) if (!((s[i]>=L'0' && s[i]<=L'9') || (s[i]>=L'a' && s[i]<=L'f')))
        return ERROR_INVALID_PARAMETER;
    lstrcpyW(dest,L"D:\\.launch\\"); lstrcatW(dest,s);
    lstrcpyW(temp,dest); lstrcatW(dest,L".frame"); lstrcatW(temp,L".pending");
    HANDLE f=CreateFileW(temp,GENERIC_WRITE,0,NULL,CREATE_NEW,FILE_ATTRIBUTE_NORMAL,NULL);
    if (f==INVALID_HANDLE_VALUE) return GetLastError();
    reply.version=1; reply.restore=(DWORD)restore;
    reply.error=setFrame((HWND)(ULONG_PTR)reply.hwnd,restore);
    BOOL complete=WriteFile(f,&reply,sizeof(reply),&written,NULL) && written==sizeof(reply);
    CloseHandle(f);
    if (!complete || !MoveFileW(temp,dest)) { DeleteFileW(temp); return ERROR_WRITE_FAULT; }
    return reply.error;
}

/* One-use path transport for the 51-byte WinHandler protocol. The original
   directory and UTF-16 filename survive even with a long, non-ASCII name. */
static WCHAR path[4097],work[4097],line[4600],request[80],msiexec[MAX_PATH];
static STARTUPINFOW startup;
static PROCESS_INFORMATION process;
static DWORD launch(const WCHAR *token) {
    if (lstrlenW(token)!=20) return ERROR_INVALID_PARAMETER;
    for (int i=0;i<20;i++) {
        WCHAR c=token[i];
        if (!((c>=L'0'&&c<=L'9')||(c>=L'a'&&c<=L'f'))) return ERROR_INVALID_PARAMETER;
    }
    lstrcpyW(request,L"D:\\.launch\\");
    lstrcatW(request,token);lstrcatW(request,L".req");
    HANDLE file=CreateFileW(request,GENERIC_READ,0,NULL,OPEN_EXISTING,FILE_ATTRIBUTE_NORMAL,NULL);
    if (file==INVALID_HANDLE_VALUE) return GetLastError();
    static DWORD bytes; DWORD sz=GetFileSize(file,NULL);
    BOOL ok=sz>=14 && sz<=8192 && !(sz&1) && ReadFile(file,path,sz,&bytes,NULL) && bytes==sz;
    CloseHandle(file);DeleteFileW(request);
    if (!ok || (path[0]!=L'C' && path[0]!=L'D') || path[1]!=L':' || path[2]!=L'\\')return ERROR_INVALID_NAME;
    int n=(int)bytes/2,sep=2;
    for (int i=3;i<n;i++){
        WCHAR c=path[i];
        if(c<32 || c==L'"'||c==L':'||c==L'/'||c==L'|'||c==L'?'||c==L'*'||c==L'<'||c==L'>')return ERROR_INVALID_NAME;
        if(c==L'\\'){
            if(i==sep+1||path[i-1]==L'.'||path[i-1]==L' ')return ERROR_INVALID_NAME;
            sep=i;
        }
    }
    BOOL msi=same(path+n-4,L".msi");
    if(!msi&&!same(path+n-4,L".exe"))return ERROR_INVALID_NAME;
    lstrcpyW(work,path);work[sep==2?3:sep]=0;
    const WCHAR *exe=path;
    lstrcpyW(line,L"\"");
    if(msi){
        UINT len=GetSystemDirectoryW(msiexec,MAX_PATH);
        if(!len||len+15>=MAX_PATH)return ERROR_INVALID_NAME;
        lstrcatW(msiexec,L"\\msiexec.exe");exe=msiexec;
        lstrcatW(line,exe);lstrcatW(line,L"\" /i \"");
    }
    lstrcatW(line,path);lstrcatW(line,L"\"");
    startup.cb=sizeof(startup);
    if(!CreateProcessW(exe,line,NULL,NULL,FALSE,0,NULL,work,&startup,&process))return GetLastError();
    CloseHandle(process.hThread);CloseHandle(process.hProcess);
    return ERROR_SUCCESS;
}
static DWORD run(void) {
    const WCHAR *s = skip(GetCommandLineW());
    BOOL quoted = FALSE;
    while (*s && (quoted || !space(*s))) {
        if (*s == L'"') quoted = !quoted;
        ++s;
    }
    s = skip(s);
    if (lstrlenW(s)==25 && CompareStringOrdinal(s,5,L"/run ",5,TRUE)==CSTR_EQUAL)return launch(s+5);
    BOOL sizing = s[0] == L'/' && (s[1] == L's' || s[1] == L'S') && space(s[2]);
    BOOL frame = s[0] == L'/' && (s[1] == L'b' || s[1] == L'r') && space(s[2]);
    BOOL fit = s[0] == L'/' && s[1] == L'p' && space(s[2]);
    if (sizing || frame || fit) SetProcessDPIAware();
    HWND shell = GetShellWindow();
    if (shell) GetWindowThreadProcessId(shell, &shellPid);
    if (frame) return frameWindow(s+2,s[1] == L'r');
    if (sizing) return resizeWindow(s+2);
    if (fit) return keepDialog(s+2);
    front = GetForegroundWindow();
    if (same(s,L"/close")) {
        DWORD id = app(front);
        if (!id || IsIconic(front) || front != GetForegroundWindow() || app(front) != id)
            return ERROR_NOT_FOUND;
        return PostMessageW(front, WM_CLOSE, 0, 0) ? 0 : ERROR_ACCESS_DENIED;
    }
    if (same(s,L"/cycle")) {
        EnumWindows(visit, 0);
        if (!frontIsApp) return focus(first, firstPid);
        return next ? focus(next, nextPid) : focus(smallest, smallPid);
    }
    if (lstrlenW(s) > 7 && CompareStringOrdinal(s,6,L"/focus",6,TRUE) == CSTR_EQUAL && space(s[6])) {
        s = skip(s + 6);
        ULONG_PTR value = 0;
        while (*s >= L'0' && *s <= L'9') {
            ULONG_PTR digit = *s++ - L'0';
            if (value > (~(ULONG_PTR)0 - digit) / 10) return ERROR_INVALID_PARAMETER;
            value = value * 10 + digit;
        }
        if (*skip(s) || !value) return ERROR_INVALID_PARAMETER;
        HWND h = (HWND)value;
        return focus(h, app(h));
    }
    return ERROR_INVALID_PARAMETER;
}
void WINAPI GuestMain(void) { ExitProcess(run()); }

