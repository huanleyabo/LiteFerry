//go:build windows

package main

import (
	"fmt"
	"math"
	"time"
	"unsafe"
)

const timerAnimID = 2

type canvasBtn struct {
	id       uint32
	text     string
	style    btnStyle
	tab      int // -1 for header tabs, 0/1/2 for tab-specific buttons
	rc       rect
	disabled bool
	hoverT   float64
	pressT   float64
}

func ptInRect(rc rect, x, y int32) bool {
	return x >= rc.left && x < rc.right && y >= rc.top && y < rc.bottom
}

func (a *nativeApp) ensureAnimRunning() {
	if !a.animActive && a.hwnd != 0 {
		a.animActive = true
		a.lastAnimTime = time.Now()
		procSetTimer.Call(a.hwnd, timerAnimID, 16, 0)
	}
}

func (a *nativeApp) stopAnimIfIdle() {
	if a.animActive && a.hwnd != 0 {
		a.animActive = false
		procKillTimer.Call(a.hwnd, timerAnimID)
	}
}

func (a *nativeApp) registerCanvasBtn(id uint32, text string, st btnStyle, tab int) {
	for i := range a.cBtns {
		if a.cBtns[i].id == id {
			a.cBtns[i].text = text
			a.cBtns[i].style = st
			a.cBtns[i].tab = tab
			return
		}
	}
	a.cBtns = append(a.cBtns, canvasBtn{id: id, text: text, style: st, tab: tab})
}

func (a *nativeApp) setCanvasBtnRect(id uint32, x, y, w, h int32) {
	for i := range a.cBtns {
		if a.cBtns[i].id == id {
			a.cBtns[i].rc = rect{left: x, top: y, right: x + w, bottom: y + h}
			return
		}
	}
}

func (a *nativeApp) setCanvasBtnText(id uint32, text string) {
	for i := range a.cBtns {
		if a.cBtns[i].id == id {
			a.cBtns[i].text = text
			return
		}
	}
}

func (a *nativeApp) setCanvasBtnDisabled(id uint32, dis bool) {
	for i := range a.cBtns {
		if a.cBtns[i].id == id {
			a.cBtns[i].disabled = dis
			return
		}
	}
}

func (a *nativeApp) invalidateStaticLayer() {
	a.staticDirty = true
}

func (a *nativeApp) freeRenderBuffers() {
	for _, h := range []uintptr{a.backBmp, a.staticBmp, a.tabPillBmp} {
		if h != 0 {
			procDeleteObject.Call(h)
		}
	}
	for _, dc := range []uintptr{a.backDC, a.staticDC, a.tabPillDC} {
		if dc != 0 {
			procDeleteDC.Call(dc)
		}
	}
	a.backBmp, a.staticBmp, a.tabPillBmp = 0, 0, 0
	a.backDC, a.staticDC, a.tabPillDC = 0, 0, 0
	a.bufW, a.bufH = 0, 0
}

