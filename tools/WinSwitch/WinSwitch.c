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
static DWORD identify(HWND h, BOOL sizing) {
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
    if (sizing) {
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

static DWORD app(HWND h) { return identify(h, FALSE); }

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

static DWORD resizable(HWND h) {
    if (h != GetForegroundWindow() || IsIconic(h) || IsZoomed(h)) return 0;
    DWORD style = (DWORD)GetWindowLongW(h, GWL_STYLE);
    if ((style & (WS_THICKFRAME | WS_CAPTION)) != (WS_THICKFRAME | WS_CAPTION) ||
        (style & (WS_POPUP | WS_CHILD | WS_DISABLED)) ||
        (GetWindowLongW(h, GWL_EXSTYLE) & WS_EX_DLGMODALFRAME)) return 0;
    return identify(h, TRUE);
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
    if (sizing) SetProcessDPIAware();
    HWND shell = GetShellWindow();
    if (shell) GetWindowThreadProcessId(shell, &shellPid);
    if (sizing) return resizeWindow(s+2);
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

