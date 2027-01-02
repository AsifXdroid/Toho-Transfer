package main

import (
	"bytes"
	_ "embed"
	"image"
	_ "image/png"
)

// Toho T-arrow logo (Asif's mark): tray, taskbar/window, EXE,
// AppImage/desktop and transfer-folder icon all use this one asset.
//
//go:embed icon.png
var iconPNG []byte

//go:embed icon.ico
var iconICO []byte


func decodeIconPNG() (image.Image, string, error) {
	return image.Decode(bytes.NewReader(iconPNG))
}