func (a *nativeApp) ensureRenderBuffers(screenHDC uintptr, W, H int32) bool {
	if a.backDC != 0 && a.staticDC != 0 && a.bufW == W && a.bufH == H {
		return true
	}
	a.freeRenderBuffers()
	bdc, _, _ := procCreateCompatibleDC.Call(screenHDC)
	bbmp, _, _ := procCreateCompatibleBitmap.Call(screenHDC, uintptr(W), uintptr(H))
	sdc, _, _ := procCreateCompatibleDC.Call(screenHDC)
	sbmp, _, _ := procCreateCompatibleBitmap.Call(screenHDC, uintptr(W), uintptr(H))
	if bdc == 0 || bbmp == 0 || sdc == 0 || sbmp == 0 {
		a.freeRenderBuffers()
		return false
	}
	procSelectObject.Call(bdc, bbmp)
	procSelectObject.Call(sdc, sbmp)
	a.backDC = bdc
	a.backBmp = bbmp
	a.staticDC = sdc
	a.staticBmp = sbmp
	a.bufW = W
	a.bufH = H
	a.staticDirty = true

	// Pre-render the antialiased white sliding tab pill strictly inside tabBarRect (zero border notch!)
	pw := a.s(106)
	ph := a.s(30)
	pdc, _, _ := procCreateCompatibleDC.Call(screenHDC)
	pbmp, _, _ := procCreateCompatibleBitmap.Call(screenHDC, uintptr(pw), uintptr(ph))
	if pdc != 0 && pbmp != 0 {
		procSelectObject.Call(pdc, pbmp)
		var g uintptr
		procGdipCreateFromHDC.Call(pdc, uintptr(unsafe.Pointer(&g)))
		if g != 0 {
			procGdipSetSmoothingMode.Call(g, gpSmoothingAntiAlias)
			gpFillRoundRect(g, 0, 0, pw, ph, 0, argb(255, 238, 241, 246))
			gpFillRoundRect(g, 0, 1, pw, ph-1, a.s(8), argb(20, 15, 23, 42))
			gpDrawRoundBorderBox(g, rect{0, 0, pw, ph - 1}, a.s(8), argb(255, 255, 255, 255), argb(210, 222, 228, 238), 1)
			procGdipDeleteGraphics.Call(g)
		}
		a.tabPillDC = pdc
		a.tabPillBmp = pbmp
		a.tabPillW = pw
		a.tabPillH = ph
	}
	return true
}

func (a *nativeApp) hitCanvasBtn(x, y int32) int {
	for i := range a.cBtns {
		b := &a.cBtns[i]
		if b.tab != -1 && b.tab != a.activeTab {
			continue
		}
		if !b.disabled && ptInRect(b.rc, x, y) {
			return i
		}
	}
	return -1
}

func (a *nativeApp) invalidateBtnRect(idx int) {
	if idx < 0 || idx >= len(a.cBtns) {
		return
	}
	r := a.cBtns[idx].rc
	pad := a.s(6)
	r.left -= pad
	r.top -= pad
	r.right += pad
	r.bottom += pad
	procInvalidateRect.Call(a.hwnd, uintptr(unsafe.Pointer(&r)), 0)
}

func (a *nativeApp) onCanvasMouseMove(x, y int32) {
	if !a.trackingMouse {
		tme := trackMouseEventStruct{
			cbSize:    uint32(unsafe.Sizeof(trackMouseEventStruct{})),
			dwFlags:   tmeLeave,
			hwndTrack: a.hwnd,
		}
		procTrackMouseEvent.Call(uintptr(unsafe.Pointer(&tme)))
		a.trackingMouse = true
	}
	idx := a.hitCanvasBtn(x, y)
	if idx != a.hoverBtnIdx {
		old := a.hoverBtnIdx
		a.hoverBtnIdx = idx
		a.invalidateBtnRect(old)
		a.invalidateBtnRect(idx)
		a.ensureAnimRunning()
	}
}

func (a *nativeApp) onCanvasMouseLeave() {
	a.trackingMouse = false
	if a.hoverBtnIdx != -1 || a.pressBtnIdx != -1 {
		oldH, oldP := a.hoverBtnIdx, a.pressBtnIdx
		a.hoverBtnIdx = -1
		a.pressBtnIdx = -1
		a.invalidateBtnRect(oldH)
		a.invalidateBtnRect(oldP)
		a.ensureAnimRunning()
	}
}

func (a *nativeApp) onCanvasLButtonDown(x, y int32) {
	idx := a.hitCanvasBtn(x, y)
	oldP := a.pressBtnIdx
	a.pressBtnIdx = idx
	a.invalidateBtnRect(oldP)
	a.invalidateBtnRect(idx)
	if idx >= 0 || oldP >= 0 {
		a.ensureAnimRunning()
	}
}

func (a *nativeApp) onCanvasLButtonUp(x, y int32) {
	pressed := a.pressBtnIdx
	a.pressBtnIdx = -1
	idx := a.hitCanvasBtn(x, y)
	a.invalidateBtnRect(pressed)
	a.invalidateBtnRect(idx)
	if pressed >= 0 || idx >= 0 {
		a.ensureAnimRunning()
	}
	if pressed >= 0 && pressed == idx && idx < len(a.cBtns) {
		id := a.cBtns[idx].id
		procPostMessageW.Call(a.hwnd, wmCommand, uintptr(id), 0)
	}
}

