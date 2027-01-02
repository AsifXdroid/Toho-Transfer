//go:build linux

package main

// Native X11 app window (pure Go protocol, no cgo/deps). Presents the
// shared framebuffer with PutImage. Works on X11 and XWayland
// (Hyprland etc.). If no DISPLAY, platformStartUI returns false and
// main falls back to the loopback page with a plain message.

import (
	"bufio"
	"encoding/binary"
	"fmt"
	"net"
	"os"
	"os/exec"
	"path/filepath"
	"strconv"
	"strings"
	"sync"
	"time"
)

type x11Conn struct {
	conn                                         net.Conn
	r                                            *bufio.Reader
	seq                                          uint16
	root                                         uint32
	win                                          uint32
	gc                                           uint32
	visual                                       uint32
	depth                                        byte
	idBase                                       uint32
	idMask                                       uint32
	nextID                                       uint32
	wmDelete, wmProtocols, netWmName, utf8String uint32
}

var (
	uiServerX *Server
	uiMuX     sync.Mutex
	uiConnX   *x11Conn
	uiHitsX   []hitRegion
	uiShownX  bool
	uiWakeX   = make(chan struct{}, 1)
)

func sleepMS(ms int) { time.Sleep(time.Duration(ms) * time.Millisecond) }

func platformUIRefresh() {
	select {
	case uiWakeX <- struct{}{}:
	default:
	}
}

func platformShowUI() bool {
	uiMuX.Lock()
	ok := uiConnX != nil
	srv := uiServerX
	uiShownX = true
	uiMuX.Unlock()
	if ok {
		platformUIRefresh()
		return true
	}
	// Autostart may have run before DISPLAY/XWayland existed (Hyprland
	// login race): retry starting the native window now, in the
	// second-launch environment, instead of falling back to browser.
	if srv != nil {
		return platformStartUI(srv, true)
	}
	return false
}

// displayCandidates: DISPLAY first; on Wayland (Hyprland) with no
// DISPLAY exported to this process, probe XWayland sockets X0..X9.
func displayCandidates() []string {
	seen := map[string]bool{}
	var out []string
	add := func(d string) {
		if d != "" && !seen[d] {
			seen[d] = true
			out = append(out, d)
		}
	}
	add(os.Getenv("DISPLAY"))
	if os.Getenv("WAYLAND_DISPLAY") != "" || os.Getenv("DISPLAY") == "" {
		for i := 0; i < 10; i++ {
			if _, err := os.Stat(fmt.Sprintf("/tmp/.X11-unix/X%d", i)); err == nil {
				add(fmt.Sprintf(":%d", i))
			}
		}
	}
	return out
}

func platformStartUI(s *Server, show bool) bool {
	uiServerX = s
	if len(displayCandidates()) == 0 {
		s.logf("app window: no DISPLAY and no XWayland socket found")
		return false
	}
	uiShownX = show
	ready := make(chan bool, 1)
	go x11Loop(ready)
	select {
	case ok := <-ready:
		return ok
	case <-time.After(3 * time.Second):
		return false
	}
}

func (c *x11Conn) newID() uint32 {
	c.nextID++
	return c.idBase | (c.nextID & c.idMask)
}

func (c *x11Conn) send(data []byte) {
	c.seq++
	_, _ = c.conn.Write(data)
}

func pad4(n int) int { return (4 - n%4) % 4 }

func x11Connect() (*x11Conn, error) {
	var lastErr error
	for _, display := range displayCandidates() {
		// Try matched cookie, then no auth (XWayland often needs
		// none), then every cookie in the file (stale entries).
		auths := xauthCookies(display)
		auths = append(auths, authPair{})
		for _, a := range auths {
			c, err := x11Dial(display, a.name, a.data)
			if err == nil {
				os.Setenv("DISPLAY", display)
				return c, nil
			}
			lastErr = err
		}
	}
	if lastErr == nil {
		lastErr = fmt.Errorf("no X11 display candidate")
	}
	return nil, lastErr
}

type authPair struct {
	name string
	data []byte
}

