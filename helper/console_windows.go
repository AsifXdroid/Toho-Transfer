//go:build windows

package main

import "unsafe"

// Double-clicking the EXE must open only the app window, never a
// terminal (Asif). The binary keeps the console subsystem so
// `-version` and logs still work from a real terminal; at startup we
// hide the console only when this process is its sole owner (i.e.
// Windows created it for a double-click launch). Launched from an
// existing terminal, the console is shared and stays visible.
var (
	procGetConsoleWindow      = kernel32.NewProc("GetConsoleWindow")
	procGetConsoleProcessList = kernel32.NewProc("GetConsoleProcessList")
)

func platformHideOwnConsole() {
	hwnd, _, _ := procGetConsoleWindow.Call()
	if hwnd == 0 {
		return
	}
	var pids [4]uint32
	n, _, _ := procGetConsoleProcessList.Call(
		uintptr(unsafe.Pointer(&pids[0])), uintptr(len(pids)))
	if n <= 1 {
		procShowWindow.Call(hwnd, swHide)
	}
}
