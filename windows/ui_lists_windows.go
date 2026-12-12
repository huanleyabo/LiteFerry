//go:build windows

package main

import (
	"fmt"
	"os"
	"path/filepath"
	"sort"
	"strings"
	"unsafe"
)

const (
	wmMouseWheel     = 0x020A
	wmCaptureChanged = 0x0215
	wmKillFocus      = 0x0008
	wmXButtonUp      = 0x020C
	xbutton1         = 0x0001
	csDblClks        = 0x0008
	vkShift          = 0x10
	vkControl        = 0x11
	vkEscape         = 0x1B
	dtRight          = 0x0002

	ctxOpen      = 1
	ctxLocate    = 2
	ctxCopyName  = 3
	ctxSelectAll = 4
	ctxRefresh   = 5
	ctxAddFiles  = 6
	ctxOpenDir   = 7
	ctxUpDir     = 8
	ctxDelete    = 9
)

type ctxMenuItem struct {
	cmd      int
	label    string
	shortcut string
	danger   bool
	disabled bool
	isSep    bool
}

var (
	procGetKeyState    = user32.NewProc("GetKeyState")
	procSetCapture     = user32.NewProc("SetCapture")
	procReleaseCapture = user32.NewProc("ReleaseCapture")
	procScreenToClient = user32.NewProc("ScreenToClient")
	procSetFocus       = user32.NewProc("SetFocus")
)

func isCtrlDown() bool {
	r, _, _ := procGetKeyState.Call(vkControl)
	return (uint16(r) & 0x8000) != 0
}

func isShiftDown() bool {
	r, _, _ := procGetKeyState.Call(vkShift)
	return (uint16(r) & 0x8000) != 0
}

func abs32(v int32) int32 {
	if v < 0 {
		return -v
	}
	return v
}

func (a *nativeApp) fileRowHeight() int32 { return a.s(36) }
func (a *nativeApp) fileHeaderH() int32   { return a.s(30) }
func (a *nativeApp) noteRowHeight() int32 { return a.s(46) }

func (a *nativeApp) fileColSizeX() int32 {
	return a.fileAreaRect.right - a.s(165) - a.s(100) - a.s(12)
}

func (a *nativeApp) clampListScrolls() {
	viewH := (a.fileAreaRect.bottom - a.fileAreaRect.top) - a.fileHeaderH()
	totalH := int32(len(a.files)) * a.fileRowHeight()
	maxF := totalH - viewH
	if maxF < 0 {
		maxF = 0
	}
	if a.fileScrollY < 0 {
		a.fileScrollY = 0
	} else if a.fileScrollY > maxF {
		a.fileScrollY = maxF
	}

	nViewH := a.noteListRect.bottom - a.noteListRect.top - a.s(8)
	nTotalH := int32(len(a.notes)) * a.noteRowHeight()
	maxN := nTotalH - nViewH
	if maxN < 0 {
		maxN = 0
	}
	if a.noteScrollY < 0 {
		a.noteScrollY = 0
	} else if a.noteScrollY > maxN {
		a.noteScrollY = maxN
	}
}

func (a *nativeApp) fileScrollbarGeom() (visible bool, bodyTop, bodyBot, bodyH, totalH, thumbY, thumbH int32) {
	fr := a.fileAreaRect
	bodyTop = fr.top + a.fileHeaderH()
	bodyBot = fr.bottom - a.s(2)
	bodyH = bodyBot - bodyTop
	totalH = int32(len(a.files)) * a.fileRowHeight()
	if totalH <= bodyH || bodyH <= a.s(20) {
		return false, bodyTop, bodyBot, bodyH, totalH, 0, 0
	}
	thumbH = (bodyH * bodyH) / totalH
	if thumbH < a.s(24) {
		thumbH = a.s(24)
	}
	maxScroll := totalH - bodyH
	thumbY = bodyTop + ((bodyH - thumbH) * a.fileScrollY) / maxScroll
	return true, bodyTop, bodyBot, bodyH, totalH, thumbY, thumbH
}

func (a *nativeApp) noteScrollbarGeom() (visible bool, bodyTop, bodyBot, bodyH, totalH, thumbY, thumbH int32) {
	nr := a.noteListRect
	bodyTop = nr.top + a.s(4)
	bodyBot = nr.bottom - a.s(4)
	bodyH = bodyBot - bodyTop
	totalH = int32(len(a.notes)) * a.noteRowHeight()
	if totalH <= bodyH || bodyH <= a.s(20) {
		return false, bodyTop, bodyBot, bodyH, totalH, 0, 0
	}
	thumbH = (bodyH * bodyH) / totalH
	if thumbH < a.s(20) {
		thumbH = a.s(20)
	}
	maxScroll := totalH - bodyH
	thumbY = bodyTop + ((bodyH - thumbH) * a.noteScrollY) / maxScroll
	return true, bodyTop, bodyBot, bodyH, totalH, thumbY, thumbH
}

func (a *nativeApp) hitFileRow(x, y int32) int {
	if a.activeTab != 1 || !ptInRect(a.fileAreaRect, x, y) {
		return -1
	}
	top := a.fileAreaRect.top + a.fileHeaderH()
	if y < top {
		return -1
	}
	idx := int((y - top + a.fileScrollY) / a.fileRowHeight())
	if idx < 0 || idx >= len(a.files) {
		return -1
	}
	return idx
}

func (a *nativeApp) hitNoteRow(x, y int32) int {
	if a.activeTab != 1 || !ptInRect(a.noteListRect, x, y) {
		return -1
	}
	top := a.noteListRect.top + a.s(4)
	if y < top {
		return -1
	}
	idx := int((y - top + a.noteScrollY) / a.noteRowHeight())
	if idx < 0 || idx >= len(a.notes) {
		return -1
	}
	return idx
}

func (a *nativeApp) selectAllFiles() {
	if a.activeTab != 1 {
		return
	}
	a.closeContextMenu()
	a.selectedFiles = make(map[int]bool, len(a.files))
	for i := range a.files {
		a.selectedFiles[i] = true
	}
	r := a.fileAreaRect
	procInvalidateRect.Call(a.hwnd, uintptr(unsafe.Pointer(&r)), 0)
}

func (a *nativeApp) clearFileSelection() {
	if a.ctxOpen {
		a.closeContextMenu()
		return
	}
	if len(a.selectedFiles) == 0 {
		return
	}
	a.selectedFiles = make(map[int]bool)
	r := a.fileAreaRect
	procInvalidateRect.Call(a.hwnd, uintptr(unsafe.Pointer(&r)), 0)
}

