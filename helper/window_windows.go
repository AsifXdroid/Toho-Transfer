//go:build windows

package main

// Real Windows app window (no terminal, no browser): pairing code big,
// folder, status + health plain. Close (X) hides to tray, keeps running;
// Quit only from tray menu. Black/white/green #4ADE80, big plain words.

import (
	"runtime"
	"sync"
	"syscall"
	"unsafe"
)

const (
	wsOverlappedWindow = 0x00CF0000
	wsVisible          = 0x10000000
	wsChild            = 0x40000000
	wsTabStop          = 0x00010000
	bsPushButton       = 0x00000000
	bsAutoCheckbox     = 0x00000003
	ssLeft             = 0x00000000
	wmClose            = 0x0010
	wmTimer            = 0x0113
	wmCtlColorStatic   = 0x0138
	swHide             = 0
	swShow             = 5
	colorWindow        = 5
	transparent        = 1
	idBtnFolder        = 2001
	idBtnPair          = 2002
	idBtnAllow         = 2003
	idChkAutoStart     = 2004
	bmGetCheck         = 0x00F0
	bmSetCheck         = 0x00F1
)

var (
	procShowWindow       = user32.NewProc("ShowWindow")
	procSetWindowTextW   = user32.NewProc("SetWindowTextW")
	procSendMessageW     = user32.NewProc("SendMessageW")
	procSetTimer         = user32.NewProc("SetTimer")
	procCreateSolidBrush = gdi32.NewProc("CreateSolidBrush")
	procSetTextColor     = gdi32.NewProc("SetTextColor")
	procSetBkMode        = gdi32.NewProc("SetBkMode")
	procCreateFontW      = gdi32.NewProc("CreateFontW")
	gdi32                = syscall.NewLazyDLL("gdi32.dll")
)

var (
	winMu       sync.Mutex
	winHwnd     uintptr
	winControls map[string]uintptr
	winServer   *Server
	blackBrush  uintptr
)

func makeFont(size int32, weight int32) uintptr {
	f, _, _ := procCreateFontW.Call(uintptr(uint32(-size)), 0, 0, 0, uintptr(weight),
		0, 0, 0, 1, 0, 0, 4, 0, uintptr(unsafe.Pointer(utf16("Segoe UI"))))
	return f
}

func addControl(class, text string, style uint32, x, y, w, h int32, id uintptr, font uintptr) uintptr {
	hwnd, _, _ := procCreateWindowExW.Call(0,
		uintptr(unsafe.Pointer(utf16(class))),
		uintptr(unsafe.Pointer(utf16(text))),
		uintptr(style|wsChild|wsVisible),
		uintptr(uint32(x)), uintptr(uint32(y)), uintptr(uint32(w)), uintptr(uint32(h)),
		winHwnd, id, 0, 0)
	if font != 0 {
		procSendMessageW.Call(hwnd, 0x0030, font, 1) // WM_SETFONT
	}
	return hwnd
}

func setText(key, text string) {
	if hwnd, ok := winControls[key]; ok {
		procSetWindowTextW.Call(hwnd, uintptr(unsafe.Pointer(utf16(text))))
	}
}

func refreshWindow() {
	s := winServer
	if s == nil {
		return
	}
	s.mu.Lock()
	name, enabled, code, devices := s.cfg.Name, s.cfg.PairingEnabled, s.cfg.PairingCode, len(s.cfg.Devices)
	s.mu.Unlock()
	if enabled && code != "" {
		setText("codeLabel", "Pairing code — type in the phone app, only once")
		setText("code", formatCode(code))
	} else if devices > 0 {
		setText("codeLabel", "A phone is paired")
		setText("code", "Ready")
	} else {
		setText("codeLabel", "No phone paired yet")
		setText("code", "Tap Pair a phone")
	}
	setText("ready", "● Laptop ready — "+name)
	setText("folder", "Files land here:\n"+s.root)
	setText("health", s.healthText())
	if ok, known := platformFirewallAllowed(); known && !ok {
		procShowWindow.Call(winControls["allow"], swShow)
	} else {
		procShowWindow.Call(winControls["allow"], swHide)
	}
}

