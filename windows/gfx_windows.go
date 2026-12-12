//go:build windows

package main

import (
	"math"
	"syscall"
	"unsafe"
)

var (
	gdiplus = syscall.NewLazyDLL("gdiplus.dll")
	dwmapi  = syscall.NewLazyDLL("dwmapi.dll")

	procGdiplusStartup        = gdiplus.NewProc("GdiplusStartup")
	procGdiplusShutdown       = gdiplus.NewProc("GdiplusShutdown")
	procGdipCreateFromHDC     = gdiplus.NewProc("GdipCreateFromHDC")
	procGdipDeleteGraphics    = gdiplus.NewProc("GdipDeleteGraphics")
	procGdipSetSmoothingMode  = gdiplus.NewProc("GdipSetSmoothingMode")
	procGdipCreateSolidFill   = gdiplus.NewProc("GdipCreateSolidFill")
	procGdipCreateLineBrushI  = gdiplus.NewProc("GdipCreateLineBrushFromRectI")
	procGdipDeleteBrush       = gdiplus.NewProc("GdipDeleteBrush")
	procGdipCreatePath        = gdiplus.NewProc("GdipCreatePath")
	procGdipDeletePath        = gdiplus.NewProc("GdipDeletePath")
	procGdipAddPathLineI      = gdiplus.NewProc("GdipAddPathLineI")
	procGdipAddPathBezierI    = gdiplus.NewProc("GdipAddPathBezierI")
	procGdipClosePathFigure   = gdiplus.NewProc("GdipClosePathFigure")
	procGdipFillPath          = gdiplus.NewProc("GdipFillPath")
	procGdipFillRectangleI    = gdiplus.NewProc("GdipFillRectangleI")
	procGdipFillEllipseI      = gdiplus.NewProc("GdipFillEllipseI")

	procDwmSetWindowAttribute = dwmapi.NewProc("DwmSetWindowAttribute")

	procCreateCompatibleDC     = gdi32.NewProc("CreateCompatibleDC")
	procCreateCompatibleBitmap = gdi32.NewProc("CreateCompatibleBitmap")
	procBitBlt                 = gdi32.NewProc("BitBlt")
	procDeleteDC               = gdi32.NewProc("DeleteDC")
	procTrackMouseEvent        = user32.NewProc("TrackMouseEvent")
)

const (
	gpSmoothingAntiAlias = 4
	gpLinearHoriz        = 0
	gpLinearVert         = 1
	gpLinearDiag         = 2
	gpWrapTileFlipXY     = 3
	srcCopy              = 0x00CC0020
	tmeLeave             = 0x00000002
	idcHand              = 32649
	wmMouseMove          = 0x0200
	wmLButtonDown        = 0x0201
	wmMouseLeave         = 0x02A3
	wmEraseBkgnd         = 0x0014
	wmSetCursor          = 0x0020
	htClient             = 1
)

type gdiplusStartupInput struct {
	GdiplusVersion           uint32
	_                        uint32 // 8-byte alignment on amd64
	DebugEventCallback       uintptr
	SuppressBackgroundThread int32
	SuppressExternalCodecs   int32
}

type gpRectI struct {
	X, Y, W, H int32
}

type trackMouseEventStruct struct {
	cbSize      uint32
	dwFlags     uint32
	hwndTrack   uintptr
	dwHoverTime uint32
}

var gdiplusToken uintptr

func initGdiplus() bool {
	in := gdiplusStartupInput{GdiplusVersion: 1}
	r, _, _ := procGdiplusStartup.Call(
		uintptr(unsafe.Pointer(&gdiplusToken)),
		uintptr(unsafe.Pointer(&in)),
		0,
	)
	return r == 0
}

func shutdownGdiplus() {
	if gdiplusToken != 0 {
		procGdiplusShutdown.Call(gdiplusToken)
		gdiplusToken = 0
	}
}

// argb packs alpha, red, green, blue (0-255) into GDI+ ARGB uint32.
func argb(a, r, g, b uint8) uint32 {
	return (uint32(a) << 24) | (uint32(r) << 16) | (uint32(g) << 8) | uint32(b)
}

func lerpU8(a, b uint8, t float64) uint8 {
	if t <= 0 {
		return a
	}
	if t >= 1 {
		return b
	}
	return uint8(math.Round(float64(a) + (float64(b)-float64(a))*t))
}