func (a *nativeApp) invalidateCtxRect() {
	if a.ctxRect.right <= a.ctxRect.left {
		return
	}
	pad := a.s(16)
	r := rect{
		left:   a.ctxRect.left - pad,
		top:    a.ctxRect.top - pad,
		right:  a.ctxRect.right + pad,
		bottom: a.ctxRect.bottom + pad,
	}
	procInvalidateRect.Call(a.hwnd, uintptr(unsafe.Pointer(&r)), 0)
}

func (a *nativeApp) closeContextMenu() {
	if !a.ctxOpen {
		return
	}
	a.invalidateCtxRect()
	a.ctxOpen = false
	a.ctxHoverIdx = -1
	a.ctxItems = nil
	a.ctxSelIdxs = nil
}

func (a *nativeApp) hitCtxItem(x, y int32) int {
	if !a.ctxOpen || !ptInRect(a.ctxRect, x, y) {
		return -1
	}
	cy := a.ctxRect.top + a.s(6)
	itemH := a.s(32)
	sepH := a.s(9)
	for i, it := range a.ctxItems {
		h := itemH
		if it.isSep {
			h = sepH
		}
		if y >= cy && y < cy+h {
			if it.isSep || it.disabled {
				return -1
			}
			return i
		}
		cy += h
	}
	return -1
}

func (a *nativeApp) upDirBtnRect() rect {
	for _, b := range a.cBtns {
		if b.id == idBtnUpDir {
			return b.rc
		}
	}
	return rect{}
}

func (a *nativeApp) invalidateDragOverlay() {
	// Repaint card1 (file explorer + toolbar buttons) so drag ghost & target highlights stay crisp
	r := a.card1Rect
	if r.right > r.left {
		procInvalidateRect.Call(a.hwnd, uintptr(unsafe.Pointer(&r)), 0)
	}
}

func (a *nativeApp) moveFilesToTargetDir(selIdxs []int, targetRelDir string) {
	baseDir := a.srv.store.GetSharedDir()
	dstDir := baseDir
	if targetRelDir != "" {
		d, err := ResolveSafePath(baseDir, targetRelDir)
		if err != nil {
			return
		}
		dstDir = d
	}
	moved := 0
	for _, idx := range selIdxs {
		if idx < 0 || idx >= len(a.files) {
			continue
		}
		it := a.files[idx]
		srcPath, err := ResolveSafePath(baseDir, it.RelPath)
		if err != nil {
			continue
		}
		// Never move a folder into itself
		if filepath.Clean(srcPath) == filepath.Clean(dstDir) {
			continue
		}
		dstPath := filepath.Join(dstDir, filepath.Base(srcPath))
		if filepath.Clean(srcPath) == filepath.Clean(dstPath) {
			continue
		}
		// Auto-disambiguate name if target already exists
		if _, err := os.Stat(dstPath); err == nil {
			ext := filepath.Ext(dstPath)
			stem := strings.TrimSuffix(filepath.Base(dstPath), ext)
			for n := 1; n < 1000; n++ {
				cand := filepath.Join(dstDir, fmt.Sprintf("%s (%d)%s", stem, n, ext))
				if _, err := os.Stat(cand); os.IsNotExist(err) {
					dstPath = cand
					break
				}
			}
		}
		if err := os.Rename(srcPath, dstPath); err == nil {
			moved++
		}
	}
	if moved > 0 {
		a.refreshFiles()
	}
}

func (a *nativeApp) applyMarqueeSelection(y int32) {
	fr := a.fileAreaRect
	bodyTop := fr.top + a.fileHeaderH()
	bodyBot := fr.bottom - a.s(2)
	rowH := a.fileRowHeight()

	if y < bodyTop {
		step := (bodyTop-y)/2 + a.s(4)
		if step > a.s(26) {
			step = a.s(26)
		}
		a.fileScrollY -= step
		a.clampListScrolls()
	} else if y > bodyBot {
		step := (y-bodyBot)/2 + a.s(4)
		if step > a.s(26) {
			step = a.s(26)
		}
		a.fileScrollY += step
		a.clampListScrolls()
	}

	clampedY := y
	if clampedY < bodyTop {
		clampedY = bodyTop
	} else if clampedY > bodyBot {
		clampedY = bodyBot
	}
	curContY := (clampedY - bodyTop) + a.fileScrollY
	yMin, yMax := a.dragStartContY, curContY
	if yMin > yMax {
		yMin, yMax = yMax, yMin
	}

	nextSel := make(map[int]bool)
	if a.dragCtrlInit && a.dragBaseSel != nil {
		for k, v := range a.dragBaseSel {
			if v {
				nextSel[k] = true
			}
		}
	}
	for i := range a.files {
		rowTop := int32(i) * rowH
		rowBot := rowTop + rowH
		if rowBot > yMin && rowTop < yMax {
			if a.dragCtrlInit {
				if a.dragBaseSel != nil && a.dragBaseSel[i] {
					delete(nextSel, i)
				} else {
					nextSel[i] = true
				}
			} else {
				nextSel[i] = true
			}
		}
	}
	a.selectedFiles = nextSel
}