func x11Dial(display, authName string, authData []byte) (*x11Conn, error) {
	// :0, :0.0, host:0 — unix socket for local, TCP otherwise.
	num := 0
	host := ""
	if i := strings.LastIndex(display, ":"); i >= 0 {
		host = display[:i]
		rest := display[i+1:]
		if j := strings.Index(rest, "."); j >= 0 {
			rest = rest[:j]
		}
		num, _ = strconv.Atoi(rest)
	}
	var conn net.Conn
	var err error
	if host == "" || host == "unix" {
		conn, err = net.Dial("unix", fmt.Sprintf("/tmp/.X11-unix/X%d", num))
	} else {
		conn, err = net.Dial("tcp", net.JoinHostPort(host, strconv.Itoa(6000+num)))
	}
	if err != nil {
		return nil, err
	}
	c := &x11Conn{conn: conn, r: bufio.NewReader(conn)}
	name, data := authName, authData
	req := make([]byte, 12)
	req[0] = 'l' // little-endian
	binary.LittleEndian.PutUint16(req[2:], 11)
	binary.LittleEndian.PutUint16(req[6:], uint16(len(name)))
	binary.LittleEndian.PutUint16(req[8:], uint16(len(data)))
	req = append(req, name...)
	req = append(req, make([]byte, pad4(len(name)))...)
	req = append(req, data...)
	req = append(req, make([]byte, pad4(len(data)))...)
	if _, err := conn.Write(req); err != nil {
		return nil, err
	}
	head := make([]byte, 8)
	if _, err := readFull(c.r, head); err != nil {
		return nil, err
	}
	if head[0] != 1 {
		reason := int(head[1])
		extra := make([]byte, int(binary.LittleEndian.Uint16(head[6:]))*4)
		_, _ = readFull(c.r, extra)
		msg := ""
		if reason <= len(extra) {
			msg = string(extra[:reason])
		}
		return nil, fmt.Errorf("X11 refused: %s", msg)
	}
	body := make([]byte, int(binary.LittleEndian.Uint16(head[6:]))*4)
	if _, err := readFull(c.r, body); err != nil {
		return nil, err
	}
	// Setup: release(4) ridBase(4) ridMask(4) motionBuf(4) vendorLen(2)
	// maxReqLen(2) screens(1) formats(1) imageByteOrder(1) bitmapBitOrder(1)
	// scanlineUnit(1) scanlinePad(1) minKey(1) maxKey(1) pad(4)
	c.idBase = binary.LittleEndian.Uint32(body[4:])
	c.idMask = binary.LittleEndian.Uint32(body[8:])
	vendorLen := int(binary.LittleEndian.Uint16(body[16:]))
	nFormats := int(body[21])
	off := 32 + vendorLen + pad4(vendorLen) + nFormats*8
	// Screen: root(4) colormap(4) white(4) black(4) masks(4) wPx(2) hPx(2)
	// wMm(2) hMm(2) minMaps(2) maxMaps(2) rootVisual(4) backing(1) saveUnders(1)
	// rootDepth(1) nDepths(1)
	c.root = binary.LittleEndian.Uint32(body[off:])
	c.visual = binary.LittleEndian.Uint32(body[off+32:])
	c.depth = body[off+38]
	return c, nil
}

func readFull(r *bufio.Reader, b []byte) (int, error) {
	n := 0
	for n < len(b) {
		m, err := r.Read(b[n:])
		n += m
		if err != nil {
			return n, err
		}
	}
	return n, nil
}

