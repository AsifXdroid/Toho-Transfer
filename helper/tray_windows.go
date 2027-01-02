//go:build windows

package main

// Windows tray icon + status window, stdlib syscall only (no deps, so the
// single-exe complete pack stays intact). The helper otherwise stays
// silent: tray click/menu opens the pairing-code/status window, and a
// balloon appears if an unpaired phone comes looking.
//
// NOTE: written blind on Linux; cross-compile + vet verified here, real
// Windows tray behaviour verified later in a VM / on the friend's laptop.

import (
	"runtime"
	"sync"
	"syscall"
	"unsafe"
)

var (
	user32  = syscall.NewLazyDLL("user32.dll")
	shell32 = syscall.NewLazyDLL("shell32.dll")

	procRegisterClassExW    = user32.NewProc("RegisterClassExW")
	procCreateWindowExW     = user32.NewProc("CreateWindowExW")
	procDefWindowProcW      = user32.NewProc("DefWindowProcW")
	procGetMessageW         = user32.NewProc("GetMessageW")
	procTranslateMessage    = user32.NewProc("TranslateMessage")
	procDispatchMessageW    = user32.NewProc("DispatchMessageW")
	procPostQuitMessage     = user32.NewProc("PostQuitMessage")
	procLoadIconW           = user32.NewProc("LoadIconW")
	procMessageBoxW         = user32.NewProc("MessageBoxW")
	procCreatePopupMenu     = user32.NewProc("CreatePopupMenu")
	procAppendMenuW         = user32.NewProc("AppendMenuW")
	procTrackPopupMenu      = user32.NewProc("TrackPopupMenu")
	procDestroyMenu         = user32.NewProc("DestroyMenu")
	procGetCursorPos        = user32.NewProc("GetCursorPos")
	procSetForegroundWindow = user32.NewProc("SetForegroundWindow")
	procShellNotifyIconW    = shell32.NewProc("Shell_NotifyIconW")
	procShellExecuteW       = shell32.NewProc("ShellExecuteW")
	procGetModuleHandleW    = kernel32.NewProc("GetModuleHandleW")
)

const (
	wmTrayCallback = 0x0400 + 1 // WM_APP + 1
	wmLButtonUp    = 0x0202
	wmRButtonUp    = 0x0205
	wmDestroy      = 0x0002
	wmCommand      = 0x0111

	nimAdd    = 0x00000000
	nimModify = 0x00000001
	nimDelete = 0x00000002

	nifMessage = 0x00000001
	nifIcon    = 0x00000002
	nifTip     = 0x00000004
	nifInfo    = 0x00000010

	niifInfo = 0x00000001

	mfString    = 0x00000000
	mfSeparator = 0x00000800

	tpmReturnCmd  = 0x0100
	tpmRightAlign = 0x0008

	idShowCode   = 1001
	idOpenFolder = 1002
	idExit       = 1003
	idUpdate     = 1004

	mbOK            = 0x00000000
	mbIconInfo      = 0x00000040
	mbSetForeground = 0x00010000
)

type wndClassEx struct {
	cbSize        uint32
	style         uint32
	lpfnWndProc   uintptr
	cbClsExtra    int32
	cbWndExtra    int32
	hInstance     uintptr
	hIcon         uintptr
	hCursor       uintptr
	hbrBackground uintptr
	lpszMenuName  *uint16
	lpszClassName *uint16
	hIconSm       uintptr
}

type notifyIconData struct {
	cbSize           uint32
	hWnd             uintptr
	uID              uint32
	uFlags           uint32
	uCallbackMessage uint32
	hIcon            uintptr
	szTip            [128]uint16
	dwState          uint32
	dwStateMask      uint32
	szInfo           [256]uint16
	uTimeout         uint32
	szInfoTitle      [64]uint16
	dwInfoFlags      uint32
	guidItem         [16]byte
	hBalloonIcon     uintptr
}

type point struct{ x, y int32 }

type msg struct {
	hWnd    uintptr
	message uint32
	wParam  uintptr
	lParam  uintptr
	time    uint32
	pt      point
}

var (
	trayServer *Server
	trayHwnd   uintptr
	trayMu     sync.Mutex
)

func utf16(s string) *uint16 {
	p, _ := syscall.UTF16PtrFromString(s)
	return p
}

func copyUTF16(dst []uint16, s string) {
	src, _ := syscall.UTF16FromString(s)
	n := len(src)
	if n > len(dst) {
		n = len(dst)
	}
	copy(dst, src[:n])
	if n == len(dst) {
		dst[n-1] = 0
	}
}

// platformShowStatus opens the pairing-code/status window.
func platformShowStatus(s *Server) {
	procMessageBoxW.Call(0,
		uintptr(unsafe.Pointer(utf16(s.statusText()))),
		uintptr(unsafe.Pointer(utf16("Toho Transfer"))),
		uintptr(mbOK|mbIconInfo|mbSetForeground))
}

func platformNotify(title, text string) {
	trayMu.Lock()
	hwnd := trayHwnd
	trayMu.Unlock()
	if hwnd == 0 {
		return
	}
	var nid notifyIconData
	nid.cbSize = uint32(unsafe.Sizeof(nid))
	nid.hWnd = hwnd
	nid.uID = 1
	nid.uFlags = nifInfo
	copyUTF16(nid.szInfo[:], text)
	copyUTF16(nid.szInfoTitle[:], title)
	nid.dwInfoFlags = niifInfo
	procShellNotifyIconW.Call(nimModify, uintptr(unsafe.Pointer(&nid)))
}

func openFolder(path string) {
	procShellExecuteW.Call(0,
		uintptr(unsafe.Pointer(utf16("open"))),
		uintptr(unsafe.Pointer(utf16(path))),
		0, 0, 1) // SW_SHOWNORMAL
}