func (a *nativeApp) onListMouseMove(x, y int32) bool {
	if a.activeTab != 1 {
		return false
	}

	// Priority 1: Custom modern context menu hover
	if a.ctxOpen {
		hi := a.hitCtxItem(x, y)
		if hi != a.ctxHoverIdx {
			a.ctxHoverIdx = hi
			a.invalidateCtxRect()
		}
		return true
	}

	// Priority 2: Active drags
	switch a.dragMode {
	case 1: // Marquee box selection drag
		a.dragCurX = x
		a.dragCurY = y
		if !a.marqueeActive {
			thresh := a.s(4)
			if abs32(x-a.dragStartX) >= thresh || abs32(y-a.dragStartY) >= thresh {
				a.marqueeActive = true
				a.hoverFileIdx = -1
			}
		}
		if a.marqueeActive {
			a.applyMarqueeSelection(y)
			r := a.fileAreaRect
			procInvalidateRect.Call(a.hwnd, uintptr(unsafe.Pointer(&r)), 0)
		}
		return true

	case 2: // File scrollbar drag
		vis, bodyTop, _, bodyH, totalH, _, thumbH := a.fileScrollbarGeom()
		if vis && bodyH > thumbH {
			maxScroll := totalH - bodyH
			pos := (y - a.scrollDragOff) - bodyTop
			if pos < 0 {
				pos = 0
			} else if pos > bodyH-thumbH {
				pos = bodyH - thumbH
			}
			a.fileScrollY = (pos * maxScroll) / (bodyH - thumbH)
			a.clampListScrolls()
			r := a.fileAreaRect
			procInvalidateRect.Call(a.hwnd, uintptr(unsafe.Pointer(&r)), 0)
		}
		return true

	case 3: // Note scrollbar drag
		vis, bodyTop, _, bodyH, totalH, _, thumbH := a.noteScrollbarGeom()
		if vis && bodyH > thumbH {
			maxScroll := totalH - bodyH
			pos := (y - a.scrollDragOff) - bodyTop
			if pos < 0 {
				pos = 0
			} else if pos > bodyH-thumbH {
				pos = bodyH - thumbH
			}
			a.noteScrollY = (pos * maxScroll) / (bodyH - thumbH)
			a.clampListScrolls()
			r := a.noteListRect
			procInvalidateRect.Call(a.hwnd, uintptr(unsafe.Pointer(&r)), 0)
		}
		return true

	case 4: // File/Folder drag-to-move
		a.dragCurX = x
		a.dragCurY = y
		if !a.fileDragActive {
			thresh := a.s(6)
			if abs32(x-a.dragStartX) >= thresh || abs32(y-a.dragStartY) >= thresh {
				a.fileDragActive = true
				a.hoverFileIdx = -1
			}
		}
		if a.fileDragActive {
			// Auto-scroll when dragging near top/bottom edge of file list
			bodyTop := a.fileAreaRect.top + a.fileHeaderH()
			bodyBot := a.fileAreaRect.bottom - a.s(2)
			if y < bodyTop+a.s(14) && y > a.card1Rect.top {
				a.fileScrollY -= a.s(12)
				a.clampListScrolls()
			} else if y > bodyBot-a.s(14) && y < a.card1Rect.bottom+a.s(20) {
				a.fileScrollY += a.s(12)
				a.clampListScrolls()
			}

			// Determine drop target: folder row or "返回上级" button
			a.dropTargetRow = -1
			a.dropTargetUp = false
			if fi := a.hitFileRow(x, y); fi >= 0 && fi < len(a.files) && a.files[fi].IsDir {
				if !a.selectedFiles[fi] {
					a.dropTargetRow = fi
				}
			} else if a.currentRelDir != "" && ptInRect(a.upDirBtnRect(), x, y) {
				a.dropTargetUp = true
			}
			a.invalidateDragOverlay()
		}
		return true
	}

	changed := false
	fi := a.hitFileRow(x, y)
	if fi != a.hoverFileIdx {
		a.hoverFileIdx = fi
		r := a.fileAreaRect
		procInvalidateRect.Call(a.hwnd, uintptr(unsafe.Pointer(&r)), 0)
		changed = true
	}
	ni := a.hitNoteRow(x, y)
	if ni != a.hoverNoteIdx {
		a.hoverNoteIdx = ni
		r := a.noteListRect
		procInvalidateRect.Call(a.hwnd, uintptr(unsafe.Pointer(&r)), 0)
		changed = true
	}
	return changed || fi >= 0 || ni >= 0
}

func (a *nativeApp) onListMouseLeave() {
	if a.ctxOpen {
		if a.ctxHoverIdx != -1 {
			a.ctxHoverIdx = -1
			a.invalidateCtxRect()
		}
		return
	}
	if a.dragMode != 0 {
		return
	}
	if a.hoverFileIdx != -1 {
		a.hoverFileIdx = -1
		r := a.fileAreaRect
		procInvalidateRect.Call(a.hwnd, uintptr(unsafe.Pointer(&r)), 0)
	}
	if a.hoverNoteIdx != -1 {
		a.hoverNoteIdx = -1
		r := a.noteListRect
		procInvalidateRect.Call(a.hwnd, uintptr(unsafe.Pointer(&r)), 0)
	}
}