func windowWndProc(hwnd uintptr, message uint32, wParam, lParam uintptr) uintptr {
	switch message {
	case wmClose:
		// Close hides to tray; helper keeps running. Quit = tray only.
		procShowWindow.Call(hwnd, swHide)
		return 0
	case wmTimer:
		refreshWindow()
		return 0
	case wmCtlColorStatic:
		procSetTextColor.Call(wParam, 0x00FFFFFF)
		procSetBkMode.Call(wParam, transparent)
		return blackBrush
	case wmCommand:
		switch uint32(wParam & 0xffff) {
		case idBtnFolder:
			if winServer != nil {
				openFolder(winServer.root)
			}
		case idBtnPair:
			if winServer != nil {
				winServer.mu.Lock()
				_, _ = winServer.reopenPairingLocked()
				winServer.mu.Unlock()
				refreshWindow()
			}
		case idBtnAllow:
			go func() { platformAllowFirewall(); refreshWindow() }()
		case idChkAutoStart:
			ret, _, _ := procSendMessageW.Call(winControls["autostart"], bmGetCheck, 0, 0)
			platformSetAutoStart(ret == 1)
		}
		return 0
	}
	ret, _, _ := procDefWindowProcW.Call(hwnd, uintptr(message), wParam, lParam)
	return ret
}

// platformShowWindow creates (once) and shows the app window.
func platformShowWindow(s *Server) bool {
	winMu.Lock()
	defer winMu.Unlock()
	winServer = s
	if winHwnd != 0 {
		refreshWindow()
		procShowWindow.Call(winHwnd, swShow)
		procSetForegroundWindow.Call(winHwnd)
		return true
	}
	done := make(chan bool, 1)
	go func() {
		runtime.LockOSThread()
		brush, _, _ := procCreateSolidBrush.Call(0x00000000)
		blackBrush = brush
		hInstance, _, _ := procGetModuleHandleW.Call(0)
		className := utf16("TohoTransferWindow")
		wc := wndClassEx{
			lpfnWndProc:   syscall.NewCallback(windowWndProc),
			hInstance:     hInstance,
			hbrBackground: blackBrush,
			lpszClassName: className,
		}
		wc.cbSize = uint32(unsafe.Sizeof(wc))
		procRegisterClassExW.Call(uintptr(unsafe.Pointer(&wc)))
		hwnd, _, _ := procCreateWindowExW.Call(0,
			uintptr(unsafe.Pointer(className)),
			uintptr(unsafe.Pointer(utf16("Toho Transfer"))),
			uintptr(wsOverlappedWindow),
			100, 100, 520, 640, 0, 0, hInstance, 0)
		if hwnd == 0 {
			done <- false
			return
		}
		winMu.Lock()
		winHwnd = hwnd
		winControls = map[string]uintptr{}
		big, title, body := makeFont(52, 600), makeFont(30, 600), makeFont(17, 400)
		winControls["title"] = addControl("STATIC", "Toho Transfer", ssLeft, 28, 20, 450, 40, 0, title)
		winControls["ready"] = addControl("STATIC", "", ssLeft, 28, 66, 450, 26, 0, body)
		winControls["codeLabel"] = addControl("STATIC", "", ssLeft, 28, 112, 450, 26, 0, body)
		winControls["code"] = addControl("STATIC", "", ssLeft, 28, 140, 450, 70, 0, big)
		winControls["health"] = addControl("STATIC", "", ssLeft, 28, 224, 460, 110, 0, body)
		winControls["allow"] = addControl("BUTTON", "Allow in Windows Firewall",
			bsPushButton|wsTabStop, 28, 336, 260, 44, idBtnAllow, body)
		winControls["folder"] = addControl("STATIC", "", ssLeft, 28, 396, 460, 52, 0, body)
		winControls["open"] = addControl("BUTTON", "Open folder",
			bsPushButton|wsTabStop, 28, 456, 170, 44, idBtnFolder, body)
		winControls["pair"] = addControl("BUTTON", "Pair a phone",
			bsPushButton|wsTabStop, 212, 456, 170, 44, idBtnPair, body)
		winControls["autostart"] = addControl("BUTTON", "Start with Windows",
			bsAutoCheckbox|wsTabStop, 28, 516, 260, 30, idChkAutoStart, body)
		if platformAutoStartEnabled() {
			procSendMessageW.Call(winControls["autostart"], bmSetCheck, 1, 0)
		}
		addControl("STATIC", "Closing this window keeps Toho Transfer running near the clock. Quit from there.",
			ssLeft, 28, 552, 460, 44, 0, body)
		winMu.Unlock()
		refreshWindow()
		procShowWindow.Call(hwnd, swShow)
		procSetTimer.Call(hwnd, 1, 2000, 0)
		done <- true
		var m msg
		for {
			ret, _, _ := procGetMessageW.Call(uintptr(unsafe.Pointer(&m)), 0, 0, 0)
			if int32(ret) <= 0 {
				break
			}
			procTranslateMessage.Call(uintptr(unsafe.Pointer(&m)))
			procDispatchMessageW.Call(uintptr(unsafe.Pointer(&m)))
		}
	}()
	return <-done
}
