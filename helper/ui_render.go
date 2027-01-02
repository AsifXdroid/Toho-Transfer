package main

// Shared software renderer for the app window: draws one frame into an
// RGBA framebuffer at any size/scale. Windows presents it with
// StretchDIBits, Linux with X11 PutImage — identical pixels, and a
// test can render a PNG headlessly for design QA.

import (
	_ "embed"
	"image"
	"image/color"
	"strings"
	"sync"

	"golang.org/x/image/font"
	"golang.org/x/image/font/opentype"
	"golang.org/x/image/math/fixed"
)

//go:embed fonts/toho_regular.ttf
var fontRegular []byte

//go:embed fonts/toho_medium.ttf
var fontMedium []byte

//go:embed fonts/toho_semibold.ttf
var fontSemibold []byte

var (
	colBlack  = color.RGBA{0, 0, 0, 255}
	colCard   = color.RGBA{0x11, 0x11, 0x11, 255}
	colBorder = color.RGBA{0x2A, 0x2A, 0x2A, 255}
	colWhite  = color.RGBA{0xFF, 0xFF, 0xFF, 255}
	colMuted  = color.RGBA{0x9A, 0x9A, 0x9A, 255}
	colGreen  = color.RGBA{0x4A, 0xDE, 0x80, 255} // exact logo green, rare/small
)

type hitRegion struct {
	id         string
	x, y, w, h int
}

type frame struct {
	img   *image.RGBA
	scale float64
	hits  []hitRegion
	faces map[string]font.Face
}

var parsedFonts sync.Once
var fontByWeight = map[string]*opentype.Font{}

func loadFonts() {
	parsedFonts.Do(func() {
		for name, data := range map[string][]byte{
			"regular": fontRegular, "medium": fontMedium, "semibold": fontSemibold,
		} {
			if f, err := opentype.Parse(data); err == nil {
				fontByWeight[name] = f
			}
		}
	})
}

func (f *frame) face(weight string, size float64) font.Face {
	key := weight + "/" + strings.TrimSpace(strings.Repeat("x", int(size*2)))
	if fc, ok := f.faces[key]; ok {
		return fc
	}
	loadFonts()
	fc, err := opentype.NewFace(fontByWeight[weight], &opentype.FaceOptions{
		Size: size * f.scale, DPI: 72, Hinting: font.HintingFull,
	})
	if err != nil {
		return nil
	}
	f.faces[key] = fc
	return fc
}

func (f *frame) s(v float64) int { return int(v*f.scale + 0.5) }

func (f *frame) fillRect(x, y, w, h int, c color.RGBA) {
	b := f.img.Bounds()
	for yy := y; yy < y+h; yy++ {
		if yy < b.Min.Y || yy >= b.Max.Y {
			continue
		}
		for xx := x; xx < x+w; xx++ {
			if xx < b.Min.X || xx >= b.Max.X {
				continue
			}
			f.img.SetRGBA(xx, yy, c)
		}
	}
}

// roundedRect fills a rounded rect; border>0 strokes it in bc.
func (f *frame) roundedRect(x, y, w, h, r int, fill, bc color.RGBA, border int) {
	for yy := y; yy < y+h; yy++ {
		for xx := x; xx < x+w; xx++ {
			dx, dy := 0, 0
			if xx < x+r {
				dx = x + r - xx
			} else if xx >= x+w-r {
				dx = xx - (x + w - r - 1)
			}
			if yy < y+r {
				dy = y + r - yy
			} else if yy >= y+h-r {
				dy = yy - (y + h - r - 1)
			}
			d2 := dx*dx + dy*dy
			if d2 > r*r {
				continue
			}
			c := fill
			if border > 0 && d2 > (r-border)*(r-border) && (dx > 0 || dy > 0) ||
				border > 0 && (xx < x+border || xx >= x+w-border || yy < y+border || yy >= y+h-border) {
				c = bc
			}
			if xx >= 0 && yy >= 0 && xx < f.img.Bounds().Dx() && yy < f.img.Bounds().Dy() {
				f.img.SetRGBA(xx, yy, c)
			}
		}
	}
}

func (f *frame) circle(cx, cy, r int, c color.RGBA) {
	for yy := cy - r; yy <= cy+r; yy++ {
		for xx := cx - r; xx <= cx+r; xx++ {
			if (xx-cx)*(xx-cx)+(yy-cy)*(yy-cy) <= r*r &&
				xx >= 0 && yy >= 0 && xx < f.img.Bounds().Dx() && yy < f.img.Bounds().Dy() {
				f.img.SetRGBA(xx, yy, c)
			}
		}
	}
}

