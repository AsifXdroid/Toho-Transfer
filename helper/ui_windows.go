//go:build windows

package main

// Native Win32 app window. Paints the shared framebuffer with
// StretchDIBits; mouse clicks hit-test the same regions the renderer
// registered. Closing hides to the tray — the helper keeps running.

import (
	"fmt"
	"runtime"
	"sync"
	"syscall"
	"time"
	"unsafe"
)

var (
	gdi32       = syscall.NewLazyDLL("gdi32.dll")
	dwmapi      = syscall.NewLazyDLL("dwmapi.dll")
	kernel32dll = syscall.NewLazyDLL("kernel32.dll")

	procBeginPaint       = user32.NewProc("BeginPaint")
	procEndPaint         = user32.NewProc("EndPaint")
	procGetClientRect    = user32.NewProc("GetClientRect")
	procInvalidateRect   = user32.NewProc("InvalidateRect")
	procShowWindow       = user32.NewProc("ShowWindow")
	procSetTimer         = user32.NewProc("SetTimer")
	procPostMessageW     = user32.NewProc("PostMessageW")
	procGetDpiForWindow  = user32.NewProc("GetDpiForWindow")
	procLoadCursorW      = user32.NewProc("LoadCursorW")
	procStretchDIBits    = gdi32.NewProc("StretchDIBits")
	procDwmSetWindowAttr = dwmapi.NewProc("DwmSetWindowAttribute")
	procOpenClipboard    = user32.NewProc("OpenClipboard")
	procEmptyClipboard   = user32.NewProc("EmptyClipboard")
	procSetClipboardData = user32.NewProc("SetClipboardData")
	procCloseClipboard   = user32.NewProc("CloseClipboard")
	procGlobalAlloc      = kernel32dll.NewProc("GlobalAlloc")
	procGlobalLock       = kernel32dll.NewProc("GlobalLock")
	procGlobalUnlock     = kernel32dll.NewProc("GlobalUnlock")
)

const (
	wmPaint      = 0x000F
	wmSize       = 0x0005
	wmClose      = 0x0010
	wmTimer      = 0x0113
	wmUIRefresh  = 0x0400 + 10
	wmUIShow     = 0x0400 + 11
	wsOverlapped = 0x00CF0000
	wsVisible    = 0x10000000
	swShow       = 5
	swHide       = 0
	cwUseDefault = 0x80000000
)

type rect struct{ left, top, right, bottom int32 }
type paintStruct struct {
	hdc         uintptr
	erase       int32
	rcPaint     rect
	restore     int32
	incUpdate   int32
	rgbReserved [32]byte
}
type bitmapInfoHeader struct {
	size          uint32
	width, height int32
	planes        uint16
	bitCount      uint16
	compression   uint32
	sizeImage     uint32
	xPels, yPels  int32
	clrUsed       uint32
	clrImportant  uint32
}

var (
	uiServer *Server
	uiMu     sync.Mutex
	uiHwnd   uintptr
	uiHits   []hitRegion
	uiReady  = make(chan bool, 1)
)

func sleepMS(ms int) { time.Sleep(time.Duration(ms) * time.Millisecond) }

func platformUIRefresh() {
	uiMu.Lock()
	hwnd := uiHwnd
	uiMu.Unlock()
	if hwnd != 0 {
		procPostMessageW.Call(hwnd, wmUIRefresh, 0, 0)
	}
}

func platformShowUI() bool {
	uiMu.Lock()
	hwnd := uiHwnd
	uiMu.Unlock()
	if hwnd == 0 {
		return false
	}
	procPostMessageW.Call(hwnd, wmUIShow, 0, 0)
	return true
}

// platformStartUI creates the window on its own thread. show=false is
// autostart (-quiet): window exists hidden, tray click shows it.
func platformStartUI(s *Server, show bool) bool {
	uiServer = s
	go uiWindowLoop(show)
	select {
	case ok := <-uiReady:
		return ok
	case <-time.After(3 * time.Second):
		return false
	}
}