func platformOpenFolder(path string) { openFolder(path) }

func platformOpenBrowser(url string) bool {
	ret, _, _ := procShellExecuteW.Call(0,
		uintptr(unsafe.Pointer(utf16("open"))),
		uintptr(unsafe.Pointer(utf16(url))),
		0, 0, 1) // SW_SHOWNORMAL
	return ret > 32
}

func trayWndProc(hwnd uintptr, message uint32, wParam, lParam uintptr) uintptr {
	switch message {
	case wmTrayCallback:
		switch uint32(lParam) {
		case wmLButtonUp:
			if trayServer != nil {
				go platformShowUI()
			}
		case wmRButtonUp:
			showTrayMenu(hwnd)
		}
		return 0
	case wmDestroy:
		var nid notifyIconData
		nid.cbSize = uint32(unsafe.Sizeof(nid))
		nid.hWnd = hwnd
		nid.uID = 1
		procShellNotifyIconW.Call(nimDelete, uintptr(unsafe.Pointer(&nid)))
		procPostQuitMessage.Call(0)
		return 0
	}
	ret, _, _ := procDefWindowProcW.Call(hwnd, uintptr(message), wParam, lParam)
	return ret
}

func showTrayMenu(hwnd uintptr) {
	menu, _, _ := procCreatePopupMenu.Call()
	if menu == 0 {
		return
	}
	defer procDestroyMenu.Call(menu)
	procAppendMenuW.Call(menu, mfString, idShowCode,
		uintptr(unsafe.Pointer(utf16("Open Toho Transfer"))))
	procAppendMenuW.Call(menu, mfString, idOpenFolder,
		uintptr(unsafe.Pointer(utf16("Open transfer folder"))))
	updateLabel := "Check for updates"
	if trayServer != nil {
		if u := trayServer.updateSnapshot(); u.Available {
			updateLabel = "Update to " + u.Latest
		}
	}
	procAppendMenuW.Call(menu, mfString, idUpdate,
		uintptr(unsafe.Pointer(utf16(updateLabel))))
	procAppendMenuW.Call(menu, mfSeparator, 0, 0)
	procAppendMenuW.Call(menu, mfString, idExit,
		uintptr(unsafe.Pointer(utf16("Exit Toho Transfer"))))
	var pt point
	procGetCursorPos.Call(uintptr(unsafe.Pointer(&pt)))
	procSetForegroundWindow.Call(hwnd)
	cmd, _, _ := procTrackPopupMenu.Call(menu,
		uintptr(tpmReturnCmd|tpmRightAlign),
		uintptr(pt.x), uintptr(pt.y), 0, hwnd, 0)
	switch cmd {
	case idShowCode:
		if trayServer != nil {
			go platformShowUI()
		}
	case idUpdate:
		if trayServer != nil {
			go trayServer.trayUpdateAction()
		}
	case idOpenFolder:
		if trayServer != nil {
			openFolder(trayServer.root)
		}
	case idExit:
		// Clean exit: the helper is meant to run quietly; Exit is the
		// user's explicit choice from the tray.
		var nid notifyIconData
		nid.cbSize = uint32(unsafe.Sizeof(nid))
		nid.hWnd = hwnd
		nid.uID = 1
		procShellNotifyIconW.Call(nimDelete, uintptr(unsafe.Pointer(&nid)))
		exitProcess(0)
	}
}

func exitProcess(code int) {
	proc := kernel32.NewProc("ExitProcess")
	proc.Call(uintptr(code))
}

// platformStartTray runs the tray icon message loop on its own OS thread.
func platformStartTray(s *Server) {
	trayServer = s
	go func() {
		runtime.LockOSThread()
		hInstance, _, _ := procGetModuleHandleW.Call(0)
		className := utf16("PhoneTransferTray")
		wc := wndClassEx{
			lpfnWndProc:   syscall.NewCallback(trayWndProc),
			hInstance:     hInstance,
			lpszClassName: className,
		}
		wc.cbSize = uint32(unsafe.Sizeof(wc))
		procRegisterClassExW.Call(uintptr(unsafe.Pointer(&wc)))
		hwnd, _, _ := procCreateWindowExW.Call(0,
			uintptr(unsafe.Pointer(className)),
			uintptr(unsafe.Pointer(utf16("Toho Transfer"))),
			0, 0, 0, 0, 0, 0, 0, hInstance, 0)
		if hwnd == 0 {
			return
		}
		trayMu.Lock()
		trayHwnd = hwnd
		trayMu.Unlock()

		icon := tohoIcon(32) // Toho logo, not generic IDI_APPLICATION
		if icon == 0 {
			icon, _, _ = procLoadIconW.Call(0, 32512)
		}
		var nid notifyIconData
		nid.cbSize = uint32(unsafe.Sizeof(nid))
		nid.hWnd = hwnd
		nid.uID = 1
		nid.uFlags = nifMessage | nifIcon | nifTip
		nid.uCallbackMessage = wmTrayCallback
		nid.hIcon = icon
		copyUTF16(nid.szTip[:], "Toho Transfer — click to open")
		procShellNotifyIconW.Call(nimAdd, uintptr(unsafe.Pointer(&nid)))

		var m msg
		for {
			ret, _, _ := procGetMessageW.Call(
				uintptr(unsafe.Pointer(&m)), 0, 0, 0)
			if int32(ret) <= 0 {
				break
			}
			procTranslateMessage.Call(uintptr(unsafe.Pointer(&m)))
			procDispatchMessageW.Call(uintptr(unsafe.Pointer(&m)))
		}
	}()
}
