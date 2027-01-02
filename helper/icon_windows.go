//go:build windows

package main

import (
	"bytes"
	"image"
	_ "image/png"
	"sync"
	"syscall"
	"unsafe"
)

var (
	procCreateBitmap       = gdi32.NewProc("CreateBitmap")
	procCreateIconIndirect = user32.NewProc("CreateIconIndirect")
	procDestroyIcon        = user32.NewProc("DestroyIcon")
	procSendMessageW       = user32.NewProc("SendMessageW")
)

type iconInfo struct {
	fIcon    int32
	xHotspot uint32
	yHotspot uint32
	hbmMask  uintptr
	hbmColor uintptr
}

var (
	iconMu    sync.Mutex
	iconCache = map[int]uintptr{}
)

// tohoIcon builds an HICON from the embedded logo PNG at size px
// (nearest-neighbour downscale from 256, alpha preserved via mask).
func tohoIcon(size int) uintptr {
	iconMu.Lock()
	defer iconMu.Unlock()
	if h, ok := iconCache[size]; ok {
		return h
	}
	img, _, err := image.Decode(bytes.NewReader(iconPNG))
	if err != nil {
		return 0
	}
	b := img.Bounds()
	bgra := make([]byte, size*size*4)
	mask := make([]byte, ((size+15)/16)*2*size) // 1bpp, word-aligned rows
	rowBytes := ((size + 15) / 16) * 2
	for y := 0; y < size; y++ {
		sy := b.Min.Y + y*b.Dy()/size
		for x := 0; x < size; x++ {
			sx := b.Min.X + x*b.Dx()/size
			r, g, bl, a := img.At(sx, sy).RGBA()
			i := (y*size + x) * 4
			bgra[i], bgra[i+1], bgra[i+2], bgra[i+3] =
				byte(bl>>8), byte(g>>8), byte(r>>8), byte(a>>8)
			if a < 0x8000 {
				mask[y*rowBytes+x/8] |= 0x80 >> uint(x%8)
			}
		}
	}
	hbmColor, _, _ := procCreateBitmap.Call(uintptr(size), uintptr(size),
		1, 32, uintptr(unsafe.Pointer(&bgra[0])))
	hbmMask, _, _ := procCreateBitmap.Call(uintptr(size), uintptr(size),
		1, 1, uintptr(unsafe.Pointer(&mask[0])))
	if hbmColor == 0 || hbmMask == 0 {
		return 0
	}
	ii := iconInfo{fIcon: 1, hbmMask: hbmMask, hbmColor: hbmColor}
	h, _, _ := procCreateIconIndirect.Call(uintptr(unsafe.Pointer(&ii)))
	// Bitmaps are copied by CreateIconIndirect; caller frees originals
	// via DeleteObject — reuse DestroyIcon proc table entry is wrong,
	// so leak two small bitmaps per size (max 2 sizes, process life).
	_ = procDestroyIcon
	if h != 0 {
		iconCache[size] = h
	}
	return h
}

// setWindowIcon: taskbar + title-bar icon for the app window.
func setWindowIcon(hwnd uintptr) {
	const wmSetIcon = 0x0080
	if h := tohoIcon(32); h != 0 {
		procSendMessageW.Call(hwnd, wmSetIcon, 1, h) // ICON_BIG
	}
	if h := tohoIcon(16); h != 0 {
		procSendMessageW.Call(hwnd, wmSetIcon, 0, h) // ICON_SMALL
	}
}