func uiWindowLoop(show bool) {
	runtime.LockOSThread()
	hInstance, _, _ := procGetModuleHandleW.Call(0)
	className := utf16("TohoTransferApp")
	cursor, _, _ := procLoadCursorW.Call(0, 32512) // IDC_ARROW
	wc := wndClassEx{
		lpfnWndProc:   syscall.NewCallback(uiWndProc),
		hInstance:     hInstance,
		hIcon:         tohoIcon(32),
		hCursor:       cursor,
		lpszClassName: className,
		hIconSm:       tohoIcon(16),
	}
	wc.cbSize = uint32(unsafe.Sizeof(wc))
	procRegisterClassExW.Call(uintptr(unsafe.Pointer(&wc)))
	style := uintptr(wsOverlapped)
	if show {
		style |= wsVisible
	}
	hwnd, _, _ := procCreateWindowExW.Call(0,
		uintptr(unsafe.Pointer(className)),
		uintptr(unsafe.Pointer(utf16("Toho Transfer"))),
		style,
		cwUseDefault, cwUseDefault, 1120, 720,
		0, 0, hInstance, 0)
	if hwnd == 0 {
		uiReady <- false
		return
	}
	setWindowIcon(hwnd)
	// Dark title bar to match the black app.
	dark := int32(1)
	procDwmSetWindowAttr.Call(hwnd, 20, uintptr(unsafe.Pointer(&dark)), 4)
	uiMu.Lock()
	uiHwnd = hwnd
	uiMu.Unlock()
	procSetTimer.Call(hwnd, 1, 1000, 0) // status refresh
	uiReady <- true
	var m msg
	for {
		ret, _, _ := procGetMessageW.Call(uintptr(unsafe.Pointer(&m)), 0, 0, 0)
		if int32(ret) <= 0 {
			break
		}
		procTranslateMessage.Call(uintptr(unsafe.Pointer(&m)))
		procDispatchMessageW.Call(uintptr(unsafe.Pointer(&m)))
	}
}

func uiWndProc(hwnd uintptr, message uint32, wParam, lParam uintptr) uintptr {
	switch message {
	case wmPaint:
		var ps paintStruct
		hdc, _, _ := procBeginPaint.Call(hwnd, uintptr(unsafe.Pointer(&ps)))
		var rc rect
		procGetClientRect.Call(hwnd, uintptr(unsafe.Pointer(&rc)))
		w, h := int(rc.right-rc.left), int(rc.bottom-rc.top)
		if w > 0 && h > 0 && uiServer != nil {
			dpi, _, _ := procGetDpiForWindow.Call(hwnd)
			scale := 1.0
			if dpi > 0 {
				scale = float64(dpi) / 96.0
			}
			img, hits := renderFrame(uiServer.uiSnapshot(), w, h, scale)
			uiMu.Lock()
			uiHits = hits
			uiMu.Unlock()
			// RGBA -> BGRA for StretchDIBits.
			pix := img.Pix
			for i := 0; i+3 < len(pix); i += 4 {
				pix[i], pix[i+2] = pix[i+2], pix[i]
			}
			bmi := bitmapInfoHeader{size: 40, width: int32(w), height: -int32(h),
				planes: 1, bitCount: 32}
			procStretchDIBits.Call(hdc, 0, 0, uintptr(w), uintptr(h),
				0, 0, uintptr(w), uintptr(h),
				uintptr(unsafe.Pointer(&pix[0])),
				uintptr(unsafe.Pointer(&bmi)), 0, 0x00CC0020) // SRCCOPY
		}
		procEndPaint.Call(hwnd, uintptr(unsafe.Pointer(&ps)))
		return 0
	case wmLButtonUp:
		x, y := int(int16(lParam)), int(int16(lParam>>16))
		uiMu.Lock()
		hits := append([]hitRegion(nil), uiHits...)
		uiMu.Unlock()
		for _, hit := range hits {
			if x >= hit.x && x < hit.x+hit.w && y >= hit.y && y < hit.y+hit.h {
				if uiServer != nil {
					go uiServer.uiAction(hit.id)
				}
				break
			}
		}
		return 0
	case wmSize, wmTimer, wmUIRefresh:
		procInvalidateRect.Call(hwnd, 0, 0)
		return 0
	case wmUIShow:
		procShowWindow.Call(hwnd, swShow)
		procSetForegroundWindow.Call(hwnd)
		procInvalidateRect.Call(hwnd, 0, 0)
		return 0
	case wmClose:
		// Hide, keep running quietly (tray/shortcut reopens).
		procShowWindow.Call(hwnd, swHide)
		return 0
	}
	ret, _, _ := procDefWindowProcW.Call(hwnd, uintptr(message), wParam, lParam)
	return ret
}

func platformCopyText(s string) error {
	utf, err := syscall.UTF16FromString(s)
	if err != nil {
		return err
	}
	if ret, _, _ := procOpenClipboard.Call(0); ret == 0 {
		return fmt.Errorf("clipboard unavailable")
	}
	defer procCloseClipboard.Call()
	procEmptyClipboard.Call()
	h, _, _ := procGlobalAlloc.Call(0x0002, uintptr(len(utf)*2)) // GMEM_MOVEABLE
	if h == 0 {
		return fmt.Errorf("clipboard unavailable")
	}
	p, _, _ := procGlobalLock.Call(h)
	if p == 0 {
		return fmt.Errorf("clipboard unavailable")
	}
	var ptr unsafe.Pointer
	*(*uintptr)(unsafe.Pointer(&ptr)) = p
	copy(unsafe.Slice((*uint16)(ptr), len(utf)), utf)
	procGlobalUnlock.Call(h)
	if ret, _, _ := procSetClipboardData.Call(13, h); ret == 0 { // CF_UNICODETEXT
		return fmt.Errorf("clipboard unavailable")
	}
	return nil
}