func xauthCookies(display string) []authPair {
	paths := []string{os.Getenv("XAUTHORITY")}
	if rt := os.Getenv("XDG_RUNTIME_DIR"); rt != "" {
		if m, _ := filepath.Glob(filepath.Join(rt, ".mutter-Xwaylandauth.*")); len(m) > 0 {
			paths = append(paths, m...)
		}
		if m, _ := filepath.Glob(filepath.Join(rt, "xauth_*")); len(m) > 0 {
			paths = append(paths, m...)
		}
	}
	home, _ := os.UserHomeDir()
	paths = append(paths, filepath.Join(home, ".Xauthority"))
	// Display number to match, e.g. :0 -> "0".
	num := ""
	if i := strings.LastIndex(display, ":"); i >= 0 {
		num = display[i+1:]
		if j := strings.Index(num, "."); j >= 0 {
			num = num[:j]
		}
	}
	var matched, others []authPair
	for _, path := range paths {
		if path == "" {
			continue
		}
		raw, err := os.ReadFile(path)
		if err != nil {
			continue
		}
		data := raw
		// Entries: family(2) addrLen(2) addr numLen(2) num nameLen(2) name
		// dataLen(2) data — all big-endian.
		for len(data) >= 2 {
			next := func() ([]byte, bool) {
				if len(data) < 2 {
					return nil, false
				}
				n := int(binary.BigEndian.Uint16(data))
				data = data[2:]
				if len(data) < n {
					return nil, false
				}
				b := data[:n]
				data = data[n:]
				return b, true
			}
			if len(data) < 2 {
				break
			}
			data = data[2:]  // family
			_, ok1 := next() // address
			number, ok2 := next()
			name, ok3 := next()
			cookie, ok4 := next()
			if !(ok1 && ok2 && ok3 && ok4) {
				break
			}
			if string(name) == "MIT-MAGIC-COOKIE-1" {
				if string(number) == num {
					matched = append(matched, authPair{string(name), cookie})
				} else {
					others = append(others, authPair{string(name), cookie})
				}
			}
		}
	}
	return append(matched, others...)
}

func (c *x11Conn) internAtom(name string) uint32 {
	req := make([]byte, 8)
	req[0] = 16 // InternAtom
	binary.LittleEndian.PutUint16(req[2:], uint16(2+(len(name)+3)/4))
	binary.LittleEndian.PutUint16(req[4:], uint16(len(name)))
	req = append(req, name...)
	req = append(req, make([]byte, pad4(len(name)))...)
	c.send(req)
	// Reply is 32 bytes; errors/events may interleave — read until reply.
	for {
		head := make([]byte, 32)
		if _, err := readFull(c.r, head); err != nil {
			return 0
		}
		if head[0] == 1 {
			return binary.LittleEndian.Uint32(head[8:])
		}
		if head[0] == 0 {
			return 0
		}
	}
}

func (c *x11Conn) createWindow(w, h int) {
	c.win = c.newID()
	c.gc = c.newID()
	// CreateWindow: depth, wid, parent, x,y,w,h,border,class,visual,
	// valueMask, values(bgPixel, eventMask)
	req := make([]byte, 8+24)
	req[0] = 1
	req[1] = c.depth
	binary.LittleEndian.PutUint16(req[2:], 10)
	binary.LittleEndian.PutUint32(req[4:], c.win)
	binary.LittleEndian.PutUint32(req[8:], c.root)
	binary.LittleEndian.PutUint16(req[16:], uint16(w))
	binary.LittleEndian.PutUint16(req[18:], uint16(h))
	binary.LittleEndian.PutUint16(req[22:], 1) // InputOutput
	binary.LittleEndian.PutUint32(req[24:], c.visual)
	binary.LittleEndian.PutUint32(req[28:], 0x0002|0x0800) // CWBackPixel|CWEventMask
	vals := make([]byte, 8)
	binary.LittleEndian.PutUint32(vals[0:], 0)                            // black bg
	binary.LittleEndian.PutUint32(vals[4:], 0x0001|0x0004|0x8000|0x20000) // KeyPress|ButtonPress|Exposure|StructureNotify
	req = append(req, vals...)
	c.send(req)
	// CreateGC
	gc := make([]byte, 16)
	gc[0] = 55
	binary.LittleEndian.PutUint16(gc[2:], 4)
	binary.LittleEndian.PutUint32(gc[4:], c.gc)
	binary.LittleEndian.PutUint32(gc[8:], c.win)
	c.send(gc)
	c.wmProtocols = c.internAtom("WM_PROTOCOLS")
	c.wmDelete = c.internAtom("WM_DELETE_WINDOW")
	c.netWmName = c.internAtom("_NET_WM_NAME")
	c.utf8String = c.internAtom("UTF8_STRING")
	c.changeProperty(c.netWmName, c.utf8String, []byte("Toho Transfer"))
	c.changeProperty(39, 31, []byte("Toho Transfer")) // WM_NAME, STRING
	// WM_CLASS matches the desktop file (taskbar/dock icon lookup).
	c.changeProperty(67, 31, []byte("toho-transfer\x00Toho Transfer\x00"))
	c.setWindowIconX11()
	// WM_PROTOCOLS = [WM_DELETE_WINDOW]
	proto := make([]byte, 4)
	binary.LittleEndian.PutUint32(proto, c.wmDelete)
	c.changeProperty(c.wmProtocols, 4, proto) // XA_ATOM=4
}