func (a *nativeApp) onListLButtonDown(x, y int32) bool {
	if a.activeTab != 1 {
		return false
	}

	// If custom context menu is open, handle click inside or dismiss outside
	if a.ctxOpen {
		if ptInRect(a.ctxRect, x, y) {
			idx := a.hitCtxItem(x, y)
			if idx >= 0 && idx < len(a.ctxItems) {
				cmd := a.ctxItems[idx].cmd
				selCopy := append([]int(nil), a.ctxSelIdxs...)
				a.closeContextMenu()
				a.execFileContextCmd(cmd, selCopy)
			}
			return true
		}
		a.closeContextMenu()
		return true
	}

	// 1. Inside File Explorer body
	fr := a.fileAreaRect
	fBodyTop := fr.top + a.fileHeaderH()
	if ptInRect(fr, x, y) && y >= fBodyTop {
		procSetFocus.Call(a.hwnd)

		// Check draggable scrollbar strip on right edge
		if vis, bodyTop, _, bodyH, totalH, thumbY, thumbH := a.fileScrollbarGeom(); vis && x >= fr.right-a.s(14) {
			a.dragMode = 2
			if y >= thumbY && y <= thumbY+thumbH {
				a.scrollDragOff = y - thumbY
			} else {
				a.scrollDragOff = thumbH / 2
				pos := (y - a.scrollDragOff) - bodyTop
				if pos < 0 {
					pos = 0
				} else if pos > bodyH-thumbH {
					pos = bodyH - thumbH
				}
				if bodyH > thumbH {
					a.fileScrollY = (pos * (totalH - bodyH)) / (bodyH - thumbH)
					a.clampListScrolls()
				}
			}
			procSetCapture.Call(a.hwnd)
			procInvalidateRect.Call(a.hwnd, uintptr(unsafe.Pointer(&fr)), 0)
			return true
		}

		if a.selectedFiles == nil {
			a.selectedFiles = make(map[int]bool)
		}
		fi := a.hitFileRow(x, y)
		ctrl := isCtrlDown()
		shift := isShiftDown()
		inNameZone := fi >= 0 && x < a.fileColSizeX()-a.s(10)

		var baseCopy map[int]bool
		if ctrl {
			baseCopy = make(map[int]bool, len(a.selectedFiles))
			for k, v := range a.selectedFiles {
				if v {
					baseCopy[k] = true
				}
			}
		}

		// Native Windows Explorer behavior:
		// - Clicking & dragging on a file's badge/name (without Ctrl/Shift) arms File Drag-to-Move!
		//   If clicking an ALREADY selected row in a multi-selection, preserve multi-selection until mouseup so you can drag all selected files together!
		// - Clicking & dragging on empty space OR right-side Size/Time columns arms Marquee Box Selection!
		if inNameZone && !ctrl && !shift {
			a.dragDeferSelect = a.selectedFiles[fi] && len(a.selectedFiles) > 1
			if !a.selectedFiles[fi] {
				a.selectedFiles = map[int]bool{fi: true}
				a.lastFileAnchor = fi
			}
			a.dragMode = 4
			a.fileDragActive = false
			a.dropTargetRow = -1
			a.dropTargetUp = false
			a.dragStartX = x
			a.dragStartY = y
			a.dragCurX = x
			a.dragCurY = y
			a.dragHitRow = fi
			procSetCapture.Call(a.hwnd)
			procInvalidateRect.Call(a.hwnd, uintptr(unsafe.Pointer(&fr)), 0)
			return true
		}

		// Selection / Marquee Box Selection
		a.dragDeferSelect = false
		if fi >= 0 {
			if shift && a.lastFileAnchor >= 0 && a.lastFileAnchor < len(a.files) {
				lo, hi := a.lastFileAnchor, fi
				if lo > hi {
					lo, hi = hi, lo
				}
				if !ctrl {
					a.selectedFiles = make(map[int]bool)
				}
				for i := lo; i <= hi; i++ {
					a.selectedFiles[i] = true
				}
			} else if ctrl {
				if a.selectedFiles[fi] {
					delete(a.selectedFiles, fi)
				} else {
					a.selectedFiles[fi] = true
				}
				a.lastFileAnchor = fi
			} else {
				a.selectedFiles = map[int]bool{fi: true}
				a.lastFileAnchor = fi
			}
		} else {
			if !ctrl && !shift {
				a.selectedFiles = make(map[int]bool)
				a.lastFileAnchor = -1
			}
		}

		a.dragMode = 1
		a.marqueeActive = false
		a.dragStartX = x
		a.dragStartY = y
		a.dragStartContY = (y - fBodyTop) + a.fileScrollY
		a.dragCurX = x
		a.dragCurY = y
		a.dragHitRow = fi
		a.dragCtrlInit = ctrl
		a.dragBaseSel = baseCopy
		procSetCapture.Call(a.hwnd)

		procInvalidateRect.Call(a.hwnd, uintptr(unsafe.Pointer(&fr)), 0)
		return true
	}

	// 2. Inside Notes Sidebar
	nr := a.noteListRect
	if ptInRect(nr, x, y) {
		if vis, bodyTop, _, bodyH, totalH, thumbY, thumbH := a.noteScrollbarGeom(); vis && x >= nr.right-a.s(14) {
			a.dragMode = 3
			if y >= thumbY && y <= thumbY+thumbH {
				a.scrollDragOff = y - thumbY
			} else {
				a.scrollDragOff = thumbH / 2
				pos := (y - a.scrollDragOff) - bodyTop
				if pos < 0 {
					pos = 0
				} else if pos > bodyH-thumbH {
					pos = bodyH - thumbH
				}
				if bodyH > thumbH {
					a.noteScrollY = (pos * (totalH - bodyH)) / (bodyH - thumbH)
					a.clampListScrolls()
				}
			}
			procSetCapture.Call(a.hwnd)
			procInvalidateRect.Call(a.hwnd, uintptr(unsafe.Pointer(&nr)), 0)
			return true
		}

		if ni := a.hitNoteRow(x, y); ni >= 0 {
			if ni < len(a.notes) {
				a.selectedNote = a.notes[ni].ID
				setText(a.editNoteTtl, a.notes[ni].Title)
				setText(a.editNoteBody, a.notes[ni].Content)
				procInvalidateRect.Call(a.hwnd, uintptr(unsafe.Pointer(&nr)), 0)
			}
			return true
		}
	}
	return false
}

func (a *nativeApp) onListLButtonUp(x, y int32) bool {
	if a.dragMode == 0 {
		return false
	}
	mode := a.dragMode
	wasMarquee := a.marqueeActive
	wasFileDrag := a.fileDragActive
	dropRow := a.dropTargetRow
	dropUp := a.dropTargetUp
	deferSel := a.dragDeferSelect
	hitRow := a.dragHitRow

	a.dragMode = 0
	a.marqueeActive = false
	a.fileDragActive = false
	a.dropTargetRow = -1
	a.dropTargetUp = false
	a.dragDeferSelect = false
	a.dragBaseSel = nil
	procReleaseCapture.Call()

	if mode == 1 {
		if wasMarquee {
			a.hoverFileIdx = a.hitFileRow(x, y)
		}
		r := a.fileAreaRect
		procInvalidateRect.Call(a.hwnd, uintptr(unsafe.Pointer(&r)), 0)
	} else if mode == 4 {
		if wasFileDrag {
			var selIdxs []int
			for idx, ok := range a.selectedFiles {
				if ok && idx >= 0 && idx < len(a.files) {
					selIdxs = append(selIdxs, idx)
				}
			}
			sort.Ints(selIdxs)
			if dropRow >= 0 && dropRow < len(a.files) && a.files[dropRow].IsDir {
				a.moveFilesToTargetDir(selIdxs, a.files[dropRow].RelPath)
			} else if dropUp && a.currentRelDir != "" {
				parent := filepath.ToSlash(filepath.Dir(a.currentRelDir))
				if parent == "." || parent == "/" {
					parent = ""
				}
				a.moveFilesToTargetDir(selIdxs, parent)
			}
			a.hoverFileIdx = a.hitFileRow(x, y)
			a.invalidateDragOverlay()
		} else if deferSel && hitRow >= 0 && hitRow < len(a.files) {
			// User clicked an already-selected item without dragging -> collapse to single selection
			a.selectedFiles = map[int]bool{hitRow: true}
			a.lastFileAnchor = hitRow
			r := a.fileAreaRect
			procInvalidateRect.Call(a.hwnd, uintptr(unsafe.Pointer(&r)), 0)
		}
	}
	return true
}

func (a *nativeApp) onListCancelDrag() {
	if a.dragMode == 0 {
		return
	}
	a.dragMode = 0
	a.marqueeActive = false
	a.fileDragActive = false
	a.dropTargetRow = -1
	a.dropTargetUp = false
	a.dragDeferSelect = false
	a.dragBaseSel = nil
	if a.activeTab == 1 {
		a.invalidateDragOverlay()
	}
}