func (f *frame) textWidth(weight string, size float64, s string) int {
	fc := f.face(weight, size)
	if fc == nil {
		return 0
	}
	return font.MeasureString(fc, s).Ceil()
}

// text draws at logical x, baseline y. Returns logical width.
func (f *frame) text(weight string, size float64, x, y float64, c color.RGBA, s string) float64 {
	fc := f.face(weight, size)
	if fc == nil {
		return 0
	}
	d := &font.Drawer{
		Dst: f.img, Src: image.NewUniform(c), Face: fc,
		Dot: fixed.P(f.s(x), f.s(y)),
	}
	d.DrawString(s)
	return float64(font.MeasureString(fc, s).Ceil()) / f.scale
}

// wrap breaks s into lines fitting maxW logical px.
func (f *frame) wrap(weight string, size, maxW float64, s string) []string {
	var lines []string
	line := ""
	for _, word := range strings.Fields(s) {
		try := word
		if line != "" {
			try = line + " " + word
		}
		if float64(f.textWidth(weight, size, try))/f.scale > maxW && line != "" {
			lines = append(lines, line)
			line = word
		} else {
			line = try
		}
	}
	if line != "" {
		lines = append(lines, line)
	}
	return lines
}

func (f *frame) bullet(x, y, maxW float64, s string) float64 {
	f.circle(f.s(x+4), f.s(y-5), f.s(3), colGreen)
	lines := f.wrap("regular", 15, maxW-20, s)
	for i, ln := range lines {
		f.text("regular", 15, x+20, y+float64(i)*21, colWhite, ln)
	}
	return float64(len(lines)) * 21
}

// button draws a pill; primary=white fill black text (mobile hero),
// else dark card. Registers a hit region. Returns logical width.
func (f *frame) button(id, label string, x, y float64, primary bool) float64 {
	w := float64(f.textWidth("semibold", 16, label))/f.scale + 52
	h := 48.0
	fill, tc, bc := colCard, colWhite, colBorder
	if primary {
		fill, tc, bc = colWhite, colBlack, colWhite
	}
	f.roundedRect(f.s(x), f.s(y), f.s(w), f.s(h), f.s(h/2), fill, bc, f.s(1))
	tw := float64(f.textWidth("semibold", 16, label)) / f.scale
	f.text("semibold", 16, x+(w-tw)/2, y+31, tc, label)
	f.hits = append(f.hits, hitRegion{id, f.s(x), f.s(y), f.s(w), f.s(h)})
	return w
}

// logo draws the Toho T-arrow mark (white + green arrow), size px box.
func (f *frame) logo(x, y, size float64) {
	u := size / 108
	// Top bar of the T.
	f.roundedRect(f.s(x+20*u), f.s(y+28*u), f.s(62*u), f.s(15*u), f.s(7*u), colWhite, colWhite, 0)
	// Stem.
	f.roundedRect(f.s(x+40*u), f.s(y+43*u), f.s(15*u), f.s(38*u), f.s(7*u), colWhite, colWhite, 0)
	// Green arrow head pointing down-right.
	for i := 0; i < f.s(26*u); i++ {
		for j := 0; j < f.s(26*u)-i; j++ {
			xx := f.s(x+58*u) + j
			yy := f.s(y+52*u) + i
			if xx >= 0 && yy >= 0 && xx < f.img.Bounds().Dx() && yy < f.img.Bounds().Dy() {
				f.img.SetRGBA(xx, yy, colGreen)
			}
		}
	}
}