func (c *x11Conn) changeProperty(prop, typ uint32, data []byte) {
	req := make([]byte, 24)
	req[0] = 18 // ChangeProperty
	req[1] = 0  // Replace
	binary.LittleEndian.PutUint16(req[2:], uint16(6+(len(data)+3)/4))
	binary.LittleEndian.PutUint32(req[4:], c.win)
	binary.LittleEndian.PutUint32(req[8:], prop)
	binary.LittleEndian.PutUint32(req[12:], typ)
	req[16] = 8
	if typ == 4 || typ == 6 { // XA_ATOM / XA_CARDINAL: 32-bit data
		req[16] = 32
		binary.LittleEndian.PutUint32(req[20:], uint32(len(data)/4))
	} else {
		binary.LittleEndian.PutUint32(req[20:], uint32(len(data)))
	}
	req = append(req, data...)
	req = append(req, make([]byte, pad4(len(data)))...)
	c.send(req)
}

func (c *x11Conn) mapWindow() {
	req := make([]byte, 8)
	req[0] = 8 // MapWindow
	binary.LittleEndian.PutUint16(req[2:], 2)
	binary.LittleEndian.PutUint32(req[4:], c.win)
	c.send(req)
}

func (c *x11Conn) unmapWindow() {
	req := make([]byte, 8)
	req[0] = 10 // UnmapWindow
	binary.LittleEndian.PutUint16(req[2:], 2)
	binary.LittleEndian.PutUint32(req[4:], c.win)
	c.send(req)
}

// putImage sends the framebuffer in row chunks (max request length).
func (c *x11Conn) putImage(pix []byte, w, h int) {
	// RGBA -> BGRA in place copy per chunk would mutate; convert once.
	bgra := make([]byte, len(pix))
	for i := 0; i+3 < len(pix); i += 4 {
		bgra[i], bgra[i+1], bgra[i+2], bgra[i+3] = pix[i+2], pix[i+1], pix[i], 255
	}
	rowsPer := 200000 / (w * 4)
	if rowsPer < 1 {
		rowsPer = 1
	}
	for y := 0; y < h; y += rowsPer {
		rows := rowsPer
		if y+rows > h {
			rows = h - y
		}
		data := bgra[y*w*4 : (y+rows)*w*4]
		req := make([]byte, 24)
		req[0] = 72 // PutImage
		req[1] = 2  // ZPixmap
		binary.LittleEndian.PutUint16(req[2:], uint16(6+(len(data)+3)/4))
		binary.LittleEndian.PutUint32(req[4:], c.win)
		binary.LittleEndian.PutUint32(req[8:], c.gc)
		binary.LittleEndian.PutUint16(req[12:], uint16(w))
		binary.LittleEndian.PutUint16(req[14:], uint16(rows))
		binary.LittleEndian.PutUint16(req[18:], uint16(y))
		req[20] = 0 // leftPad
		req[21] = c.depth
		req = append(req, data...)
		req = append(req, make([]byte, pad4(len(data)))...)
		c.send(req)
	}
}