func (a *nativeApp) onListRButtonUp(x, y int32) bool {
	if a.activeTab != 1 || !ptInRect(a.fileAreaRect, x, y) {
		a.closeContextMenu()
		return false
	}
	if y < a.fileAreaRect.top+a.fileHeaderH() {
		a.closeContextMenu()
		return false
	}
	procSetFocus.Call(a.hwnd)
	a.closeContextMenu()

	fi := a.hitFileRow(x, y)
	if fi >= 0 {
		if a.selectedFiles == nil {
			a.selectedFiles = make(map[int]bool)
		}
		if !a.selectedFiles[fi] {
			a.selectedFiles = map[int]bool{fi: true}
			a.lastFileAnchor = fi
			r := a.fileAreaRect
			procInvalidateRect.Call(a.hwnd, uintptr(unsafe.Pointer(&r)), 0)
		}
	}

	var selIdxs []int
	for idx, ok := range a.selectedFiles {
		if ok && idx >= 0 && idx < len(a.files) {
			selIdxs = append(selIdxs, idx)
		}
	}
	sort.Ints(selIdxs)

	var items []ctxMenuItem
	if len(selIdxs) > 0 {
		if len(selIdxs) == 1 {
			it := a.files[selIdxs[0]]
			if it.IsDir {
				items = append(items, ctxMenuItem{cmd: ctxOpen, label: "打开文件夹", shortcut: "双击"})
			} else {
				items = append(items, ctxMenuItem{cmd: ctxOpen, label: "打开文件", shortcut: "双击"})
			}
			items = append(items, ctxMenuItem{cmd: ctxLocate, label: "在资源管理器中定位"})
			items = append(items, ctxMenuItem{cmd: ctxCopyName, label: "复制文件名"})
			items = append(items, ctxMenuItem{isSep: true})
		} else {
			items = append(items, ctxMenuItem{label: fmt.Sprintf("已选中 %d 项", len(selIdxs)), disabled: true})
			items = append(items, ctxMenuItem{cmd: ctxCopyName, label: "复制选中文件名"})
			items = append(items, ctxMenuItem{isSep: true})
		}
		items = append(items, ctxMenuItem{cmd: ctxSelectAll, label: "全选", shortcut: "Ctrl+A"})
		items = append(items, ctxMenuItem{cmd: ctxRefresh, label: "刷新列表", shortcut: "F5"})
		items = append(items, ctxMenuItem{isSep: true})
		items = append(items, ctxMenuItem{cmd: ctxDelete, label: fmt.Sprintf("删除选中项 (%d)", len(selIdxs)), shortcut: "Del", danger: true})
	} else {
		items = append(items, ctxMenuItem{cmd: ctxAddFiles, label: "添加文件..."})
		if a.currentRelDir != "" {
			items = append(items, ctxMenuItem{cmd: ctxUpDir, label: "返回上级目录", shortcut: "Back"})
		}
		if len(a.files) > 0 {
			items = append(items, ctxMenuItem{cmd: ctxSelectAll, label: "全选", shortcut: "Ctrl+A"})
		}
		items = append(items, ctxMenuItem{cmd: ctxRefresh, label: "刷新列表", shortcut: "F5"})
		items = append(items, ctxMenuItem{isSep: true})
		items = append(items, ctxMenuItem{cmd: ctxOpenDir, label: "在资源管理器中打开"})
	}

	// Calculate menu geometry and clamp cleanly inside card1Rect so it never clips under Notes EDITs
	mw := a.s(222)
	itemH := a.s(32)
	sepH := a.s(9)
	mh := a.s(12)
	for _, it := range items {
		if it.isSep {
			mh += sepH
		} else {
			mh += itemH
		}
	}

	mx, my := x+a.s(2), y+a.s(2)
	maxR := a.card1Rect.right - a.s(8)
	maxB := a.card1Rect.bottom - a.s(4)
	if mx+mw > maxR {
		mx = x - mw - a.s(2)
	}
	if mx < a.card1Rect.left+a.s(6) {
		mx = a.card1Rect.left + a.s(6)
	}
	if my+mh > maxB {
		my = y - mh - a.s(2)
	}
	if my < a.headerRect.bottom+a.s(6) {
		my = a.headerRect.bottom + a.s(6)
	}

	a.ctxItems = items
	a.ctxSelIdxs = selIdxs
	a.ctxRect = rect{left: mx, top: my, right: mx + mw, bottom: my + mh}
	a.ctxHoverIdx = -1
	a.ctxOpen = true
	a.invalidateCtxRect()
	return true
}

func (a *nativeApp) execFileContextCmd(cmd int, selIdxs []int) {
	switch cmd {
	case ctxOpen:
		if len(selIdxs) == 1 && selIdxs[0] < len(a.files) {
			it := a.files[selIdxs[0]]
			if it.IsDir {
				a.currentRelDir = it.RelPath
				a.fileScrollY = 0
				a.selectedFiles = make(map[int]bool)
				a.lastFileAnchor = -1
				a.refreshFiles()
			} else if target, err := ResolveSafePath(a.srv.store.GetSharedDir(), it.RelPath); err == nil {
				OpenFolderInExplorer(target)
			}
		}
	case ctxLocate:
		if len(selIdxs) == 1 && selIdxs[0] < len(a.files) {
			it := a.files[selIdxs[0]]
			if target, err := ResolveSafePath(a.srv.store.GetSharedDir(), it.RelPath); err == nil {
				abs, _ := filepath.Abs(target)
				arg := fmt.Sprintf(`/select,"%s"`, abs)
				procShellExecuteW.Call(0, uintptr(unsafe.Pointer(utf16Ptr("open"))), uintptr(unsafe.Pointer(utf16Ptr("explorer.exe"))), uintptr(unsafe.Pointer(utf16Ptr(arg))), 0, swShow)
			}
		}
	case ctxCopyName:
		var names []string
		for _, idx := range selIdxs {
			if idx >= 0 && idx < len(a.files) {
				names = append(names, a.files[idx].Name)
			}
		}
		if len(names) > 0 {
			copyToClipboard(strings.Join(names, "\r\n"))
		}
	case ctxSelectAll:
		a.selectAllFiles()
	case ctxRefresh:
		a.refreshFiles()
		a.refreshNotes(true)
	case ctxAddFiles:
		a.addFilesViaDialog()
	case ctxOpenDir:
		dir := a.srv.store.GetSharedDir()
		if a.currentRelDir != "" {
			if d, err := ResolveSafePath(dir, a.currentRelDir); err == nil {
				dir = d
			}
		}
		OpenFolderInExplorer(dir)
	case ctxUpDir:
		procPostMessageW.Call(a.hwnd, wmCommand, idBtnUpDir, 0)
	case ctxDelete:
		a.deleteSelectedFiles()
	}
}