// Desktop layout, mobile style: left sidebar navigation, content area
// with cards. Black ~70 / white ~20 / green ~10 (logo green, small).
func renderFrame(snap uiSnapshot, w, h int, scale float64) (*image.RGBA, []hitRegion) {
	if scale <= 0 {
		scale = 1
	}
	f := &frame{img: image.NewRGBA(image.Rect(0, 0, w, h)), scale: scale, faces: map[string]font.Face{}}
	f.fillRect(0, 0, w, h, colBlack)
	lw, lh := float64(w)/scale, float64(h)/scale

	// Sidebar.
	sideW := 228.0
	if lw < 760 {
		sideW = 76
	}
	f.fillRect(0, 0, f.s(sideW), h, colCard)
	f.fillRect(f.s(sideW), 0, f.s(1), h, colBorder)
	f.logo(18, 22, 62)
	if sideW > 100 {
		f.text("semibold", 19, 84, 52, colWhite, "Toho")
		f.text("semibold", 19, 84, 74, colWhite, "Transfer")
	}
	nav := []struct {
		id, label string
		screen    uiScreen
	}{
		{"nav-home", "Home", screenHome},
		{"nav-settings", "Settings", screenSettings},
	}
	ny := 118.0
	for _, n := range nav {
		active := snap.screen == n.screen
		label := n.label
		if sideW <= 100 {
			label = label[:1]
		}
		bw := sideW - 36
		fill, tc := colCard, colMuted
		if active {
			fill, tc = colWhite, colBlack
		}
		f.roundedRect(f.s(18), f.s(ny), f.s(bw), f.s(46), f.s(23), fill, fill, 0)
		if active {
			f.circle(f.s(38), f.s(ny+23), f.s(4), colGreen)
		}
		f.text("semibold", 16, 54, ny+30, tc, label)
		f.hits = append(f.hits, hitRegion{n.id, f.s(18), f.s(ny), f.s(bw), f.s(46)})
		ny += 58
	}
	// Sidebar footer: version, quiet.
	if sideW > 100 {
		f.text("regular", 13, 28, lh-28, colMuted, "Version "+version)
	}
	// Version counter, bottom-right corner, always visible (Asif).
	vw := float64(f.textWidth("regular", 13, "v"+version)) / f.scale
	f.text("regular", 13, lw-20-vw, lh-16, colMuted, "v"+version)

	// Content.
	x := sideW + 44
	contentW := lw - x - 44
	if contentW > 860 {
		contentW = 860
	}
	y := 52.0
	if snap.screen == screenSettings {
		y = f.renderSettings(snap, x, y, contentW)
	} else {
		y = f.renderHome(snap, x, y, contentW)
	}
	if snap.message != "" {
		y += 14
		for _, ln := range f.wrap("regular", 15, contentW, snap.message) {
			f.text("regular", 15, x, y+16, colMuted, ln)
			y += 22
		}
	}
	return f.img, f.hits
}

func (f *frame) card(x, y, w, h float64) {
	f.roundedRect(f.s(x), f.s(y), f.s(w), f.s(h), f.s(24), colCard, colBorder, f.s(1))
}

func (f *frame) renderHome(snap uiSnapshot, x, y, w float64) float64 {
	f.text("semibold", 38, x, y+38, colWhite, snap.name)
	y += 62
	f.circle(f.s(x+6), f.s(y-5), f.s(5), colGreen)
	status := "Laptop ready"
	if snap.paired() {
		status = "Phone paired — " + strings.Join(snap.devices, ", ")
	}
	f.text("medium", 17, x+22, y, colGreen, status)
	y += 36

	// Two columns on a wide window: hero left, folded cards right.
	twoCol := w >= 640
	colW := w
	rightX, rightY := x, y
	if twoCol {
		colW = (w - 20) * 0.56
		rightX = x + colW + 20
	}
	leftY := y

	// Hero: code when unpaired/shown, folder when paired.
	if snap.code != "" {
		f.card(x, leftY, colW, 212)
		f.text("medium", 12, x+28, leftY+38, colMuted, "PAIRING CODE")
		f.text("regular", 14, x+28, leftY+60, colMuted, "Type in the phone app, only once.")
		f.text("semibold", 54, x+28, leftY+124, colWhite, snap.code)
		label := "Copy code"
		if snap.copied {
			label = "Copied"
		}
		f.button("copy", label, x+28, leftY+144, true)
		leftY += 212 + 18
		// Folder folds under the hero only in this state.
		f.card(x, leftY, colW, 128)
		f.text("semibold", 20, x+28, leftY+40, colWhite, "Files from the phone")
		f.text("regular", 14, x+28, leftY+64, colMuted, truncate(snap.root, 44))
		f.button("open-folder", "Open folder", x+28, leftY+128-60, false)
		leftY += 128 + 18
	} else {
		f.card(x, leftY, colW, 184)
		f.text("semibold", 26, x+28, leftY+50, colWhite, "Files from the phone")
		f.text("regular", 15, x+28, leftY+78, colMuted, truncate(snap.root, 48))
		f.button("open-folder", "Open folder", x+28, leftY+104, true)
		leftY += 184 + 18
		if snap.paired() {
			f.button("pair", "Show new code", x, leftY, false)
			leftY += 48 + 18
		}
	}

	// Right column: only cards that need attention, folded otherwise.
	if !twoCol {
		rightY = leftY
	}
	if snap.firewall.state == firewallBlocked && !snap.paired() {
		rw := w - (rightX - x)
		lines := float64(len(f.wrap("regular", 15, rw-76, snap.firewall.detail)))
		ch := 84 + lines*21 + 72
		f.card(rightX, rightY, rw, ch)
		f.text("semibold", 20, rightX+28, rightY+40, colWhite, "Firewall")
		f.bullet(rightX+28, rightY+70, rw-56, snap.firewall.detail)
		label := "Allow in firewall"
		if snap.fwBusy {
			label = "Waiting…"
		}
		f.button("firewall", label, rightX+28, rightY+ch-68, false)
		rightY += ch + 18
	}
	if snap.update.Available || snap.update.Applying || snap.update.Stage == "failed" {
		rw := w - (rightX - x)
		busy := snap.upBusy || snap.update.Applying
		ch := 180.0
		if busy || snap.update.Stage == "failed" {
			ch = 216
		}
		f.card(rightX, rightY, rw, ch)
		title := "Update ready — " + snap.update.Latest
		if snap.update.Stage == "failed" && !busy {
			title = "Update did not finish"
		}
		f.text("semibold", 20, rightX+28, rightY+40, colWhite, title)
		f.bullet(rightX+28, rightY+70, rw-56, "Pairing and files stay as they are.")
		if busy || snap.update.Stage == "failed" {
			stage := updateStageWords(snap.update)
			f.text("regular", 15, rightX+28, rightY+112, colWhite, stage)
			// Progress bar: track + green fill, % already in stage words.
			bx, by, bw := rightX+28, rightY+126, rw-56
			f.roundedRect(f.s(bx), f.s(by), f.s(bw), f.s(6), f.s(3), colBorder, colBorder, 0)
			pct := snap.update.Percent
			if pct < 0 {
				pct = 0
			}
			if pct > 100 {
				pct = 100
			}
			if pct > 0 {
				f.roundedRect(f.s(bx), f.s(by), f.s(bw*float64(pct)/100), f.s(6), f.s(3), colGreen, colGreen, 0)
			}
		}
		label := "Update"
		if busy {
			label = "Updating…"
		} else if snap.update.Stage == "failed" {
			label = "Try update again"
		}
		f.button("update", label, rightX+28, rightY+ch-68, true)
		rightY += ch + 18
	}
	if twoCol && rightY == y {
		// Nothing needs attention: quiet status bullets, no empty cards.
		f.bullet(rightX, rightY+16, w-(rightX-x), "Same Wi-Fi, phone hotspot, or USB tethering.")
		rightY += 30
		f.bullet(rightX, rightY+16, w-(rightX-x), "Close this window — Toho Transfer keeps running.")
		rightY += 30
	}
	if rightY > leftY {
		leftY = rightY
	}
	if !twoCol {
		f.bullet(x, leftY+16, w, "Same Wi-Fi, phone hotspot, or USB tethering.")
		leftY += 30
	}
	return leftY
}