func lerpARGB(c1, c2 uint32, t float64) uint32 {
	a := lerpU8(uint8(c1>>24), uint8(c2>>24), t)
	r := lerpU8(uint8(c1>>16), uint8(c2>>16), t)
	g := lerpU8(uint8(c1>>8), uint8(c2>>8), t)
	b := lerpU8(uint8(c1), uint8(c2), t)
	return argb(a, r, g, b)
}

func enableWin11Corners(hwnd uintptr) {
	// DWMWA_WINDOW_CORNER_PREFERENCE = 33, DWMWCP_ROUND = 2
	pref := uint32(2)
	procDwmSetWindowAttribute.Call(hwnd, 33, uintptr(unsafe.Pointer(&pref)), 4)
	// DWMWA_CAPTION_COLOR = 35 -> pure white titlebar (#FFFFFF) for seamless modern look
	capCol := uint32(0x00FFFFFF)
	procDwmSetWindowAttribute.Call(hwnd, 35, uintptr(unsafe.Pointer(&capCol)), 4)
}

// newRoundRectPath builds a smooth antialiased rounded-rectangle GraphicsPath using integer-only
// cubic Beziers (kappa = 0.55228475), completely avoiding float32 Win64 ABI issues.
func newRoundRectPath(x, y, w, h, r int32) uintptr {
	if w <= 0 || h <= 0 {
		return 0
	}
	if r < 0 {
		r = 0
	}
	if r*2 > w {
		r = w / 2
	}
	if r*2 > h {
		r = h / 2
	}
	var path uintptr
	procGdipCreatePath.Call(0, uintptr(unsafe.Pointer(&path)))
	if path == 0 {
		return 0
	}
	if r == 0 {
		procGdipAddPathLineI.Call(path, uintptr(x), uintptr(y), uintptr(x+w), uintptr(y))
		procGdipAddPathLineI.Call(path, uintptr(x+w), uintptr(y), uintptr(x+w), uintptr(y+h))
		procGdipAddPathLineI.Call(path, uintptr(x+w), uintptr(y+h), uintptr(x), uintptr(y+h))
		procGdipClosePathFigure.Call(path)
		return path
	}
	k := int32(math.Round(float64(r) * 0.55228475))
	x1, y1 := x, y
	x2, y2 := x+w, y+h

	// Top-right corner
	procGdipAddPathLineI.Call(path, uintptr(x1+r), uintptr(y1), uintptr(x2-r), uintptr(y1))
	procGdipAddPathBezierI.Call(path,
		uintptr(x2-r), uintptr(y1),
		uintptr(x2-r+k), uintptr(y1),
		uintptr(x2), uintptr(y1+r-k),
		uintptr(x2), uintptr(y1+r))
	// Right edge + bottom-right corner
	procGdipAddPathLineI.Call(path, uintptr(x2), uintptr(y1+r), uintptr(x2), uintptr(y2-r))
	procGdipAddPathBezierI.Call(path,
		uintptr(x2), uintptr(y2-r),
		uintptr(x2), uintptr(y2-r+k),
		uintptr(x2-r+k), uintptr(y2),
		uintptr(x2-r), uintptr(y2))
	// Bottom edge + bottom-left corner
	procGdipAddPathLineI.Call(path, uintptr(x2-r), uintptr(y2), uintptr(x1+r), uintptr(y2))
	procGdipAddPathBezierI.Call(path,
		uintptr(x1+r), uintptr(y2),
		uintptr(x1+r-k), uintptr(y2),
		uintptr(x1), uintptr(y2-r+k),
		uintptr(x1), uintptr(y2-r))
	// Left edge + top-left corner
	procGdipAddPathLineI.Call(path, uintptr(x1), uintptr(y2-r), uintptr(x1), uintptr(y1+r))
	procGdipAddPathBezierI.Call(path,
		uintptr(x1), uintptr(y1+r),
		uintptr(x1), uintptr(y1+r-k),
		uintptr(x1+r-k), uintptr(y1),
		uintptr(x1+r), uintptr(y1))
	procGdipClosePathFigure.Call(path)
	return path
}

func gpFillRoundRect(g uintptr, x, y, w, h, r int32, color uint32) {
	path := newRoundRectPath(x, y, w, h, r)
	if path == 0 {
		return
	}
	defer procGdipDeletePath.Call(path)
	var br uintptr
	procGdipCreateSolidFill.Call(uintptr(color), uintptr(unsafe.Pointer(&br)))
	if br == 0 {
		return
	}
	defer procGdipDeleteBrush.Call(br)
	procGdipFillPath.Call(g, br, path)
}