// animTick runs ONLY while an animation is actively moving, then kills the timer automatically (0% idle CPU!).
func (a *nativeApp) animTick() {
	now := time.Now()
	dt := 0.016
	if !a.lastAnimTime.IsZero() {
		dt = now.Sub(a.lastAnimTime).Seconds()
		if dt < 0.004 {
			dt = 0.004
		} else if dt > 0.06 {
			dt = 0.06
		}
	}
	a.lastAnimTime = now

	// Snappy, low-spec friendly exponential ease (~120ms finish)
	kTab := 1.0 - math.Exp(-24.0*dt)
	kHover := 1.0 - math.Exp(-28.0*dt)
	kPress := 1.0 - math.Exp(-36.0*dt)
	stillMoving := false

	// 1. Sliding segmented tab pill (pure BitBlt!)
	targetTab := float64(a.activeTab)
	if math.Abs(a.tabPillPos-targetTab) > 0.004 {
		a.tabPillPos += (targetTab - a.tabPillPos) * kTab
		stillMoving = true
		r := a.tabBarRect
		procInvalidateRect.Call(a.hwnd, uintptr(unsafe.Pointer(&r)), 0)
	} else if a.tabPillPos != targetTab {
		a.tabPillPos = targetTab
		r := a.tabBarRect
		procInvalidateRect.Call(a.hwnd, uintptr(unsafe.Pointer(&r)), 0)
	}

	// 2. Smooth hover & press interpolation (only repaint animating button rects!)
	for i := range a.cBtns {
		b := &a.cBtns[i]
		if b.tab != -1 && b.tab != a.activeTab {
			b.hoverT = 0
			b.pressT = 0
			continue
		}
		th := 0.0
		if i == a.hoverBtnIdx && !b.disabled {
			th = 1.0
		}
		tp := 0.0
		if i == a.pressBtnIdx && !b.disabled {
			tp = 1.0
		}
		changed := false
		if math.Abs(b.hoverT-th) > 0.015 {
			b.hoverT += (th - b.hoverT) * kHover
			changed = true
			stillMoving = true
		} else if b.hoverT != th {
			b.hoverT = th
			changed = true
		}
		if math.Abs(b.pressT-tp) > 0.015 {
			b.pressT += (tp - b.pressT) * kPress
			changed = true
			stillMoving = true
		} else if b.pressT != tp {
			b.pressT = tp
			changed = true
		}
		if changed {
			a.invalidateBtnRect(i)
		}
	}

	// 3. Smooth focus ring on rounded input boxes
	focused, _, _ := procGetFocus.Call()
	for i := range a.inputShells {
		sh := &a.inputShells[i]
		tf := 0.0
		if focused != 0 && focused == sh.hwnd {
			tf = 1.0
		}
		changed := false
		if math.Abs(sh.focusT-tf) > 0.015 {
			sh.focusT += (tf - sh.focusT) * kHover
			changed = true
			stillMoving = true
		} else if sh.focusT != tf {
			sh.focusT = tf
			changed = true
		}
		if changed {
			r := sh.rc
			pad := a.s(5)
			r.left -= pad
			r.top -= pad
			r.right += pad
			r.bottom += pad
			procInvalidateRect.Call(a.hwnd, uintptr(unsafe.Pointer(&r)), 0)
		}
	}

	if !stillMoving {
		a.stopAnimIfIdle()
	}
}

func (a *nativeApp) drawTextGDI(hdc uintptr, text string, rc rect, font uintptr, colBGR uint32, flags uint32) {
	oldF, _, _ := procSelectObject.Call(hdc, font)
	procSetBkMode.Call(hdc, transparentBk)
	procSetTextColor.Call(hdc, uintptr(colBGR))
	u16 := utf16Ptr(text)
	procDrawTextW.Call(hdc, uintptr(unsafe.Pointer(u16)), ^uintptr(0), uintptr(unsafe.Pointer(&rc)), uintptr(flags))
	procSelectObject.Call(hdc, oldF)
}