func (f *frame) renderSettings(snap uiSnapshot, x, y, w float64) float64 {
	f.text("semibold", 38, x, y+38, colWhite, "Settings")
	y += 78
	f.card(x, y, w, 210)
	f.bullet(x+28, y+44, w-56, "Version "+version)
	f.bullet(x+28, y+74, w-56, "Laptop — "+snap.name)
	f.bullet(x+28, y+104, w-56, "Folder — "+truncate(snap.root, 62))
	f.bullet(x+28, y+134, w-56, autostartStatusWords(snap.autostart))
	fw := "Firewall — checking…"
	if snap.firewall.state == firewallAllowed {
		fw = "Firewall — allows Toho Transfer."
	} else if snap.firewall.state == firewallBlocked {
		fw = "Firewall — may block the phone. Allow it from Home."
	} else if snap.firewall.state == firewallNoCheck {
		fw = "Firewall — not checked (needs permission to check). Phone paired and working means it is fine."
	}
	f.bullet(x+28, y+164, w-56, fw)
	y += 210 + 22
	autoLabel := "Start when laptop starts: Off"
	if snap.autostart {
		autoLabel = "Start when laptop starts: On"
	}
	f.button("autostart-toggle", autoLabel, x, y, false)
	y += 48 + 16
	label := "Check for updates"
	if snap.upBusy {
		label = "Checking…"
	}
	f.button("check-update", label, x, y, false)
	y += 48 + 16
	if snap.paired() {
		fl := "Forget paired phone"
		if snap.confirm == "forget" {
			fl = "Tap again to forget"
		}
		f.button("forget", fl, x, y, false)
		y += 48 + 16
	}
	sl := "Stop Toho Transfer"
	if snap.confirm == "stop" {
		sl = "Tap again to stop"
	}
	f.button("stop", sl, x, y, false)
	return y + 48 + 10
}

func truncate(s string, n int) string {
	if len([]rune(s)) <= n {
		return s
	}
	r := []rune(s)
	return "…" + string(r[len(r)-n+1:])
}