func (a *nativeApp) onListLButtonDblClk(x, y int32) bool {
	if a.activeTab != 1 {
		return false
	}
	if a.ctxOpen {
		a.closeContextMenu()
		return true
	}
	if fi := a.hitFileRow(x, y); fi >= 0 && fi < len(a.files) {
		it := a.files[fi]
		if it.IsDir {
			a.currentRelDir = it.RelPath
			a.fileScrollY = 0
			a.selectedFiles = make(map[int]bool)
			a.lastFileAnchor = -1
			a.refreshFiles()
		} else if target, err := ResolveSafePath(a.srv.store.GetSharedDir(), it.RelPath); err == nil {
			OpenFolderInExplorer(target)
		}
		return true
	}
	return false
}

func (a *nativeApp) onListMouseWheel(delta int32) {
	if a.activeTab != 1 {
		return
	}
	if a.ctxOpen {
		a.closeContextMenu()
	}
	var pt point
	procGetCursorPos.Call(uintptr(unsafe.Pointer(&pt)))
	procScreenToClient.Call(a.hwnd, uintptr(unsafe.Pointer(&pt)))
	step := -delta / 120 * a.s(42)
	if ptInRect(a.fileAreaRect, pt.x, pt.y) {
		a.fileScrollY += step
		a.clampListScrolls()
		r := a.fileAreaRect
		procInvalidateRect.Call(a.hwnd, uintptr(unsafe.Pointer(&r)), 0)
	} else if ptInRect(a.noteListRect, pt.x, pt.y) {
		a.noteScrollY += step
		a.clampListScrolls()
		r := a.noteListRect
		procInvalidateRect.Call(a.hwnd, uintptr(unsafe.Pointer(&r)), 0)
	}
}

func fileBadgeColor(name string, isDir bool) (uint32, string) {
	if isDir {
		return argb(255, 245, 158, 11), "DIR"
	}
	ext := strings.ToLower(filepath.Ext(name))
	switch ext {
	case ".jpg", ".jpeg", ".png", ".gif", ".webp", ".bmp", ".svg", ".heic":
		return argb(255, 139, 92, 246), "IMG"
	case ".mp4", ".mkv", ".mov", ".avi", ".webm":
		return argb(255, 236, 72, 153), "VID"
	case ".mp3", ".wav", ".flac", ".m4a", ".ogg":
		return argb(255, 16, 185, 129), "AUD"
	case ".zip", ".rar", ".7z", ".tar", ".gz":
		return argb(255, 234, 88, 12), "ZIP"
	case ".pdf":
		return argb(255, 220, 38, 38), "PDF"
	case ".doc", ".docx", ".txt", ".md", ".rtf":
		return argb(255, 37, 99, 235), "DOC"
	case ".xls", ".xlsx", ".csv":
		return argb(255, 22, 163, 74), "XLS"
	case ".exe", ".msi", ".apk":
		return argb(255, 14, 165, 233), "APP"
	default:
		return argb(255, 100, 116, 139), "FILE"
	}
}