func x11Loop(ready chan bool) {
	c, err := x11Connect()
	if err != nil {
		ready <- false
		return
	}
	w, h := 1120, 720
	c.createWindow(w, h)
	uiMuX.Lock()
	uiConnX = c
	shown := uiShownX
	uiMuX.Unlock()
	if shown {
		c.mapWindow()
	}
	ready <- true

	events := make(chan []byte, 16)
	go func() {
		for {
			ev := make([]byte, 32)
			if _, err := readFull(c.r, ev); err != nil {
				close(events)
				return
			}
			events <- ev
		}
	}()
	draw := func() {
		img, hits := renderFrame(uiServerX.uiSnapshot(), w, h, 1)
		uiMuX.Lock()
		uiHitsX = hits
		uiMuX.Unlock()
		c.putImage(img.Pix, w, h)
	}
	if shown {
		draw()
	}
	tick := time.NewTicker(time.Second)
	defer tick.Stop()
	for {
		select {
		case <-tick.C:
			uiMuX.Lock()
			shown = uiShownX
			uiMuX.Unlock()
			if shown {
				draw()
			}
		case <-uiWakeX:
			uiMuX.Lock()
			shown = uiShownX
			uiMuX.Unlock()
			if shown {
				c.mapWindow()
				draw()
			}
		case ev, ok := <-events:
			if !ok {
				return
			}
			switch ev[0] & 0x7f {
			case 12: // Expose
				draw()
			case 22: // ConfigureNotify
				nw := int(binary.LittleEndian.Uint16(ev[20:]))
				nh := int(binary.LittleEndian.Uint16(ev[22:]))
				if nw > 0 && nh > 0 && (nw != w || nh != h) {
					w, h = nw, nh
					draw()
				}
			case 4: // ButtonPress
				x := int(int16(binary.LittleEndian.Uint16(ev[24:])))
				y := int(int16(binary.LittleEndian.Uint16(ev[26:])))
				uiMuX.Lock()
				hits := append([]hitRegion(nil), uiHitsX...)
				uiMuX.Unlock()
				for _, hit := range hits {
					if x >= hit.x && x < hit.x+hit.w && y >= hit.y && y < hit.y+hit.h {
						go uiServerX.uiAction(hit.id)
						break
					}
				}
			case 33: // ClientMessage
				typ := binary.LittleEndian.Uint32(ev[8:])
				data := binary.LittleEndian.Uint32(ev[12:])
				if typ == c.wmProtocols && data == c.wmDelete {
					// Hide, keep running quietly.
					uiMuX.Lock()
					uiShownX = false
					uiMuX.Unlock()
					c.unmapWindow()
				}
			}
		}
	}
}

func platformCopyText(s string) error {
	for _, cmd := range [][]string{
		{"wl-copy"}, {"xclip", "-selection", "clipboard"}, {"xsel", "--clipboard", "--input"},
	} {
		path, err := exec.LookPath(cmd[0])
		if err != nil {
			continue
		}
		c := exec.Command(path, cmd[1:]...)
		c.Stdin = strings.NewReader(s)
		if err := c.Start(); err == nil {
			go func() { _ = c.Wait() }()
			return nil
		}
	}
	return fmt.Errorf("no clipboard tool")
}

// setWindowIconX11 sets _NET_WM_ICON (64x64 ARGB) from the embedded
// logo so taskbar/dock/Alt-Tab show the Toho mark, not a blank.
func (c *x11Conn) setWindowIconX11() {
	const size = 64
	img, _, err := decodeIconPNG()
	if err != nil {
		return
	}
	b := img.Bounds()
	data := make([]byte, 8+size*size*4)
	binary.LittleEndian.PutUint32(data[0:], size)
	binary.LittleEndian.PutUint32(data[4:], size)
	for y := 0; y < size; y++ {
		sy := b.Min.Y + y*b.Dy()/size
		for x := 0; x < size; x++ {
			sx := b.Min.X + x*b.Dx()/size
			r, g, bl, a := img.At(sx, sy).RGBA()
			i := 8 + (y*size+x)*4
			data[i], data[i+1], data[i+2], data[i+3] =
				byte(bl>>8), byte(g>>8), byte(r>>8), byte(a>>8)
		}
	}
	atom := c.internAtom("_NET_WM_ICON")
	if atom != 0 {
		c.changeProperty(atom, 6, data) // XA_CARDINAL
	}
}