// rebuildStaticLayer renders all static background, cards, shadows, status pill, QR code, and default input shells ONCE.
func (a *nativeApp) rebuildStaticLayer(W, H int32) {
	dc := a.staticDC
	var g uintptr
	procGdipCreateFromHDC.Call(dc, uintptr(unsafe.Pointer(&g)))
	if g != 0 {
		procGdipSetSmoothingMode.Call(g, gpSmoothingAntiAlias)
	}

	// 1. Soft-slate canvas gradient
	if g != 0 {
		gpFillRoundRectGrad(g, 0, 0, W, H, 0, argb(255, 241, 245, 251), argb(255, 246, 247, 250), gpLinearVert)
	} else {
		cli := rect{0, 0, W, H}
		procFillRect.Call(dc, uintptr(unsafe.Pointer(&cli)), a.brCanvas)
	}

	// 2. Elevated white header bar + custom vector LiteFerry logo badge + crisp status pill
	hdrH := a.headerRect.bottom
	if g != 0 {
		gpFillRoundRect(g, 0, 0, W, hdrH, 0, argb(255, 255, 255, 255))
		gpFillRoundRect(g, 0, hdrH-1, W, 1, 0, argb(255, 226, 232, 240))
		gpFillRoundRect(g, 0, hdrH, W, a.s(3), 0, argb(10, 15, 23, 42))

		bx, by, bs := a.s(22), a.s(14), a.s(32)
		bRc := rect{left: bx, top: by, right: bx + bs, bottom: by + bs}
		gpDrawGlow(g, bRc, a.s(9), a.s(4), 37, 99, 235, 36)
		gpFillRoundRectGrad(g, bx, by, bs, bs, a.s(9), argb(255, 59, 130, 246), argb(255, 29, 78, 216), gpLinearDiag)
		gpFillRoundRect(g, bx+a.s(7), by+a.s(11), a.s(18), a.s(4), a.s(2), argb(245, 255, 255, 255))
		gpFillRoundRect(g, bx+a.s(10), by+a.s(17), a.s(12), a.s(4), a.s(2), argb(210, 219, 234, 254))
	}
	a.drawTextGDI(dc, "轻渡 LiteFerry", rect{left: a.s(64), top: a.s(12), right: a.s(205), bottom: a.s(48)}, a.fontBrand, colTextMain, dtVCenter|dtSingleLine|dtNoPrefix)

	// Static luminous emerald status pill (rebuilt only when online count or share status changes -> 0% idle CPU!)
	pillRc := rect{left: a.s(206), top: a.s(17), right: a.s(364), bottom: a.s(43)}
	online := 0
	running := false
	if a.srv != nil {
		online = a.srv.GetOnlineCount()
		running = a.srv.sharingEnabled.Load()
	}
	if g != 0 {
		if running {
			gpDrawRoundBorderBox(g, pillRc, a.s(13), argb(255, 236, 253, 245), argb(255, 167, 243, 208), 1)
			cx, cy := pillRc.left+a.s(15), (pillRc.top+pillRc.bottom)/2
			gpFillCircle(g, cx, cy, a.s(7), argb(46, 16, 185, 129))
			gpFillCircle(g, cx, cy, a.s(4), argb(255, 16, 185, 129))
		} else {
			gpDrawRoundBorderBox(g, pillRc, a.s(13), argb(255, 244, 244, 245), argb(255, 228, 228, 231), 1)
			cx, cy := pillRc.left+a.s(15), (pillRc.top+pillRc.bottom)/2
			gpFillCircle(g, cx, cy, a.s(4), argb(255, 161, 161, 170))
		}
	}
	statusTxt := "共享已暂停"
	statusCol := uint32(colTextMuted)
	if running {
		statusTxt = fmt.Sprintf("运行中 · %d 人在线", online)
		statusCol = colGreenTxt
	}
	a.drawTextGDI(dc, statusTxt, rect{left: pillRc.left + a.s(26), top: pillRc.top, right: pillRc.right - a.s(8), bottom: pillRc.bottom}, a.fontSm, statusCol, dtVCenter|dtSingleLine|dtNoPrefix)

	// 2b. Segmented tab track background
	if g != 0 && a.tabBarRect.right > a.tabBarRect.left {
		gpDrawRoundBorderBox(g, a.tabBarRect, a.s(12), argb(255, 238, 241, 246), argb(255, 226, 232, 240), 1)
	}

	// 3. Floating white rounded cards with soft ambient drop shadows
	if g != 0 {
		if a.card1Rect.right > a.card1Rect.left {
			gpDrawSoftShadow(g, a.card1Rect, a.s(16), a.s(8), a.s(3), 20)
			gpDrawRoundBorderBox(g, a.card1Rect, a.s(16), argb(255, 255, 255, 255), argb(255, 229, 233, 240), 1)
		}
		if a.card2Rect.right > a.card2Rect.left {
			gpDrawSoftShadow(g, a.card2Rect, a.s(16), a.s(8), a.s(3), 20)
			gpDrawRoundBorderBox(g, a.card2Rect, a.s(16), argb(255, 255, 255, 255), argb(255, 229, 233, 240), 1)
		}
		for _, sh := range a.inputShells {
			fillCol := argb(255, 255, 255, 255)
			if sh.readOnly {
				fillCol = argb(255, 248, 250, 252)
			}
			gpDrawRoundBorderBox(g, sh.rc, a.s(10), fillCol, argb(255, 212, 216, 225), 1)
		}
		for _, lr := range a.listShells {
			gpDrawRoundBorderBox(g, lr, a.s(10), argb(255, 255, 255, 255), argb(255, 226, 232, 240), 1)
		}
	}

	// 3b. Subtle About & Usage Notes footer card on Settings tab (cached on staticDC -> 0% idle CPU)
	if a.activeTab == 2 && a.card2Rect.right > a.card2Rect.left && a.card2Rect.bottom > a.card2Rect.top+a.s(70) {
		c2 := a.card2Rect
		ax := c2.left + a.s(26)
		aw := (c2.right - c2.left) - a.s(52)
		ay := c2.top + a.s(16)
		a.drawTextGDI(dc, "关于轻渡 · LiteFerry v3.0.4", rect{ax, ay, ax + a.s(240), ay + a.s(22)}, a.fontBold, colTextMain, dtVCenter|dtSingleLine|dtNoPrefix)
		if g != 0 {
			tagW := a.s(158)
			tagRc := rect{c2.right - a.s(26) - tagW, ay, c2.right - a.s(26), ay + a.s(22)}
			gpDrawRoundBorderBox(g, tagRc, a.s(11), argb(255, 239, 246, 255), argb(255, 191, 219, 254), 1)
			a.drawTextGDI(dc, "局域网本地直传 · 零云端", tagRc, a.fontBadge, colPrimary, dtCenter|dtVCenter|dtSingleLine|dtNoPrefix)
		}
		if g != 0 {
			gpFillRectI(g, ax, ay+a.s(29), aw, 1, argb(255, 241, 245, 249))
		}
		ly := ay + a.s(36)
		lineH := a.s(24)
		a.drawTextGDI(dc, "• 隐私安全：文件与便签仅在本地局域网 / 热点内直连传输，不经云端；默认关闭网页端删除。", rect{ax, ly, ax + aw, ly + lineH}, a.fontSm, colTextMuted, dtVCenter|dtSingleLine|dtNoPrefix|dtEndEllipsis)
		ly += lineH
		a.drawTextGDI(dc, "• 快捷操作：文件页支持拖入、左键框选、Shift 连选、Ctrl 多选、右键定位及 Ctrl+A / F5 / Delete。", rect{ax, ly, ax + aw, ly + lineH}, a.fontSm, colTextMuted, dtVCenter|dtSingleLine|dtNoPrefix|dtEndEllipsis)
		ly += lineH
		a.drawTextGDI(dc, "• 数据持久：共享文件保存在本地目录，重启或覆盖升级不会自动清空已有文件与便签。", rect{ax, ly, ax + aw, ly + lineH}, a.fontSm, colTextMuted, dtVCenter|dtSingleLine|dtNoPrefix|dtEndEllipsis)
	}

	// 4. Crisp QR Code with soft shadow & blue corner viewfinder accents (Tab 0)
	if a.activeTab == 0 && len(a.qrMatrix) > 0 && g != 0 {
		gpDrawSoftShadow(g, a.qrBoxRect, a.s(14), a.s(6), a.s(2), 16)
		gpDrawRoundBorderBox(g, a.qrBoxRect, a.s(14), argb(255, 255, 255, 255), argb(255, 226, 232, 240), 1)
		q := a.qrBoxRect
		cl, ct := a.s(16), a.s(3)
		ac := argb(190, 59, 130, 246)
		gpFillRoundRect(g, q.left+a.s(8), q.top+a.s(8), cl, ct, a.s(2), ac)
		gpFillRoundRect(g, q.left+a.s(8), q.top+a.s(8), ct, cl, a.s(2), ac)
		gpFillRoundRect(g, q.right-a.s(8)-cl, q.top+a.s(8), cl, ct, a.s(2), ac)
		gpFillRoundRect(g, q.right-a.s(8)-ct, q.top+a.s(8), ct, cl, a.s(2), ac)
		gpFillRoundRect(g, q.left+a.s(8), q.bottom-a.s(8)-ct, cl, ct, a.s(2), ac)
		gpFillRoundRect(g, q.left+a.s(8), q.bottom-a.s(8)-cl, ct, cl, a.s(2), ac)
		gpFillRoundRect(g, q.right-a.s(8)-cl, q.bottom-a.s(8)-ct, cl, ct, a.s(2), ac)
		gpFillRoundRect(g, q.right-a.s(8)-ct, q.bottom-a.s(8)-cl, ct, cl, a.s(2), ac)

		n := len(a.qrMatrix)
		quiet := 2
		total := n + quiet*2
		w := a.qrBoxRect.right - a.qrBoxRect.left - a.s(24)
		h := a.qrBoxRect.bottom - a.qrBoxRect.top - a.s(24)
		size := w
		if h < size {
			size = h
		}
		cell := size / int32(total)
		if cell < 1 {
			cell = 1
		}
		actual := cell * int32(total)
		ox := a.qrBoxRect.left + (a.qrBoxRect.right-a.qrBoxRect.left-actual)/2
		oy := a.qrBoxRect.top + (a.qrBoxRect.bottom-a.qrBoxRect.top-actual)/2
		for y := 0; y < n; y++ {
			for x := 0; x < n; x++ {
				if a.qrMatrix[y][x] {
					rc := rect{
						left:   ox + int32(x+quiet)*cell,
						top:    oy + int32(y+quiet)*cell,
						right:  ox + int32(x+quiet+1)*cell,
						bottom: oy + int32(y+quiet+1)*cell,
					}
					procFillRect.Call(dc, uintptr(unsafe.Pointer(&rc)), a.brQR)
				}
			}
		}
	}

	if g != 0 {
		procGdipDeleteGraphics.Call(g)
	}
	a.staticDirty = false
}