// paintCustomLists renders the modern antialiased File Explorer and Notes Sidebar on Tab 1.
func (a *nativeApp) paintCustomLists(hdc uintptr, g uintptr, rcPaint rect) {
	if a.activeTab != 1 || g == 0 {
		return
	}
	rectsOverlap := func(r1, r2 rect) bool {
		return r1.left < r2.right && r1.right > r2.left && r1.top < r2.bottom && r1.bottom > r2.top
	}

	// === 1. Modern File Explorer Panel ===
	fr := a.fileAreaRect
	if fr.right > fr.left && fr.bottom > fr.top && rectsOverlap(fr, rcPaint) {
		a.clampListScrolls()
		fw := fr.right - fr.left
		hdrH := a.fileHeaderH()

		gpDrawRoundBorderBox(g, fr, a.s(10), argb(255, 255, 255, 255), argb(255, 226, 232, 240), 1)
		gpFillRoundRect(g, fr.left+1, fr.top+1, fw-2, hdrH-1, a.s(9), argb(255, 248, 250, 252))
		gpFillRoundRect(g, fr.left+1, fr.top+hdrH-a.s(6), fw-2, a.s(6), 0, argb(255, 248, 250, 252))
		gpFillRoundRect(g, fr.left+1, fr.top+hdrH-1, fw-2, 1, 0, argb(255, 226, 232, 240))

		colTimeW := a.s(165)
		colSizeW := a.s(100)
		colNameX := fr.left + a.s(14)
		colSizeX := fr.right - colTimeW - colSizeW - a.s(12)
		colTimeX := fr.right - colTimeW - a.s(10)

		hdrTop, hdrBot := fr.top, fr.top+hdrH
		a.drawTextGDI(hdc, "文件名", rect{colNameX, hdrTop, colSizeX - a.s(8), hdrBot}, a.fontSm, colTextMuted, dtVCenter|dtSingleLine|dtNoPrefix)
		a.drawTextGDI(hdc, "大小", rect{colSizeX, hdrTop, colTimeX - a.s(8), hdrBot}, a.fontSm, colTextMuted, dtVCenter|dtSingleLine|dtNoPrefix)
		a.drawTextGDI(hdc, "修改时间", rect{colTimeX, hdrTop, fr.right - a.s(14), hdrBot}, a.fontSm, colTextMuted, dtVCenter|dtSingleLine|dtNoPrefix)

		bodyTop := fr.top + hdrH
		bodyBot := fr.bottom - a.s(2)

		if len(a.files) == 0 {
			a.drawTextGDI(hdc, "暂无共享文件 — 直接拖入文件或文件夹，或点击右上角「+ 添加文件」",
				rect{fr.left + a.s(16), bodyTop, fr.right - a.s(16), bodyBot}, a.fontUI, colTextMuted, dtCenter|dtVCenter|dtSingleLine|dtNoPrefix)
		} else {
			rowH := a.fileRowHeight()
			startIdx := int(a.fileScrollY / rowH)
			if startIdx < 0 {
				startIdx = 0
			}
			for i := startIdx; i < len(a.files); i++ {
				ry := bodyTop + int32(i)*rowH - a.fileScrollY
				if ry >= bodyBot {
					break
				}
				if ry+rowH <= bodyTop {
					continue
				}
				it := a.files[i]
				sel := a.selectedFiles != nil && a.selectedFiles[i]
				hov := !a.marqueeActive && !a.fileDragActive && !a.ctxOpen && i == a.hoverFileIdx
				isDropTarget := a.fileDragActive && i == a.dropTargetRow

				rTop := ry + a.s(2)
				rBot := ry + rowH - a.s(2)
				if rTop < bodyTop {
					rTop = bodyTop
				}
				if rBot > bodyBot {
					rBot = bodyBot
				}
				if rBot <= rTop {
					continue
				}
				if isDropTarget {
					gpDrawRoundBorderBox(g, rect{fr.left + a.s(6), rTop, fr.right - a.s(10), rBot}, a.s(8), argb(255, 219, 234, 254), argb(255, 37, 99, 235), 2)
				} else if sel {
					gpFillRoundRect(g, fr.left+a.s(6), rTop, fw-a.s(16), rBot-rTop, a.s(8), argb(255, 239, 246, 255))
					gpFillRoundRect(g, fr.left+a.s(6), rTop+a.s(5), a.s(3), (rBot-rTop)-a.s(10), a.s(2), argb(255, 37, 99, 235))
				} else if hov {
					gpFillRoundRect(g, fr.left+a.s(6), rTop, fw-a.s(16), rBot-rTop, a.s(8), argb(255, 248, 250, 252))
				}

				if i < len(a.files)-1 && !sel && !isDropTarget && ry+rowH <= bodyBot {
					gpFillRoundRect(g, fr.left+a.s(14), ry+rowH-1, fw-a.s(28), 1, 0, argb(255, 241, 245, 249))
				}

				if ry >= bodyTop-a.s(4) && ry+rowH <= bodyBot+a.s(4) {
					badgeCol, badgeTxt := fileBadgeColor(it.Name, it.IsDir)
					bx := fr.left + a.s(15)
					bw := a.s(34)
					bh := a.s(20)
					by := ry + (rowH-bh)/2
					gpFillRoundRect(g, bx, by, bw, bh, a.s(6), badgeCol)
					a.drawTextGDI(hdc, badgeTxt, rect{bx, by, bx + bw, by + bh}, a.fontBadge, colCardBG, dtCenter|dtVCenter|dtSingleLine|dtNoPrefix)

					nameCol := uint32(colTextMain)
					nameFont := a.fontUI
					if sel || isDropTarget {
						nameCol = colPrimary
						nameFont = a.fontBold
					}
					a.drawTextGDI(hdc, it.Name, rect{bx + bw + a.s(10), ry, colSizeX - a.s(10), ry + rowH}, nameFont, nameCol, dtVCenter|dtSingleLine|dtNoPrefix|dtEndEllipsis)
					a.drawTextGDI(hdc, fmtSizeWin(it.Size, it.IsDir), rect{colSizeX, ry, colTimeX - a.s(8), ry + rowH}, a.fontSm, colTextMuted, dtVCenter|dtSingleLine|dtNoPrefix)
					a.drawTextGDI(hdc, it.MTime, rect{colTimeX, ry, fr.right - a.s(16), ry + rowH}, a.fontSm, colTextMuted, dtVCenter|dtSingleLine|dtNoPrefix)
				}
			}

			if vis, _, _, _, _, thumbY, thumbH := a.fileScrollbarGeom(); vis {
				thumbCol := argb(140, 148, 163, 184)
				if a.dragMode == 2 {
					thumbCol = argb(220, 59, 130, 246)
				}
				gpFillRoundRect(g, fr.right-a.s(7), thumbY+a.s(2), a.s(4), thumbH-a.s(4), a.s(2), thumbCol)
			}
		}

		// Native Win11 translucent blue marquee selection box
		if a.marqueeActive {
			startClientY := bodyTop + a.dragStartContY - a.fileScrollY
			x1, x2 := a.dragStartX, a.dragCurX
			if x1 > x2 {
				x1, x2 = x2, x1
			}
			y1, y2 := startClientY, a.dragCurY
			if y1 > y2 {
				y1, y2 = y2, y1
			}
			if x1 < fr.left+2 {
				x1 = fr.left + 2
			}
			if x2 > fr.right-2 {
				x2 = fr.right - 2
			}
			if y1 < bodyTop {
				y1 = bodyTop
			}
			if y2 > bodyBot {
				y2 = bodyBot
			}
			mw := x2 - x1
			mh := y2 - y1
			if mw > 1 && mh > 1 {
				gpFillRectI(g, x1, y1, mw, mh, argb(46, 37, 99, 235))
				bdr := argb(215, 37, 99, 235)
				gpFillRectI(g, x1, y1, mw, 1, bdr)
				gpFillRectI(g, x1, y2-1, mw, 1, bdr)
				gpFillRectI(g, x1, y1, 1, mh, bdr)
				gpFillRectI(g, x2-1, y1, 1, mh, bdr)
			}
		}
	}

	// === 2. Modern Notes Sidebar List ===
	nr := a.noteListRect
	if nr.right > nr.left && nr.bottom > nr.top && rectsOverlap(nr, rcPaint) {
		nw := nr.right - nr.left
		gpDrawRoundBorderBox(g, nr, a.s(10), argb(255, 248, 250, 252), argb(255, 226, 232, 240), 1)
		bodyTop := nr.top + a.s(4)
		bodyBot := nr.bottom - a.s(4)

		if len(a.notes) == 0 {
			a.drawTextGDI(hdc, "暂无便签", rect{nr.left + a.s(8), bodyTop, nr.right - a.s(8), bodyBot}, a.fontSm, colTextMuted, dtCenter|dtVCenter|dtSingleLine|dtNoPrefix)
		} else {
			rowH := a.noteRowHeight()
			startIdx := int(a.noteScrollY / rowH)
			if startIdx < 0 {
				startIdx = 0
			}
			for i := startIdx; i < len(a.notes); i++ {
				ry := bodyTop + int32(i)*rowH - a.noteScrollY
				if ry >= bodyBot {
					break
				}
				if ry+rowH <= bodyTop {
					continue
				}
				n := a.notes[i]
				sel := n.ID == a.selectedNote
				hov := !a.ctxOpen && i == a.hoverNoteIdx

				rTop := ry + a.s(2)
				rBot := ry + rowH - a.s(2)
				if rTop < bodyTop {
					rTop = bodyTop
				}
				if rBot > bodyBot {
					rBot = bodyBot
				}
				if rBot <= rTop {
					continue
				}

				if sel {
					gpDrawRoundBorderBox(g, rect{nr.left + a.s(5), rTop, nr.right - a.s(9), rBot}, a.s(8), argb(255, 255, 255, 255), argb(255, 191, 219, 254), 1)
					gpFillRoundRect(g, nr.left+a.s(6), rTop+a.s(7), a.s(3), (rBot-rTop)-a.s(14), a.s(2), argb(255, 37, 99, 235))
				} else if hov {
					gpFillRoundRect(g, nr.left+a.s(5), rTop, nw-a.s(14), rBot-rTop, a.s(8), argb(255, 255, 255, 255))
				}

				if ry >= bodyTop-a.s(4) && ry+rowH <= bodyBot+a.s(4) {
					ttl := strings.TrimSpace(n.Title)
					if ttl == "" {
						ttl = "未命名便签"
					}
					prev := strings.TrimSpace(strings.ReplaceAll(strings.ReplaceAll(n.Content, "\r\n", " "), "\n", " "))
					if prev == "" {
						prev = "（空便签）"
					}
					tCol := uint32(colTextMain)
					if sel {
						tCol = colPrimary
					}
					a.drawTextGDI(hdc, ttl, rect{nr.left + a.s(15), ry + a.s(5), nr.right - a.s(14), ry + a.s(24)}, a.fontBold, tCol, dtVCenter|dtSingleLine|dtNoPrefix|dtEndEllipsis)
					a.drawTextGDI(hdc, prev, rect{nr.left + a.s(15), ry + a.s(24), nr.right - a.s(14), ry + rowH - a.s(4)}, a.fontSm, colTextMuted, dtVCenter|dtSingleLine|dtNoPrefix|dtEndEllipsis)
				}
			}

			if vis, _, _, _, _, thumbY, thumbH := a.noteScrollbarGeom(); vis {
				thumbCol := argb(140, 148, 163, 184)
				if a.dragMode == 3 {
					thumbCol = argb(220, 59, 130, 246)
				}
				gpFillRoundRect(g, nr.right-a.s(7), thumbY+a.s(2), a.s(4), thumbH-a.s(4), a.s(2), thumbCol)
			}
		}
	}
}