func gpFillRoundRectGrad(g uintptr, x, y, w, h, r int32, c1, c2 uint32, mode int32) {
	path := newRoundRectPath(x, y, w, h, r)
	if path == 0 {
		return
	}
	defer procGdipDeletePath.Call(path)
	gr := gpRectI{X: x, Y: y, W: w, H: h}
	if gr.W < 1 {
		gr.W = 1
	}
	if gr.H < 1 {
		gr.H = 1
	}
	var br uintptr
	procGdipCreateLineBrushI.Call(
		uintptr(unsafe.Pointer(&gr)),
		uintptr(c1), uintptr(c2),
		uintptr(mode), gpWrapTileFlipXY,
		uintptr(unsafe.Pointer(&br)),
	)
	if br == 0 {
		return
	}
	defer procGdipDeleteBrush.Call(br)
	procGdipFillPath.Call(g, br, path)
}

// gpDrawRoundBorderBox draws a crisp antialiased rounded box with exact border width using concentric paths.
func gpDrawRoundBorderBox(g uintptr, rc rect, r int32, fillCol, borderCol uint32, bw int32) {
	x, y := rc.left, rc.top
	w, h := rc.right-rc.left, rc.bottom-rc.top
	if w <= 0 || h <= 0 {
		return
	}
	if bw > 0 && (borderCol>>24) > 0 {
		gpFillRoundRect(g, x, y, w, h, r, borderCol)
		ir := r - bw
		if ir < 0 {
			ir = 0
		}
		gpFillRoundRect(g, x+bw, y+bw, w-bw*2, h-bw*2, ir, fillCol)
	} else {
		gpFillRoundRect(g, x, y, w, h, r, fillCol)
	}
}

// gpDrawSoftShadow draws a realistic multi-layer ambient drop shadow beneath a rounded rectangle.
func gpDrawSoftShadow(g uintptr, rc rect, r int32, spread int32, yOff int32, baseAlpha uint8) {
	x, y := rc.left, rc.top
	w, h := rc.right-rc.left, rc.bottom-rc.top
	if w <= 0 || h <= 0 || spread <= 0 {
		return
	}
	layers := 4
	for i := layers; i >= 1; i-- {
		ex := (spread * int32(i)) / int32(layers)
		yo := (yOff * int32(i)) / int32(layers)
		a := uint8(int(baseAlpha) * (layers + 1 - i) / (layers * 2))
		if a < 2 {
			a = 2
		}
		gpFillRoundRect(g, x-ex, y-ex/2+yo, w+ex*2, h+ex+yo/2, r+ex, argb(a, 15, 23, 42))
	}
}

// gpDrawGlow draws a colored ambient light glow halo (e.g., blue focus ring or primary button glow).
func gpDrawGlow(g uintptr, rc rect, r int32, spread int32, red, green, blue, maxAlpha uint8) {
	x, y := rc.left, rc.top
	w, h := rc.right-rc.left, rc.bottom-rc.top
	if w <= 0 || h <= 0 || spread <= 0 || maxAlpha == 0 {
		return
	}
	layers := 3
	for i := layers; i >= 1; i-- {
		ex := (spread * int32(i)) / int32(layers)
		a := uint8(int(maxAlpha) * (layers + 1 - i) / (layers * 2))
		if a < 2 {
			continue
		}
		gpFillRoundRect(g, x-ex, y-ex, w+ex*2, h+ex*2, r+ex, argb(a, red, green, blue))
	}
}

func gpFillCircle(g uintptr, cx, cy, rad int32, color uint32) {
	var br uintptr
	procGdipCreateSolidFill.Call(uintptr(color), uintptr(unsafe.Pointer(&br)))
	if br == 0 {
		return
	}
	defer procGdipDeleteBrush.Call(br)
	procGdipFillEllipseI.Call(g, br, uintptr(cx-rad), uintptr(cy-rad), uintptr(rad*2), uintptr(rad*2))
}

func gpFillRectI(g uintptr, x, y, w, h int32, color uint32) {
	if w <= 0 || h <= 0 {
		return
	}
	var br uintptr
	procGdipCreateSolidFill.Call(uintptr(color), uintptr(unsafe.Pointer(&br)))
	if br == 0 {
		return
	}
	defer procGdipDeleteBrush.Call(br)
	procGdipFillRectangleI.Call(g, br, uintptr(x), uintptr(y), uintptr(w), uintptr(h))
}