func (a *nativeApp) paintDoubleBuffered(screenHDC uintptr, rcPaint rect) {
	var cli rect
	procGetClientRect.Call(a.hwnd, uintptr(unsafe.Pointer(&cli)))
	W := cli.right - cli.left
	H := cli.bottom - cli.top
	if W <= 0 || H <= 0 {
		return
	}
	if !a.ensureRenderBuffers(screenHDC, W, H) {
		return
	}
	rebuilt := false
	if a.staticDirty {
		a.rebuildStaticLayer(W, H)
		rebuilt = true
	}

	px, py := rcPaint.left, rcPaint.top
	pw, ph := rcPaint.right-rcPaint.left, rcPaint.bottom-rcPaint.top
	if rebuilt || pw <= 0 || ph <= 0 {
		rcPaint = cli
		px, py, pw, ph = 0, 0, W, H
	}

	// 1. Instant 0.05ms BitBlt of cached static layer
	procBitBlt.Call(a.backDC, uintptr(px), uintptr(py), uintptr(pw), uintptr(ph), a.staticDC, uintptr(px), uintptr(py), srcCopy)

	rectsOverlap := func(r1, r2 rect) bool {
		return r1.left < r2.right && r1.right > r2.left && r1.top < r2.bottom && r1.bottom > r2.top
	}

	// Only create GDI+ Graphics context on demand
	var g uintptr
	ensureG := func() uintptr {
		if g == 0 {
			procGdipCreateFromHDC.Call(a.backDC, uintptr(unsafe.Pointer(&g)))
			if g != 0 {
				procGdipSetSmoothingMode.Call(g, gpSmoothingAntiAlias)
			}
		}
		return g
	}

	// 2. Clean antialiased sliding white pill (zero square corner box!)
	if a.tabBarRect.right > a.tabBarRect.left && rectsOverlap(a.tabBarRect, rcPaint) {
		if gg := ensureG(); gg != 0 {
			tabPad := a.s(4)
			tabW := a.s(106)
			tabH := a.s(30)
			tabGap := a.s(2)
			pillX := a.tabBarRect.left + tabPad + int32(math.Round(a.tabPillPos*float64(tabW+tabGap)))
			pillY := a.tabBarRect.top + tabPad
			gpFillRoundRect(gg, pillX, pillY+1, tabW, tabH, a.s(8), argb(18, 15, 23, 42))
			gpFillRoundRect(gg, pillX, pillY, tabW, tabH, a.s(8), argb(255, 255, 255, 255))
		}
	}

	// 2b. Modern self-drawn File Explorer & Notes Sidebar on Tab 1
	if a.activeTab == 1 && (rectsOverlap(a.fileAreaRect, rcPaint) || rectsOverlap(a.noteListRect, rcPaint)) {
		if gg := ensureG(); gg != 0 {
			a.paintCustomLists(a.backDC, gg, rcPaint)
		}
	}

	// 3. Focused input boxes only (single clean blue focus ring + light halo)
	for _, sh := range a.inputShells {
		if sh.focusT <= 0.02 {
			continue
		}
		padded := rect{sh.rc.left - a.s(4), sh.rc.top - a.s(4), sh.rc.right + a.s(4), sh.rc.bottom + a.s(4)}
		if !rectsOverlap(padded, rcPaint) {
			continue
		}
		if gg := ensureG(); gg != 0 {
			fillCol := argb(255, 255, 255, 255)
			if sh.readOnly {
				fillCol = argb(255, 248, 250, 252)
			}
			aHalo := uint8(math.Round(sh.focusT * 36))
			gpFillRoundRect(gg, sh.rc.left-a.s(3), sh.rc.top-a.s(3), (sh.rc.right-sh.rc.left)+a.s(6), (sh.rc.bottom-sh.rc.top)+a.s(6), a.s(12), argb(aHalo, 37, 99, 235))
			bdrCol := lerpARGB(argb(255, 212, 216, 225), argb(255, 37, 99, 235), sh.focusT)
			bw := int32(1)
			if sh.focusT > 0.45 {
				bw = 2
			}
			gpDrawRoundBorderBox(gg, sh.rc, a.s(10), fillCol, bdrCol, bw)
		}
	}

	// 4. Interactive Canvas Buttons & Header Tabs (lightweight 1-2 pass antialiased draw!)
	for i := range a.cBtns {
		b := &a.cBtns[i]
		if b.tab != -1 && b.tab != a.activeTab {
			continue
		}
		rc := b.rc
		if rc.right <= rc.left || rc.bottom <= rc.top {
			continue
		}
		hitArea := rect{rc.left - a.s(5), rc.top - a.s(5), rc.right + a.s(5), rc.bottom + a.s(5)}
		if !rectsOverlap(hitArea, rcPaint) {
			continue
		}

		if b.pressT > 0.3 && b.style != btnTab {
			rc.top += 1
			rc.bottom += 1
		}
		w, h := rc.right-rc.left, rc.bottom-rc.top
		rad := a.s(10)

		if b.style == btnTab {
			isAct := (b.id == idTabHome && a.activeTab == 0) ||
				(b.id == idTabWork && a.activeTab == 1) ||
				(b.id == idTabSettings && a.activeTab == 2)
			f := a.fontUI
			col := uint32(colTextMuted)
			if isAct {
				f = a.fontBold
				col = colPrimary
			} else if b.hoverT > 0.3 {
				col = colTextMain
			}
			a.drawTextGDI(a.backDC, b.text, rc, f, col, dtCenter|dtVCenter|dtSingleLine|dtNoPrefix)
			continue
		}

		gg := ensureG()
		if b.disabled {
			if gg != 0 {
				gpDrawRoundBorderBox(gg, rc, rad, argb(255, 248, 250, 252), argb(255, 226, 232, 240), 1)
			}
			a.drawTextGDI(a.backDC, b.text, rc, a.fontUI, colDisabledTx, dtCenter|dtVCenter|dtSingleLine|dtNoPrefix)
			continue
		}

		switch b.style {
		case btnPrimary:
			if gg != 0 {
				// Single crisp glow + smooth blue fill (super fast on low-spec CPUs!)
				glowA := uint8(math.Round(24 + b.hoverT*34 - b.pressT*14))
				gpFillRoundRect(gg, rc.left-a.s(2), rc.top, w+a.s(4), h+a.s(3), rad+a.s(2), argb(glowA, 37, 99, 235))
				fill := lerpARGB(argb(255, 37, 99, 235), argb(255, 59, 130, 246), b.hoverT)
				if b.pressT > 0.05 {
					fill = lerpARGB(fill, argb(255, 29, 78, 216), b.pressT)
				}
				gpFillRoundRect(gg, rc.left, rc.top, w, h, rad, fill)
			}
			a.drawTextGDI(a.backDC, b.text, rc, a.fontBold, colCardBG, dtCenter|dtVCenter|dtSingleLine|dtNoPrefix)

		case btnDanger:
			if gg != 0 {
				fill := lerpARGB(argb(255, 254, 242, 242), argb(255, 254, 226, 226), math.Max(b.hoverT*0.7, b.pressT))
				bdr := lerpARGB(argb(255, 254, 202, 202), argb(255, 248, 113, 113), b.hoverT)
				gpDrawRoundBorderBox(gg, rc, rad, fill, bdr, 1)
			}
			a.drawTextGDI(a.backDC, b.text, rc, a.fontUI, colDangerTxt, dtCenter|dtVCenter|dtSingleLine|dtNoPrefix)

		default: // btnSoft
			if gg != 0 {
				fill := lerpARGB(argb(255, 244, 246, 250), argb(255, 255, 255, 255), b.hoverT)
				if b.pressT > 0.05 {
					fill = lerpARGB(fill, argb(255, 232, 237, 245), b.pressT)
				}
				bdr := lerpARGB(argb(255, 224, 228, 236), argb(255, 147, 197, 253), b.hoverT)
				gpDrawRoundBorderBox(gg, rc, rad, fill, bdr, 1)
			}
			a.drawTextGDI(a.backDC, b.text, rc, a.fontUI, colTextMain, dtCenter|dtVCenter|dtSingleLine|dtNoPrefix)
		}
	}

	if a.activeTab == 1 && (a.fileDragActive || a.ctxOpen) {
		if gg := ensureG(); gg != 0 {
			a.paintOverlayUI(a.backDC, gg, rcPaint)
		}
	}

	if g != 0 {
		procGdipDeleteGraphics.Call(g)
	}

	procBitBlt.Call(screenHDC, uintptr(px), uintptr(py), uintptr(pw), uintptr(ph), a.backDC, uintptr(px), uintptr(py), srcCopy)
}