// paintOverlayUI draws floating Win11-style drag ghost pills and modern rounded context menus ABOVE all controls.
func (a *nativeApp) paintOverlayUI(hdc uintptr, g uintptr, rcPaint rect) {
	if a.activeTab != 1 || g == 0 {
		return
	}

	// 1. Floating file drag-to-move ghost pill & UpDir drop ring
	if a.fileDragActive {
		if a.dropTargetUp {
			ur := a.upDirBtnRect()
			if ur.right > ur.left {
				gpDrawRoundBorderBox(g, rect{ur.left - a.s(2), ur.top - a.s(2), ur.right + a.s(2), ur.bottom + a.s(2)}, a.s(10), argb(40, 37, 99, 235), argb(255, 37, 99, 235), 2)
			}
		}
		cnt := len(a.selectedFiles)
		if cnt < 1 {
			cnt = 1
		}
		label := fmt.Sprintf("拖动 %d 个项目", cnt)
		if cnt == 1 && a.dragHitRow >= 0 && a.dragHitRow < len(a.files) {
			label = a.files[a.dragHitRow].Name
		}
		if a.dropTargetRow >= 0 && a.dropTargetRow < len(a.files) {
			label = fmt.Sprintf("移动到「%s」", a.files[a.dropTargetRow].Name)
		} else if a.dropTargetUp {
			label = "移动到上级目录"
		}
		pw := a.s(188)
		ph := a.s(32)
		px := a.dragCurX + a.s(14)
		py := a.dragCurY + a.s(12)
		if px+pw > a.card1Rect.right-a.s(6) {
			px = a.dragCurX - pw - a.s(10)
		}
		if py+ph > a.card1Rect.bottom-a.s(4) {
			py = a.dragCurY - ph - a.s(8)
		}
		pill := rect{left: px, top: py, right: px + pw, bottom: py + ph}
		gpDrawSoftShadow(g, pill, a.s(10), a.s(6), a.s(3), 26)
		fillCol := argb(242, 255, 255, 255)
		bdrCol := argb(255, 191, 219, 254)
		txtCol := uint32(colTextMain)
		if a.dropTargetRow >= 0 || a.dropTargetUp {
			fillCol = argb(248, 37, 99, 235)
			bdrCol = argb(255, 29, 78, 216)
			txtCol = colCardBG
		}
		gpDrawRoundBorderBox(g, pill, a.s(10), fillCol, bdrCol, 1)
		a.drawTextGDI(hdc, label, rect{px + a.s(12), py, px + pw - a.s(12), py + ph}, a.fontBold, txtCol, dtVCenter|dtSingleLine|dtNoPrefix|dtEndEllipsis)
	}

	// 2. Modern Win11-style floating rounded context menu
	if a.ctxOpen && a.ctxRect.right > a.ctxRect.left {
		cr := a.ctxRect
		gpDrawSoftShadow(g, cr, a.s(12), a.s(10), a.s(4), 34)
		gpDrawRoundBorderBox(g, cr, a.s(12), argb(255, 255, 255, 255), argb(255, 226, 232, 240), 1)

		cy := cr.top + a.s(6)
		itemH := a.s(32)
		sepH := a.s(9)
		for i, it := range a.ctxItems {
			if it.isSep {
				gpFillRectI(g, cr.left+a.s(12), cy+sepH/2, (cr.right-cr.left)-a.s(24), 1, argb(255, 241, 245, 249))
				cy += sepH
				continue
			}
			hovered := i == a.ctxHoverIdx && !it.disabled
			if hovered {
				hFill := argb(255, 239, 246, 255)
				if it.danger {
					hFill = argb(255, 254, 242, 242)
				}
				gpFillRoundRect(g, cr.left+a.s(6), cy+a.s(1), (cr.right-cr.left)-a.s(12), itemH-a.s(2), a.s(7), hFill)
			}
			txtCol := uint32(colTextMain)
			f := a.fontUI
			if it.disabled {
				txtCol = colTextMuted
				f = a.fontSm
			} else if it.danger {
				txtCol = colDangerTxt
				if hovered {
					f = a.fontBold
				}
			} else if hovered {
				txtCol = colPrimary
				f = a.fontBold
			}
			a.drawTextGDI(hdc, it.label, rect{cr.left + a.s(16), cy, cr.right - a.s(62), cy + itemH}, f, txtCol, dtVCenter|dtSingleLine|dtNoPrefix|dtEndEllipsis)
			if it.shortcut != "" {
				a.drawTextGDI(hdc, it.shortcut, rect{cr.right - a.s(66), cy, cr.right - a.s(16), cy + itemH}, a.fontSm, colTextMuted, dtRight|dtVCenter|dtSingleLine|dtNoPrefix)
			}
			cy += itemH
		}
	}
}
