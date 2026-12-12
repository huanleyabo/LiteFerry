//go:build windows

package main

import (
	"fmt"
	"os"
	"path/filepath"
	"strings"
	"syscall"
	"time"
	"unsafe"
)

var (
	user32   = syscall.NewLazyDLL("user32.dll")
	gdi32    = syscall.NewLazyDLL("gdi32.dll")
	shell32  = syscall.NewLazyDLL("shell32.dll")
	kernel32 = syscall.NewLazyDLL("kernel32.dll")
	comctl32 = syscall.NewLazyDLL("comctl32.dll")
	comdlg32 = syscall.NewLazyDLL("comdlg32.dll")

	procSetProcessDPIAware = user32.NewProc("SetProcessDPIAware")
	procRegisterClassExW   = user32.NewProc("RegisterClassExW")
	procCreateWindowExW    = user32.NewProc("CreateWindowExW")
	procDefWindowProcW     = user32.NewProc("DefWindowProcW")
	procGetMessageW        = user32.NewProc("GetMessageW")
	procTranslateMessage   = user32.NewProc("TranslateMessage")
	procDispatchMessageW   = user32.NewProc("DispatchMessageW")
	procPostQuitMessage    = user32.NewProc("PostQuitMessage")
	procDestroyWindow      = user32.NewProc("DestroyWindow")
	procShowWindow         = user32.NewProc("ShowWindow")
	procUpdateWindow       = user32.NewProc("UpdateWindow")
	procMoveWindow         = user32.NewProc("MoveWindow")
	procGetClientRect      = user32.NewProc("GetClientRect")
	procGetSystemMetrics   = user32.NewProc("GetSystemMetrics")
	procSendMessageW       = user32.NewProc("SendMessageW")
	procPostMessageW       = user32.NewProc("PostMessageW")
	procSetWindowTextW     = user32.NewProc("SetWindowTextW")
	procGetWindowTextW     = user32.NewProc("GetWindowTextW")
	procGetWindowTextLenW  = user32.NewProc("GetWindowTextLengthW")
	procEnableWindow       = user32.NewProc("EnableWindow")
	procInvalidateRect     = user32.NewProc("InvalidateRect")
	procBeginPaint         = user32.NewProc("BeginPaint")
	procEndPaint           = user32.NewProc("EndPaint")
	procFillRect           = user32.NewProc("FillRect")
	procDrawTextW          = user32.NewProc("DrawTextW")
	procSetTimer           = user32.NewProc("SetTimer")
	procKillTimer          = user32.NewProc("KillTimer")
	procMessageBoxW        = user32.NewProc("MessageBoxW")
	procLoadIconW          = user32.NewProc("LoadIconW")
	procLoadCursorW        = user32.NewProc("LoadCursorW")
	procCreatePopupMenu    = user32.NewProc("CreatePopupMenu")
	procAppendMenuW        = user32.NewProc("AppendMenuW")
	procTrackPopupMenu     = user32.NewProc("TrackPopupMenu")
	procDestroyMenu        = user32.NewProc("DestroyMenu")
	procGetCursorPos       = user32.NewProc("GetCursorPos")
	procSetForegroundWnd   = user32.NewProc("SetForegroundWindow")
	procOpenClipboard      = user32.NewProc("OpenClipboard")
	procEmptyClipboard     = user32.NewProc("EmptyClipboard")
	procSetClipboardData   = user32.NewProc("SetClipboardData")
	procCloseClipboard     = user32.NewProc("CloseClipboard")
	procGetDC              = user32.NewProc("GetDC")
	procReleaseDC          = user32.NewProc("ReleaseDC")
	procGetFocus           = user32.NewProc("GetFocus")

	procCreateFontW      = gdi32.NewProc("CreateFontW")
	procCreateSolidBrush = gdi32.NewProc("CreateSolidBrush")
	procCreatePen        = gdi32.NewProc("CreatePen")
	procSelectObject     = gdi32.NewProc("SelectObject")
	procRoundRect        = gdi32.NewProc("RoundRect")
	procDeleteObject     = gdi32.NewProc("DeleteObject")
	procSetBkMode        = gdi32.NewProc("SetBkMode")
	procSetTextColor     = gdi32.NewProc("SetTextColor")
	procSetBkColor       = gdi32.NewProc("SetBkColor")
	procGetDeviceCaps    = gdi32.NewProc("GetDeviceCaps")

	procShellNotifyIconW = shell32.NewProc("Shell_NotifyIconW")
	procShellExecuteW    = shell32.NewProc("ShellExecuteW")
	procDragAcceptFiles  = shell32.NewProc("DragAcceptFiles")
	procDragQueryFileW   = shell32.NewProc("DragQueryFileW")
	procDragFinish       = shell32.NewProc("DragFinish")

	procGetModuleHandleW = kernel32.NewProc("GetModuleHandleW")
	procGlobalAlloc      = kernel32.NewProc("GlobalAlloc")
	procGlobalLock       = kernel32.NewProc("GlobalLock")
	procGlobalUnlock     = kernel32.NewProc("GlobalUnlock")

	procInitCommonControlsEx = comctl32.NewProc("InitCommonControlsEx")
	procGetOpenFileNameW     = comdlg32.NewProc("GetOpenFileNameW")
)

const (
	wmCreate         = 0x0001
	wmDestroy        = 0x0002
	wmSize           = 0x0005
	wmPaint          = 0x000F
	wmClose          = 0x0010
	wmDrawItem       = 0x002B
	wmSetFont        = 0x0030
	wmNotify         = 0x004E
	wmCommand        = 0x0111
	wmTimer          = 0x0113
	wmCtlColorEdit   = 0x0133
	wmCtlColorBtn    = 0x0135
	wmCtlColorStatic = 0x0138
	csHRedraw        = 0x0002
	csVRedraw        = 0x0001
	enSetFocus       = 0x0100
	enKillFocus      = 0x0200
	opaqueBk         = 2
	logPixelsX       = 88
	wmDropFiles      = 0x0233
	wmApp            = 0x8000
	wmTrayIcon       = wmApp + 1
	wmBgSync         = wmApp + 2

	wmLButtonUp  = 0x0202
	wmLButtonDbl = 0x0203
	wmRButtonUp  = 0x0205

	wsOverlappedWindow = 0x00CF0000
	wsVisible          = 0x10000000
	wsChild            = 0x40000000
	wsTabStop          = 0x00010000
	wsBorder           = 0x00800000
	wsVScroll          = 0x00200000
	wsClipChildren     = 0x02000000

	esMultiline   = 0x0004
	esAutoHScroll = 0x0080
	esAutoVScroll = 0x0040
	esReadOnly    = 0x0800
	esWantReturn  = 0x1000
	emSetSel      = 0x00B1
	emSetCue      = 0x1501
	wmKeyDown     = 0x0100
	vkBack        = 0x08
	vkDelete      = 0x2E
	vkF5          = 0x74

	bsAutoCheckBox = 0x00000003
	bsOwnerDraw    = 0x0000000B
	bmGetCheck     = 0x00F0
	bmSetCheck     = 0x00F1
	bstChecked     = 1

	odsSelected = 0x0001
	odsDisabled = 0x0004

	dtCenter     = 0x0001
	dtVCenter    = 0x0004
	dtSingleLine = 0x0020
	dtNoPrefix    = 0x0800
	dtEndEllipsis = 0x8000

	psSolid = 0

	lbsNotify           = 0x0001
	lbsNoIntegralHeight = 0x0100
	lbAddString         = 0x0180
	lbResetContent      = 0x0184
	lbGetCurSel         = 0x0188
	lbSetCurSel         = 0x0186
	lbnSelChange        = 1

	lvsReport        = 0x0001
	lvsShowSelAlways = 0x0008
	lvmFirst         = 0x1000
	lvmDeleteAll     = lvmFirst + 9
	lvmGetNextItem   = lvmFirst + 12
	lvmSetExtStyle   = lvmFirst + 54
	lvmInsertItemW   = lvmFirst + 77
	lvmInsertColumnW = lvmFirst + 97
	lvmSetItemTextW  = lvmFirst + 116
	lvniSelected     = 0x0002
	lvsExFullRowSel  = 0x00000020
	lvsExDoubleBuf   = 0x00010000
	lvcfFmt          = 0x0001
	lvcfWidth        = 0x0002
	lvcfText         = 0x0004
	lvifText         = 0x0001
	nmDblClk         = ^uint32(2)

	swHide    = 0
	swShow    = 5
	swRestore = 9

	nimAdd         = 0x00000000
	nimDelete      = 0x00000002
	nifMessage     = 0x00000001
	nifIcon        = 0x00000002
	nifTip         = 0x00000004
	mfString       = 0x00000000
	mfSeparator    = 0x00000800
	tpmLeftAlign   = 0x0000
	tpmBottomAlign = 0x0020
	cfUnicodeText  = 13
	gmemMoveable   = 0x0002

	mbOK          = 0x00000000
	mbYesNo       = 0x00000004
	mbIconInfo    = 0x00000040
	mbIconWarn    = 0x00000030
	idYes         = 6
	idcArrow      = 32512
	smCxScreen    = 0
	smCyScreen    = 1
	transparentBk = 1

	ofnAllowMultiSelect = 0x00000200
	ofnExplorer         = 0x00080000
	ofnFileMustExist    = 0x00001000
	ofnPathMustExist    = 0x00000800

	timerRefreshID = 1

	// Control IDs
	idBtnCopyURL     = 2001
	idBtnOpenWeb     = 2002
	idBtnToggleShare = 2003
	idBtnCleanCache  = 2004
	idBtnOpenFolder  = 2005
	idTabHome        = 2006
	idTabWork        = 2007
	idTabSettings    = 2008

	idChkUpload      = 2010
	idChkDelete      = 2011
	idChkWebSettings = 2012
	idBtnSaveCfg     = 2013

	idBtnAddFiles = 2020
	idBtnUpDir    = 2021
	idBtnRefresh  = 2022
	idBtnDelFiles = 2023
	idListFiles   = 2024

	idListNotes   = 2030
	idBtnNewNote  = 2031
	idBtnSaveNote = 2032
	idBtnCopyNote = 2033
	idBtnDelNote    = 2034
	idEditURL       = 2040
	idEditNoteTtl   = 2041
	idEditNoteBody  = 2042
	idEditSiteTitle = 2043
	idEditAnn       = 2044

	cmdTrayShow   = 3001
	cmdTrayFolder = 3002
	cmdTrayCopy   = 3003
	cmdTrayExit   = 3009
)

// BGR COLORREF helpers (Win32 uses 0x00BBGGRR)
const (
	colCanvasBG   = 0x00F7F5F5 // #F5F5F7 soft Apple-like light gray
	colCardBG     = 0x00FFFFFF // #FFFFFF pure white
	colBorder     = 0x00E7E4E4 // #E4E4E7 subtle hairline border
	colTextMain   = 0x001B1818 // #18181B crisp charcoal
	colTextMuted  = 0x007A7171 // #71717A muted secondary
	colPrimary    = 0x00EB6325 // #2563EB clean cobalt blue
	colPrimaryPrs = 0x00D84E1D // #1D4ED8 pressed blue
	colSoftBG     = 0x00F5F4F4 // #F4F4F5 soft button fill
	colSoftPrs    = 0x00E7E4E4 // #E4E4E7 pressed soft button
	colDangerBG   = 0x00F2F2FE // #FEF2F2 soft red tint
	colDangerBdr  = 0x00CACAFE // #FECACA red hairline
	colDangerTxt  = 0x002626DC // #DC2626 clean red
	colGreenTxt   = 0x004A8015 // #15803D running green
	colDisabledBG = 0x00FAFAFA // #FAFAFA
	colDisabledTx = 0x00A8A1A1 // #A1A1AA
	colInputRO    = 0x00FBF9F8 // #F8F9FB soft readonly input fill
	colInputBdr   = 0x00DBD6D4 // #D4D6DB refined input border
)

type wndClassExW struct {
	cbSize        uint32
	style         uint32
	lpfnWndProc   uintptr
	cbClsExtra    int32
	cbWndExtra    int32
	hInstance     uintptr
	hIcon         uintptr
	hCursor       uintptr
	hbrBackground uintptr
	lpszMenuName  *uint16
	lpszClassName *uint16
	hIconSm       uintptr
}

type rect struct{ left, top, right, bottom int32 }
type point struct{ x, y int32 }

type msgStruct struct {
	hwnd    uintptr
	message uint32
	wParam  uintptr
	lParam  uintptr
	time    uint32
	pt      point
}

type paintStruct struct {
	hdc         uintptr
	fErase      int32
	rcPaint     rect
	fRestore    int32
	fIncUpdate  int32
	rgbReserved [32]byte
}

type drawItemStruct struct {
	ctlType    uint32
	ctlID      uint32
	itemID     uint32
	itemAction uint32
	itemState  uint32
	hwndItem   uintptr
	hdc        uintptr
	rcItem     rect
	itemData   uintptr
}

type notifyIconDataW struct {
	cbSize           uint32
	hWnd             uintptr
	uID              uint32
	uFlags           uint32
	uCallbackMessage uint32
	hIcon            uintptr
	szTip            [128]uint16
	dwState          uint32
	dwStateMask      uint32
	szInfo           [256]uint16
	uVersion         uint32
	szInfoTitle      [64]uint16
	dwInfoFlags      uint32
}

type initCommonControlsExStruct struct {
	dwSize uint32
	dwICC  uint32
}

type lvColumnW struct {
	mask       uint32
	fmt        int32
	cx         int32
	pszText    *uint16
	cchTextMax int32
	iSubItem   int32
	iImage     int32
	iOrder     int32
}

type lvItemW struct {
	mask       uint32
	iItem      int32
	iSubItem   int32
	state      uint32
	stateMask  uint32
	pszText    *uint16
	cchTextMax int32
	iImage     int32
	lParam     uintptr
	iIndent    int32
	iGroupId   int32
	cColumns   uint32
	puColumns  *uint32
}

type nmhdr struct {
	hwndFrom uintptr
	idFrom   uintptr
	code     uint32
}

type openFileNameW struct {
	lStructSize       uint32
	hwndOwner         uintptr
	hInstance         uintptr
	lpstrFilter       *uint16
	lpstrCustomFilter *uint16
	nMaxCustFilter    uint32
	nFilterIndex      uint32
	lpstrFile         *uint16
	nMaxFile          uint32
	lpstrFileTitle    *uint16
	nMaxFileTitle     uint32
	lpstrInitialDir   *uint16
	lpstrTitle        *uint16
	flags             uint32
	nFileOffset       uint16
	nFileExtension    uint16
	lpstrDefExt       *uint16
	lCustData         uintptr
	lpfnHook          uintptr
	lpTemplateName    *uint16
	pvReserved        unsafe.Pointer
	dwReserved        uint32
	flagsEx           uint32
}

type btnStyle int

const (
	btnPrimary btnStyle = iota
	btnSoft
	btnDanger
	btnTab
)

type inputShell struct {
	hwnd     uintptr
	rc       rect
	readOnly bool
	focusT   float64
}

type nativeApp struct {
	dpi int32
	srv     *AppServer
	hInst   uintptr
	hwnd    uintptr
	trayNID notifyIconDataW

	// GDI resources
	brCanvas  uintptr
	brCard    uintptr
	brSoft    uintptr
	brInputRO uintptr
	brQR      uintptr
	brBorder  uintptr
	penBorder uintptr
	fontBrand uintptr
	fontHead  uintptr
	fontUI    uintptr
	fontBold  uintptr
	fontSm    uintptr
	fontBadge uintptr

	btnStyles     map[uint32]btnStyle
	cBtns         []canvasBtn
	hoverBtnIdx   int
	pressBtnIdx   int
	trackingMouse bool
	tabPillPos    float64
	pulsePhase    float64
	pulseTick     int
	lastAnimTime  time.Time
	hCursorHand   uintptr
	backDC        uintptr
	backBmp       uintptr
	staticDC      uintptr
	staticBmp     uintptr
	bufW          int32
	bufH          int32
	staticDirty   bool
	animActive    bool
	tabPillDC     uintptr
	tabPillBmp    uintptr
	tabPillW      int32
	tabPillH      int32

	// Top header bar
	lblTitle   uintptr
	lblStatus  uintptr
	btnTabHome uintptr
	btnTabWork uintptr
	btnTabSet  uintptr
	activeTab  int

	// Tab 0: Home (2 crisp white cards)
	lblQRTitle    uintptr
	lblQRHint     uintptr
	lblConnTitle  uintptr
	lblURLLabel   uintptr
	editURL       uintptr
	btnCopyURL    uintptr
	btnOpenWeb    uintptr
	btnToggle     uintptr
	lblDirInfo    uintptr
	btnOpenFolder uintptr
	btnClean      uintptr

	// Tab 1: Files & Notes (2 crisp white cards stacked)
	lblFilesHead uintptr
	btnAddFiles  uintptr
	btnUpDir     uintptr
	btnRefresh   uintptr
	btnDelFiles  uintptr
	listFiles    uintptr

	lblNotesHead uintptr
	btnNewNote   uintptr
	btnSaveNote  uintptr
	btnCopyNote  uintptr
	btnDelNote   uintptr
	listNotes    uintptr
	editNoteTtl  uintptr
	editNoteBody uintptr

	// Tab 2: Settings (1 crisp white card)
	lblSetHead     uintptr
	chkUpload      uintptr
	chkDelete      uintptr
	chkWebSettings uintptr
	lblSiteTitle   uintptr
	editSiteTitle  uintptr
	lblAnn         uintptr
	editAnn        uintptr
	btnSaveCfg     uintptr

	// State & painted card geometry
	currentRelDir string
	files         []FileEntry
	notes         []NoteItem
	selectedNote  string
	lastFilesSig  string
	lastNotesVer  int64
	lastOnline    int
	qrMatrix      [][]bool
	qrURL         string

	headerRect rect
	tabBarRect rect
	card1Rect  rect
	card2Rect  rect
	qrBoxRect     rect
	fileAreaRect  rect
	noteListRect  rect
	fileScrollY   int32
	noteScrollY   int32
	hoverFileIdx  int
	hoverNoteIdx  int
	selectedFiles  map[int]bool
	lastFileAnchor int
	dragMode       int
	marqueeActive  bool
	dragStartX     int32
	dragStartY     int32
	dragStartContY int32
	dragCurX       int32
	dragCurY       int32
	dragHitRow     int
	dragCtrlInit   bool
	dragBaseSel    map[int]bool
	scrollDragOff   int32
	fileDragActive  bool
	dropTargetRow   int
	dropTargetUp    bool
	dragDeferSelect bool
	ctxOpen         bool
	ctxRect         rect
	ctxItems        []ctxMenuItem
	ctxHoverIdx     int
	ctxSelIdxs      []int
	inputShells     []inputShell
	listShells     []rect
}

var app *nativeApp

func utf16Ptr(s string) *uint16 {
	p, _ := syscall.UTF16PtrFromString(s)
	return p
}

func setText(hwnd uintptr, s string) {
	if hwnd != 0 {
		procSetWindowTextW.Call(hwnd, uintptr(unsafe.Pointer(utf16Ptr(s))))
	}
}

func getText(hwnd uintptr) string {
	if hwnd == 0 {
		return ""
	}
	n, _, _ := procGetWindowTextLenW.Call(hwnd)
	if n == 0 {
		return ""
	}
	buf := make([]uint16, n+1)
	procGetWindowTextW.Call(hwnd, uintptr(unsafe.Pointer(&buf[0])), n+1)
	return syscall.UTF16ToString(buf)
}

func isChecked(hwnd uintptr) bool {
	r, _, _ := procSendMessageW.Call(hwnd, bmGetCheck, 0, 0)
	return r == bstChecked
}

func setChecked(hwnd uintptr, on bool) {
	v := uintptr(0)
	if on {
		v = bstChecked
	}
	procSendMessageW.Call(hwnd, bmSetCheck, v, 0)
}

func showCtrl(h uintptr, vis bool) {
	if h == 0 {
		return
	}
	if vis {
		procShowWindow.Call(h, swShow)
	} else {
		procShowWindow.Call(h, swHide)
	}
}

func setFont(hwnd, font uintptr) {
	if hwnd != 0 && font != 0 {
		procSendMessageW.Call(hwnd, wmSetFont, font, 1)
	}
}

func createCtrl(exStyle uint32, class, text string, style uint32, parent uintptr, id uintptr, font uintptr) uintptr {
	h, _, _ := procCreateWindowExW.Call(
		uintptr(exStyle),
		uintptr(unsafe.Pointer(utf16Ptr(class))),
		uintptr(unsafe.Pointer(utf16Ptr(text))),
		uintptr(style),
		0, 0, 10, 10,
		parent,
		id,
		app.hInst,
		0,
	)
	setFont(h, font)
	return h
}

func (a *nativeApp) createBtn(text string, id uint32, st btnStyle, visible bool) uintptr {
	a.btnStyles[id] = st
	flags := uint32(wsChild | wsTabStop | bsOwnerDraw)
	if visible {
		flags |= wsVisible
	}
	f := a.fontUI
	if st == btnPrimary {
		f = a.fontBold
	}
	return createCtrl(0, "BUTTON", text, flags, a.hwnd, uintptr(id), f)
}

func OpenInDefaultBrowser(url string) { OpenInBrowser(url) }

func OpenInBrowser(url string) {
	procShellExecuteW.Call(0, uintptr(unsafe.Pointer(utf16Ptr("open"))), uintptr(unsafe.Pointer(utf16Ptr(url))), 0, 0, swShow)
}

func OpenFolderInExplorer(dir string) {
	abs, _ := filepath.Abs(dir)
	procShellExecuteW.Call(0, uintptr(unsafe.Pointer(utf16Ptr("open"))), uintptr(unsafe.Pointer(utf16Ptr(abs))), 0, 0, swShow)
}

func copyToClipboard(text string) {
	u16, err := syscall.UTF16FromString(text)
	if err != nil {
		return
	}
	size := uintptr(len(u16) * 2)
	hMem, _, _ := procGlobalAlloc.Call(gmemMoveable, size)
	if hMem == 0 {
		return
	}
	ptr, _, _ := procGlobalLock.Call(hMem)
	if ptr == 0 {
		return
	}
	dst := unsafe.Slice((*uint16)(unsafe.Pointer(ptr)), len(u16))
	copy(dst, u16)
	procGlobalUnlock.Call(hMem)
	if r, _, _ := procOpenClipboard.Call(0); r != 0 {
		procEmptyClipboard.Call()
		procSetClipboardData.Call(cfUnicodeText, hMem)
		procCloseClipboard.Call()
	}
}

func showMsg(title, msg string, flags uint32) int {
	var owner uintptr
	if app != nil {
		owner = app.hwnd
	}
	r, _, _ := procMessageBoxW.Call(owner, uintptr(unsafe.Pointer(utf16Ptr(msg))), uintptr(unsafe.Pointer(utf16Ptr(title))), uintptr(flags))
	return int(r)
}

func fmtSizeWin(sz *int64, isDir bool) string {
	if isDir {
		return "文件夹"
	}
	if sz == nil {
		return "-"
	}
	v := float64(*sz)
	units := []string{"B", "KB", "MB", "GB"}
	u := 0
	for v >= 1024 && u < len(units)-1 {
		v /= 1024
		u++
	}
	if u == 0 {
		return fmt.Sprintf("%d B", *sz)
	}
	return fmt.Sprintf("%.1f %s", v, units[u])
}

func (a *nativeApp) s(px int32) int32 {
	if a == nil || a.dpi <= 96 {
		return px
	}
	return (px*a.dpi + 48) / 96
}

func drawRoundBoxW(hdc uintptr, rc rect, radius int32, fillCol, borderCol uint32, penWidth int32) {
	br, _, _ := procCreateSolidBrush.Call(uintptr(fillCol))
	pen, _, _ := procCreatePen.Call(psSolid, uintptr(penWidth), uintptr(borderCol))
	oldBr, _, _ := procSelectObject.Call(hdc, br)
	oldPen, _, _ := procSelectObject.Call(hdc, pen)
	procRoundRect.Call(hdc, uintptr(rc.left), uintptr(rc.top), uintptr(rc.right), uintptr(rc.bottom), uintptr(radius), uintptr(radius))
	procSelectObject.Call(hdc, oldBr)
	procSelectObject.Call(hdc, oldPen)
	procDeleteObject.Call(br)
	procDeleteObject.Call(pen)
}

func drawRoundBox(hdc uintptr, rc rect, radius int32, fillCol, borderCol uint32) {
	drawRoundBoxW(hdc, rc, radius, fillCol, borderCol, 1)
}

func (a *nativeApp) drawOwnerButton(dis *drawItemStruct) {
	st := a.btnStyles[dis.ctlID]
	pressed := (dis.itemState & odsSelected) != 0
	disabled := (dis.itemState & odsDisabled) != 0
	rc := dis.rcItem
	txt := getText(dis.hwndItem)

	var fillCol, bdrCol, txtCol uint32
	radius := a.s(10)
	font := a.fontUI

	switch st {
	case btnPrimary:
		fillCol, bdrCol, txtCol = colPrimary, colPrimary, colCardBG
		font = a.fontBold
		if pressed {
			fillCol, bdrCol = colPrimaryPrs, colPrimaryPrs
		}
	case btnDanger:
		fillCol, bdrCol, txtCol = colDangerBG, colDangerBdr, colDangerTxt
		if pressed {
			fillCol = colDangerBdr
		}
	case btnTab:
		isAct := (dis.ctlID == idTabHome && a.activeTab == 0) ||
			(dis.ctlID == idTabWork && a.activeTab == 1) ||
			(dis.ctlID == idTabSettings && a.activeTab == 2)
		radius = a.s(8)
		if isAct {
			fillCol, bdrCol, txtCol = colCardBG, colBorder, colPrimary
			font = a.fontBold
		} else {
			fillCol, bdrCol, txtCol = colSoftBG, colSoftBG, colTextMuted
			if pressed {
				fillCol = colSoftPrs
			}
		}
	default: // btnSoft
		fillCol, bdrCol, txtCol = colSoftBG, colBorder, colTextMain
		if pressed {
			fillCol = colSoftPrs
		}
	}
	if disabled {
		fillCol, bdrCol, txtCol = colDisabledBG, colBorder, colDisabledTx
	}

	// Fill parent background around rounded corners
	parentBr := a.brCard
	if st == btnTab {
		parentBr = a.brSoft
	}
	procFillRect.Call(dis.hdc, uintptr(unsafe.Pointer(&rc)), parentBr)
	boxRc := rect{left: rc.left, top: rc.top, right: rc.right, bottom: rc.bottom}
	drawRoundBox(dis.hdc, boxRc, radius, fillCol, bdrCol)

	oldF, _, _ := procSelectObject.Call(dis.hdc, font)
	procSetBkMode.Call(dis.hdc, transparentBk)
	procSetTextColor.Call(dis.hdc, uintptr(txtCol))
	txtRc := rect{left: rc.left + a.s(4), top: rc.top, right: rc.right - a.s(4), bottom: rc.bottom}
	u16 := utf16Ptr(txt)
	procDrawTextW.Call(dis.hdc, uintptr(unsafe.Pointer(u16)), ^uintptr(0), uintptr(unsafe.Pointer(&txtRc)), dtCenter|dtVCenter|dtSingleLine|dtNoPrefix)
	procSelectObject.Call(dis.hdc, oldF)
}

func (a *nativeApp) createControls() {
	mkFont := func(px int32, weight uintptr) uintptr {
		h := a.s(px)
		f, _, _ := procCreateFontW.Call(uintptr(-h), 0, 0, 0, weight, 0, 0, 0, 1, 0, 0, 5, 0, uintptr(unsafe.Pointer(utf16Ptr("Microsoft YaHei UI"))))
		return f
	}
	a.fontBrand = mkFont(19, 700)
	a.fontHead = mkFont(15, 700)
	a.fontUI = mkFont(14, 400)
	a.fontBold = mkFont(14, 700)
	a.fontSm = mkFont(12, 400)
	a.fontBadge = mkFont(10, 700)

	// Top header bar (vector logo, title, breathing status pill & sliding tabs rendered in GDI+ canvas)
	a.registerCanvasBtn(idTabHome, "主页", btnTab, -1)
	a.registerCanvasBtn(idTabWork, "文件与便签", btnTab, -1)
	a.registerCanvasBtn(idTabSettings, "权限与设置", btnTab, -1)

	// Tab 0: Home (Left QR card + Right Connection card)
	a.lblQRTitle = createCtrl(0, "STATIC", "扫码访问", wsChild|wsVisible, a.hwnd, 0, a.fontHead)
	a.lblQRHint = createCtrl(0, "STATIC", "手机扫码直达 LiteFerry Space（同局域网/热点）", wsChild|wsVisible, a.hwnd, 0, a.fontSm)

	a.lblConnTitle = createCtrl(0, "STATIC", "局域网连接与服务控制", wsChild|wsVisible, a.hwnd, 0, a.fontHead)
	a.lblURLLabel = createCtrl(0, "STATIC", "网页访问地址（同 Wi-Fi / 热点设备浏览器打开）：", wsChild|wsVisible, a.hwnd, 0, a.fontSm)
	a.editURL = createCtrl(0, "EDIT", "", wsChild|wsVisible|esReadOnly|esAutoHScroll, a.hwnd, idEditURL, a.fontUI)
	a.registerCanvasBtn(idBtnCopyURL, "复制访问地址", btnPrimary, 0)
	a.registerCanvasBtn(idBtnOpenWeb, "浏览器打开", btnSoft, 0)
	a.registerCanvasBtn(idBtnToggleShare, "暂停共享", btnSoft, 0)
	a.lblDirInfo = createCtrl(0, "STATIC", "", wsChild|wsVisible, a.hwnd, 0, a.fontSm)
	a.registerCanvasBtn(idBtnOpenFolder, "打开共享目录", btnSoft, 0)
	a.registerCanvasBtn(idBtnCleanCache, "清理临时缓存", btnSoft, 0)

	// Tab 1: Files & Notes (2 crisp white cards)
	a.lblFilesHead = createCtrl(0, "STATIC", "共享文件（支持直接拖入文件/文件夹）", wsChild, a.hwnd, 0, a.fontHead)
	a.registerCanvasBtn(idBtnAddFiles, "+ 添加文件", btnPrimary, 1)
	a.registerCanvasBtn(idBtnUpDir, "返回上级", btnSoft, 1)
	a.registerCanvasBtn(idBtnRefresh, "刷新", btnSoft, 1)
	a.registerCanvasBtn(idBtnDelFiles, "删除选中", btnDanger, 1)
	// Modern custom-rendered File Explorer (replaces legacy SysListView32)

	a.lblNotesHead = createCtrl(0, "STATIC", "共享便签（与网页端实时同步）", wsChild, a.hwnd, 0, a.fontHead)
	a.registerCanvasBtn(idBtnNewNote, "+ 新建", btnSoft, 1)
	a.registerCanvasBtn(idBtnSaveNote, "保存便签", btnPrimary, 1)
	a.registerCanvasBtn(idBtnCopyNote, "复制内容", btnSoft, 1)
	a.registerCanvasBtn(idBtnDelNote, "删除便签", btnDanger, 1)
	// Modern custom-rendered Notes Sidebar (replaces legacy LISTBOX)
	a.editNoteTtl = createCtrl(0, "EDIT", "", wsChild|wsTabStop|esAutoHScroll, a.hwnd, idEditNoteTtl, a.fontUI)
	procSendMessageW.Call(a.editNoteTtl, emSetCue, 1, uintptr(unsafe.Pointer(utf16Ptr("输入便签标题..."))))
	a.editNoteBody = createCtrl(0, "EDIT", "", wsChild|wsTabStop|esMultiline|esAutoVScroll|esWantReturn|wsVScroll, a.hwnd, idEditNoteBody, a.fontUI)

	// Tab 2: Settings (1 crisp white card)
	a.lblSetHead = createCtrl(0, "STATIC", "网页权限与展示设置（仅本机可控）", wsChild, a.hwnd, 0, a.fontHead)
	a.chkUpload = createCtrl(0, "BUTTON", "允许网页端上传文件（自动保存到下载目录）", wsChild|wsTabStop|bsAutoCheckBox, a.hwnd, idChkUpload, a.fontUI)
	a.chkDelete = createCtrl(0, "BUTTON", "允许网页端删除文件与便签（默认关闭，仅客户端可删）", wsChild|wsTabStop|bsAutoCheckBox, a.hwnd, idChkDelete, a.fontUI)
	a.chkWebSettings = createCtrl(0, "BUTTON", "允许网页端修改标题与公告说明（默认关闭）", wsChild|wsTabStop|bsAutoCheckBox, a.hwnd, idChkWebSettings, a.fontUI)
	a.lblSiteTitle = createCtrl(0, "STATIC", "网页标题：", wsChild, a.hwnd, 0, a.fontSm)
	a.editSiteTitle = createCtrl(0, "EDIT", "", wsChild|wsTabStop|esAutoHScroll, a.hwnd, idEditSiteTitle, a.fontUI)
	procSendMessageW.Call(a.editSiteTitle, emSetCue, 1, uintptr(unsafe.Pointer(utf16Ptr("LiteFerry Space"))))
	a.lblAnn = createCtrl(0, "STATIC", "网页公告说明（显示在网页顶部，留空则不显示）：", wsChild, a.hwnd, 0, a.fontSm)
	a.editAnn = createCtrl(0, "EDIT", "", wsChild|wsTabStop|esMultiline|esAutoVScroll|esWantReturn|wsVScroll, a.hwnd, idEditAnn, a.fontUI)
	a.registerCanvasBtn(idBtnSaveCfg, "保存标题与公告", btnPrimary, 2)

	a.syncConfigToUI()
	a.refreshHeaderState()
	a.refreshFiles()
	a.refreshNotes(true)
	a.switchTab(0)
}

func (a *nativeApp) switchTab(tab int) {
	a.closeContextMenu()
	a.activeTab = tab
	hVis := tab == 0
	wVis := tab == 1
	sVis := tab == 2

	for _, h := range []uintptr{a.lblQRTitle, a.lblQRHint, a.lblConnTitle, a.lblURLLabel, a.editURL, a.lblDirInfo} {
		showCtrl(h, hVis)
	}
	for _, h := range []uintptr{a.lblFilesHead, a.lblNotesHead, a.editNoteTtl, a.editNoteBody} {
		showCtrl(h, wVis)
	}
	for _, h := range []uintptr{a.lblSetHead, a.chkUpload, a.chkDelete, a.chkWebSettings, a.lblSiteTitle, a.editSiteTitle, a.lblAnn, a.editAnn} {
		showCtrl(h, sVis)
	}
	a.layout()
	a.invalidateStaticLayer()
	a.ensureAnimRunning()
	procInvalidateRect.Call(a.hwnd, 0, 0)
}

func move(h uintptr, x, y, w, ht int32) {
	if h == 0 {
		return
	}
	if w < 1 {
		w = 1
	}
	if ht < 1 {
		ht = 1
	}
	procMoveWindow.Call(h, uintptr(x), uintptr(y), uintptr(w), uintptr(ht), 1)
}

func (a *nativeApp) placeInput(h uintptr, x, y, w, ht int32, multiline, readOnly bool) {
	shell := rect{left: x, top: y, right: x + w, bottom: y + ht}
	a.inputShells = append(a.inputShells, inputShell{hwnd: h, rc: shell, readOnly: readOnly})
	padX := a.s(11)
	padY := a.s(8)
	if !multiline {
		// Vertically center single-line EDIT text cleanly inside the rounded shell
		lineH := a.s(18)
		padY = (ht - lineH) / 2
		if padY < a.s(4) {
			padY = a.s(4)
		}
	}
	move(h, x+padX, y+padY, w-padX*2, ht-padY*2)
}

func (a *nativeApp) placeList(h uintptr, x, y, w, ht int32) {
	a.listShells = append(a.listShells, rect{left: x, top: y, right: x + w, bottom: y + ht})
	m := a.s(2)
	move(h, x+m, y+m, w-m*2, ht-m*2)
}

func (a *nativeApp) layout() {
	var rc rect
	procGetClientRect.Call(a.hwnd, uintptr(unsafe.Pointer(&rc)))
	W := rc.right - rc.left
	H := rc.bottom - rc.top
	if W < a.s(640) || H < a.s(460) {
		return
	}

	a.inputShells = a.inputShells[:0]
	a.listShells = a.listShells[:0]

	// Top pure white header bar
	hdrH := a.s(60)
	a.headerRect = rect{left: 0, top: 0, right: W, bottom: hdrH}
	// Segmented pill tab bar on right of header
	tabW := a.s(106)
	tabH := a.s(30)
	barPad := a.s(4)
	barGap := a.s(2)
	barW := tabW*3 + barPad*2 + barGap*2
	barX := W - a.s(24) - barW
	a.tabBarRect = rect{left: barX, top: a.s(11), right: barX + barW, bottom: a.s(11) + tabH + barPad*2}
	a.setCanvasBtnRect(idTabHome, barX+barPad, a.s(11)+barPad, tabW, tabH)
	a.setCanvasBtnRect(idTabWork, barX+barPad+tabW+barGap, a.s(11)+barPad, tabW, tabH)
	a.setCanvasBtnRect(idTabSettings, barX+barPad+(tabW+barGap)*2, a.s(11)+barPad, tabW, tabH)

	pad := a.s(22)
	bodyY := hdrH + a.s(18)
	bodyH := H - bodyY - pad

	if a.activeTab == 0 {
		leftW := a.s(310)
		gap := a.s(18)
		cardH := bodyH
		if cardH > a.s(440) {
			cardH = a.s(440)
		}
		a.card1Rect = rect{left: pad, top: bodyY, right: pad + leftW, bottom: bodyY + cardH}
		a.card2Rect = rect{left: pad + leftW + gap, top: bodyY, right: W - pad, bottom: bodyY + cardH}

		// Left QR card content
		move(a.lblQRTitle, a.card1Rect.left+a.s(24), a.card1Rect.top+a.s(22), leftW-a.s(48), a.s(24))
		qrSz := a.s(226)
		qrX := a.card1Rect.left + (leftW-qrSz)/2
		qrY := a.card1Rect.top + a.s(60)
		a.qrBoxRect = rect{left: qrX, top: qrY, right: qrX + qrSz, bottom: qrY + qrSz}
		move(a.lblQRHint, a.card1Rect.left+a.s(20), qrY+qrSz+a.s(16), leftW-a.s(40), a.s(36))

		// Right Connection card content
		cx := a.card2Rect.left + a.s(26)
		cw := (a.card2Rect.right - a.card2Rect.left) - a.s(52)
		cy := a.card2Rect.top + a.s(22)
		move(a.lblConnTitle, cx, cy, cw, a.s(24))
		cy += a.s(42)
		move(a.lblURLLabel, cx, cy, cw, a.s(20))
		cy += a.s(26)
		a.placeInput(a.editURL, cx, cy, cw, a.s(38), false, true)
		cy += a.s(52)
		btnGap := a.s(12)
		bw := (cw - btnGap*2) / 3
		a.setCanvasBtnRect(idBtnCopyURL, cx, cy, bw, a.s(38))
		a.setCanvasBtnRect(idBtnOpenWeb, cx+bw+btnGap, cy, bw, a.s(38))
		a.setCanvasBtnRect(idBtnToggleShare, cx+(bw+btnGap)*2, cy, bw, a.s(38))
		cy += a.s(64)
		move(a.lblDirInfo, cx, cy, cw, a.s(22))
		cy += a.s(30)
		a.setCanvasBtnRect(idBtnOpenFolder, cx, cy, a.s(148), a.s(36))
		a.setCanvasBtnRect(idBtnCleanCache, cx+a.s(160), cy, a.s(148), a.s(36))
	} else if a.activeTab == 1 {
		gap := a.s(14)
		c1H := ((bodyH - gap) * 56) / 100
		if c1H < a.s(210) {
			c1H = a.s(210)
		}
		a.card1Rect = rect{left: pad, top: bodyY, right: W - pad, bottom: bodyY + c1H}
		a.card2Rect = rect{left: pad, top: bodyY + c1H + gap, right: W - pad, bottom: H - pad}

		// Card 1: Files
		fx := a.card1Rect.left + a.s(18)
		fw := (a.card1Rect.right - a.card1Rect.left) - a.s(36)
		fy := a.card1Rect.top + a.s(14)
		move(a.lblFilesHead, fx, fy+a.s(4), fw-a.s(360), a.s(24))
		fbx := fx + fw - a.s(348)
		a.setCanvasBtnRect(idBtnAddFiles, fbx, fy, a.s(92), a.s(32))
		a.setCanvasBtnRect(idBtnUpDir, fbx+a.s(98), fy, a.s(78), a.s(32))
		a.setCanvasBtnRect(idBtnRefresh, fbx+a.s(182), fy, a.s(66), a.s(32))
		a.setCanvasBtnRect(idBtnDelFiles, fbx+a.s(254), fy, a.s(94), a.s(32))
		a.fileAreaRect = rect{left: fx, top: fy + a.s(40), right: fx + fw, bottom: fy + a.s(40) + c1H - a.s(68)}

		// Card 2: Notes
		nx := a.card2Rect.left + a.s(18)
		nw := (a.card2Rect.right - a.card2Rect.left) - a.s(36)
		ny := a.card2Rect.top + a.s(14)
		nh := (a.card2Rect.bottom - a.card2Rect.top) - a.s(28)
		move(a.lblNotesHead, nx, ny+a.s(4), nw-a.s(360), a.s(24))
		nbx := nx + nw - a.s(348)
		a.setCanvasBtnRect(idBtnNewNote, nbx, ny, a.s(76), a.s(32))
		a.setCanvasBtnRect(idBtnSaveNote, nbx+a.s(82), ny, a.s(84), a.s(32))
		a.setCanvasBtnRect(idBtnCopyNote, nbx+a.s(172), ny, a.s(84), a.s(32))
		a.setCanvasBtnRect(idBtnDelNote, nbx+a.s(262), ny, a.s(86), a.s(32))

		nlW := (nw * 34) / 100
		if nlW < a.s(210) {
			nlW = a.s(210)
		}
		a.noteListRect = rect{left: nx, top: ny + a.s(40), right: nx + nlW, bottom: ny + nh}
		ex := nx + nlW + a.s(14)
		ew := nw - nlW - a.s(14)
		a.placeInput(a.editNoteTtl, ex, ny+a.s(40), ew, a.s(36), false, false)
		a.placeInput(a.editNoteBody, ex, ny+a.s(84), ew, nh-a.s(84), true, false)
	} else {
		gap := a.s(14)
		aboutH := a.s(138)
		cardH := bodyH - aboutH - gap
		if cardH > a.s(416) {
			cardH = a.s(416)
		}
		if cardH < a.s(360) {
			cardH = a.s(360)
		}
		a.card1Rect = rect{left: pad, top: bodyY, right: W - pad, bottom: bodyY + cardH}
		if bodyY+cardH+gap+a.s(90) <= H-pad {
			a.card2Rect = rect{left: pad, top: bodyY + cardH + gap, right: W - pad, bottom: bodyY + cardH + gap + aboutH}
			if a.card2Rect.bottom > H-pad {
				a.card2Rect.bottom = H - pad
			}
		} else {
			a.card2Rect = rect{}
		}
		sx := a.card1Rect.left + a.s(26)
		sw := (a.card1Rect.right - a.card1Rect.left) - a.s(52)
		sy := a.card1Rect.top + a.s(18)
		move(a.lblSetHead, sx, sy, sw, a.s(24))
		sy += a.s(34)
		move(a.chkUpload, sx, sy, sw, a.s(24))
		sy += a.s(28)
		move(a.chkDelete, sx, sy, sw, a.s(24))
		sy += a.s(28)
		move(a.chkWebSettings, sx, sy, sw, a.s(24))
		sy += a.s(36)
		move(a.lblSiteTitle, sx, sy, sw, a.s(18))
		sy += a.s(22)
		titleW := a.s(420)
		if titleW > sw {
			titleW = sw
		}
		a.placeInput(a.editSiteTitle, sx, sy, titleW, a.s(34), false, false)
		sy += a.s(42)
		move(a.lblAnn, sx, sy, sw, a.s(18))
		sy += a.s(22)
		annW := a.s(560)
		if annW > sw {
			annW = sw
		}
		annH := a.card1Rect.bottom - sy - a.s(62)
		if annH < a.s(54) {
			annH = a.s(54)
		}
		a.placeInput(a.editAnn, sx, sy, annW, annH, true, false)
		sy += annH + a.s(12)
		a.setCanvasBtnRect(idBtnSaveCfg, sx, sy, a.s(160), a.s(36))
	}

	a.invalidateStaticLayer()
	procInvalidateRect.Call(a.hwnd, 0, 0)
}

func (a *nativeApp) syncConfigToUI() {
	cfg := a.srv.store.GetConfig()
	setChecked(a.chkUpload, cfg.AllowGuestUpload)
	setChecked(a.chkDelete, cfg.AllowGuestDelete)
	setChecked(a.chkWebSettings, cfg.AllowWebSettings)
	setText(a.editSiteTitle, cfg.SiteTitle)
	setText(a.editAnn, cfg.Announcement)
	dir := a.srv.store.GetSharedDir()
	setText(a.lblDirInfo, "共享下载目录："+dir)
}

func (a *nativeApp) refreshHeaderState() {
	lanURL := a.srv.PrimaryLanURL()
	setText(a.editURL, lanURL)
	online := a.srv.GetOnlineCount()
	a.lastOnline = online
	if a.srv.sharingEnabled.Load() {
		a.setCanvasBtnText(idBtnToggleShare, "暂停共享")
	} else {
		a.setCanvasBtnText(idBtnToggleShare, "恢复共享")
	}
	a.invalidateStaticLayer()
	procInvalidateRect.Call(a.hwnd, 0, 0)
	qrTarget := lanURL + "/?login=" + a.srv.store.QRLoginToken()
	if qrTarget != a.qrURL {
		a.qrURL = qrTarget
		if mat, err := encodeQRMatrix(qrTarget); err == nil {
			a.qrMatrix = mat
			a.invalidateStaticLayer()
			if a.activeTab == 0 {
				procInvalidateRect.Call(a.hwnd, uintptr(unsafe.Pointer(&a.qrBoxRect)), 0)
			}
		}
	}
}

func (a *nativeApp) refreshFiles() {
	baseDir := a.srv.store.GetSharedDir()
	items, normRel, err := ListDirEntries(baseDir, a.currentRelDir, "", "mtime", "desc")
	if err != nil {
		a.currentRelDir = ""
		items, normRel, _ = ListDirEntries(baseDir, "", "", "mtime", "desc")
	}
	a.currentRelDir = normRel
	a.srv.attachOwners(items)
	a.files = items
	a.lastFilesSig = fastDirSignature(baseDir, a.currentRelDir)

	title := fmt.Sprintf("共享文件（%d 项，可直接拖入文件）", len(items))
	if a.currentRelDir != "" {
		title = fmt.Sprintf("共享文件 / %s（%d 项）", a.currentRelDir, len(items))
	}
	setText(a.lblFilesHead, title)
	a.setCanvasBtnDisabled(idBtnUpDir, a.currentRelDir == "")
	procInvalidateRect.Call(a.hwnd, 0, 0)

	a.selectedFiles = make(map[int]bool)
	a.lastFileAnchor = -1
	a.clampListScrolls()
	if a.activeTab == 1 {
		r := a.fileAreaRect
		procInvalidateRect.Call(a.hwnd, uintptr(unsafe.Pointer(&r)), 0)
	}
}

func fastDirSignature(baseDir, relDir string) string {
	dir := baseDir
	if relDir != "" {
		if d, err := ResolveSafePath(baseDir, relDir); err == nil {
			dir = d
		}
	}
	entries, err := os.ReadDir(dir)
	if err != nil {
		return ""
	}
	var h uint64 = 1469598103934665603
	for _, e := range entries {
		name := e.Name()
		if strings.HasPrefix(name, ".") {
			continue
		}
		var sz, mt int64
		if fi, err := e.Info(); err == nil {
			sz = fi.Size()
			mt = fi.ModTime().UnixNano()
		}
		key := fmt.Sprintf("%s|%v|%d|%d", name, e.IsDir(), sz, mt)
		for i := 0; i < len(key); i++ {
			h ^= uint64(key[i])
			h *= 1099511628211
		}
	}
	return fmt.Sprintf("%x", h)
}

func (a *nativeApp) startBgPoller() {
	go func() {
		ticker := time.NewTicker(2500 * time.Millisecond)
		defer ticker.Stop()
		for range ticker.C {
			if a == nil || a.srv == nil || a.hwnd == 0 {
				return
			}
			changed := false
			if a.activeTab == 1 {
				sig := fastDirSignature(a.srv.store.GetSharedDir(), a.currentRelDir)
				if sig != a.lastFilesSig {
					changed = true
				}
			}
			if a.srv.store.GetNotesVersion() != a.lastNotesVer {
				changed = true
			}
			if a.srv.GetOnlineCount() != a.lastOnline {
				changed = true
			}
			if changed {
				procPostMessageW.Call(a.hwnd, wmBgSync, 0, 0)
			}
		}
	}()
}

func (a *nativeApp) refreshNotes(keepEditor bool) {
	nd := a.srv.store.GetNotes()
	a.notes = nd.Items
	a.lastNotesVer = nd.Version
	setText(a.lblNotesHead, fmt.Sprintf("共享便签（%d）", len(a.notes)))

	selIdx := -1
	for i, n := range a.notes {
		if n.ID == a.selectedNote {
			selIdx = i
			break
		}
	}
	if selIdx < 0 && !keepEditor && len(a.notes) > 0 {
		a.selectedNote = a.notes[0].ID
		setText(a.editNoteTtl, a.notes[0].Title)
		setText(a.editNoteBody, a.notes[0].Content)
	}
	a.clampListScrolls()
	if a.activeTab == 1 {
		r := a.noteListRect
		procInvalidateRect.Call(a.hwnd, uintptr(unsafe.Pointer(&r)), 0)
	}
}

func (a *nativeApp) loadSelectedNote() {
	r, _, _ := procSendMessageW.Call(a.listNotes, lbGetCurSel, 0, 0)
	idx := int(int32(r))
	if idx < 0 || idx >= len(a.notes) {
		return
	}
	n := a.notes[idx]
	a.selectedNote = n.ID
	setText(a.editNoteTtl, n.Title)
	setText(a.editNoteBody, n.Content)
}

func (a *nativeApp) savePermissions() {
	cfg := a.srv.store.GetConfig()
	cfg.AllowGuestUpload = isChecked(a.chkUpload)
	cfg.AllowGuestDelete = isChecked(a.chkDelete)
	cfg.AllowWebSettings = isChecked(a.chkWebSettings)
	_, _ = a.srv.store.UpdateConfig(cfg)
}

func (a *nativeApp) saveTitleAndAnn() {
	cfg := a.srv.store.GetConfig()
	ttl := strings.TrimSpace(getText(a.editSiteTitle))
	if ttl != "" {
		cfg.SiteTitle = ttl
	}
	cfg.Announcement = strings.TrimSpace(getText(a.editAnn))
	_, _ = a.srv.store.UpdateConfig(cfg)
	showMsg("轻渡", "网页标题与公告已保存", mbOK|mbIconInfo)
}

func (a *nativeApp) addFilesViaDialog() {
	buf := make([]uint16, 32768)
	filter := utf16Ptr("所有文件 (*.*)\x00*.*\x00\x00")
	ofn := openFileNameW{
		lStructSize: uint32(unsafe.Sizeof(openFileNameW{})),
		hwndOwner:   a.hwnd,
		lpstrFilter: filter,
		lpstrFile:   &buf[0],
		nMaxFile:    uint32(len(buf)),
		lpstrTitle:  utf16Ptr("选择要共享的文件"),
		flags:       ofnExplorer | ofnAllowMultiSelect | ofnFileMustExist | ofnPathMustExist,
	}
	r, _, _ := procGetOpenFileNameW.Call(uintptr(unsafe.Pointer(&ofn)))
	if r == 0 {
		return
	}
	var parts []string
	start := 0
	for i := 0; i < len(buf); i++ {
		if buf[i] == 0 {
			if i == start {
				break
			}
			parts = append(parts, syscall.UTF16ToString(buf[start:i]))
			start = i + 1
		}
	}
	if len(parts) == 0 {
		return
	}
	var srcPaths []string
	if len(parts) == 1 {
		srcPaths = append(srcPaths, parts[0])
	} else {
		dir := parts[0]
		for _, fn := range parts[1:] {
			srcPaths = append(srcPaths, filepath.Join(dir, fn))
		}
	}
	a.importPaths(srcPaths)
}

func (a *nativeApp) importPaths(srcPaths []string) {
	baseDir := a.srv.store.GetSharedDir()
	destDir, err := ResolveSafePath(baseDir, a.currentRelDir)
	if err != nil {
		destDir = baseDir
	}
	added := 0
	for _, src := range srcPaths {
		name := filepath.Base(src)
		dst := UniqueTargetPath(destDir, name)
		if err := CopyPathRecursive(src, dst); err == nil {
			a.srv.store.SetFileOwner(ToRelativePosix(baseDir, dst), "host", "主机")
			added++
		}
	}
	if added > 0 {
		a.refreshFiles()
		if a.activeTab != 1 {
			a.switchTab(1)
		}
	}
}

func (a *nativeApp) deleteSelectedFiles() {
	var idxs []int
	for idx := range a.selectedFiles {
		if idx >= 0 && idx < len(a.files) {
			idxs = append(idxs, idx)
		}
	}
	if len(idxs) == 0 {
		showMsg("轻渡", "请先在列表中选择要删除的文件或文件夹", mbOK|mbIconInfo)
		return
	}
	if showMsg("删除确认", fmt.Sprintf("确定从共享列表删除选中的 %d 项吗？", len(idxs)), mbYesNo|mbIconWarn) != idYes {
		return
	}
	baseDir := a.srv.store.GetSharedDir()
	for _, idx := range idxs {
		if idx < 0 || idx >= len(a.files) {
			continue
		}
		it := a.files[idx]
		if target, err := ResolveSafePath(baseDir, it.RelPath); err == nil {
			if os.RemoveAll(target) == nil {
				a.srv.store.RemoveFileOwner(it.RelPath)
			}
		}
	}
	a.refreshFiles()
}

func (a *nativeApp) onFileDoubleClick() {
	r, _, _ := procSendMessageW.Call(a.listFiles, lvmGetNextItem, ^uintptr(0), lvniSelected)
	idx := int(int32(r))
	if idx < 0 || idx >= len(a.files) {
		return
	}
	it := a.files[idx]
	if it.IsDir {
		a.currentRelDir = it.RelPath
		a.refreshFiles()
		return
	}
	if target, err := ResolveSafePath(a.srv.store.GetSharedDir(), it.RelPath); err == nil {
		OpenFolderInExplorer(target)
	}
}

func (a *nativeApp) paintAll(hdc uintptr) {
	// 1. White header bar + bottom hairline
	procFillRect.Call(hdc, uintptr(unsafe.Pointer(&a.headerRect)), a.brCard)
	sep := rect{left: 0, top: a.headerRect.bottom - 1, right: a.headerRect.right, bottom: a.headerRect.bottom}
	procFillRect.Call(hdc, uintptr(unsafe.Pointer(&sep)), a.brBorder)

	// 2. Segmented tab track
	drawRoundBox(hdc, a.tabBarRect, 12, colSoftBG, colBorder)

	// 3. White rounded cards for active tab
	if a.card1Rect.right > a.card1Rect.left {
		drawRoundBox(hdc, a.card1Rect, a.s(16), colCardBG, colBorder)
	}
	if a.card2Rect.right > a.card2Rect.left {
		drawRoundBox(hdc, a.card2Rect, a.s(16), colCardBG, colBorder)
	}

	// 3b. Modern rounded input boxes with blue focus ring
	focused, _, _ := procGetFocus.Call()
	for _, sh := range a.inputShells {
		fillCol := uint32(colCardBG)
		if sh.readOnly {
			fillCol = colInputRO
		}
		bdrCol := uint32(colInputBdr)
		penW := int32(1)
		if focused != 0 && focused == sh.hwnd {
			bdrCol = colPrimary
			penW = 2
		}
		drawRoundBoxW(hdc, sh.rc, a.s(10), fillCol, bdrCol, penW)
	}

	// 3c. Clean subtle borders around file/note list views
	for _, lr := range a.listShells {
		drawRoundBox(hdc, lr, a.s(8), colCardBG, colBorder)
	}

	// 4. Crisp QR Code on Home tab
	if a.activeTab == 0 && len(a.qrMatrix) > 0 {
		drawRoundBox(hdc, a.qrBoxRect, 12, colCardBG, colBorder)
		n := len(a.qrMatrix)
		quiet := 2
		total := n + quiet*2
		w := a.qrBoxRect.right - a.qrBoxRect.left - 14
		h := a.qrBoxRect.bottom - a.qrBoxRect.top - 14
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
					procFillRect.Call(hdc, uintptr(unsafe.Pointer(&rc)), a.brQR)
				}
			}
		}
	}
}

func (a *nativeApp) showTrayMenu() {
	menu, _, _ := procCreatePopupMenu.Call()
	if menu == 0 {
		return
	}
	defer procDestroyMenu.Call(menu)
	procAppendMenuW.Call(menu, mfString, cmdTrayShow, uintptr(unsafe.Pointer(utf16Ptr("显示主窗口"))))
	procAppendMenuW.Call(menu, mfString, cmdTrayFolder, uintptr(unsafe.Pointer(utf16Ptr("打开共享目录"))))
	procAppendMenuW.Call(menu, mfString, cmdTrayCopy, uintptr(unsafe.Pointer(utf16Ptr("复制访问地址"))))
	procAppendMenuW.Call(menu, mfSeparator, 0, 0)
	procAppendMenuW.Call(menu, mfString, cmdTrayExit, uintptr(unsafe.Pointer(utf16Ptr("退出轻渡"))))

	var pt point
	procGetCursorPos.Call(uintptr(unsafe.Pointer(&pt)))
	procSetForegroundWnd.Call(a.hwnd)
	procTrackPopupMenu.Call(menu, tpmLeftAlign|tpmBottomAlign, uintptr(pt.x), uintptr(pt.y), 0, a.hwnd, 0)
}

func mainWndProc(hwnd uintptr, msg uint32, wParam, lParam uintptr) uintptr {
	switch msg {
	case wmCreate:
		app.hwnd = hwnd
		app.createControls()
		procDragAcceptFiles.Call(hwnd, 1)
		app.startBgPoller()
		return 0

	case wmEraseBkgnd:
		return 1

	case wmSetCursor:
		if (lParam&0xFFFF) == htClient && app != nil && app.dragMode == 0 && app.hCursorHand != 0 {
			if app.ctxOpen {
				if app.ctxHoverIdx >= 0 {
					user32.NewProc("SetCursor").Call(app.hCursorHand)
					return 1
				}
			} else if app.hoverBtnIdx >= 0 || app.hoverFileIdx >= 0 || app.hoverNoteIdx >= 0 {
				user32.NewProc("SetCursor").Call(app.hCursorHand)
				return 1
			}
		}

	case wmMouseMove:
		if app != nil {
			x := int32(int16(lParam & 0xFFFF))
			y := int32(int16((lParam >> 16) & 0xFFFF))
			app.onCanvasMouseMove(x, y)
			app.onListMouseMove(x, y)
		}
		return 0

	case wmMouseLeave:
		if app != nil {
			app.onCanvasMouseLeave()
			app.onListMouseLeave()
		}
		return 0

	case wmLButtonDown:
		if app != nil {
			x := int32(int16(lParam & 0xFFFF))
			y := int32(int16((lParam >> 16) & 0xFFFF))
			if !app.onListLButtonDown(x, y) {
				app.onCanvasLButtonDown(x, y)
			}
		}
		return 0

	case wmLButtonDbl:
		if app != nil {
			x := int32(int16(lParam & 0xFFFF))
			y := int32(int16((lParam >> 16) & 0xFFFF))
			app.onListLButtonDblClk(x, y)
		}
		return 0

	case wmMouseWheel:
		if app != nil {
			delta := int32(int16((wParam >> 16) & 0xFFFF))
			app.onListMouseWheel(delta)
		}
		return 0

	case wmLButtonUp:
		if app != nil {
			x := int32(int16(lParam & 0xFFFF))
			y := int32(int16((lParam >> 16) & 0xFFFF))
			if !app.onListLButtonUp(x, y) {
				app.onCanvasLButtonUp(x, y)
			}
		}
		return 0

	case wmRButtonUp:
		if app != nil {
			x := int32(int16(lParam & 0xFFFF))
			y := int32(int16((lParam >> 16) & 0xFFFF))
			if app.onListRButtonUp(x, y) {
				return 0
			}
		}
		return 0

	case wmCaptureChanged:
		if app != nil {
			app.onListCancelDrag()
		}
		return 0

	case wmXButtonUp:
		if app != nil && app.activeTab == 1 && ((wParam>>16)&0xFFFF) == xbutton1 && app.currentRelDir != "" {
			procPostMessageW.Call(hwnd, wmCommand, idBtnUpDir, 0)
			return 1
		}
		return 0

	case wmKillFocus:
		if app != nil {
			app.closeContextMenu()
		}
		return 0

	case wmSize:
		if app != nil {
			app.closeContextMenu()
		}
		app.layout()
		procInvalidateRect.Call(hwnd, 0, 0)
		return 0

	case wmDrawItem:
		dis := (*drawItemStruct)(unsafe.Pointer(lParam))
		if dis != nil {
			app.drawOwnerButton(dis)
			return 1
		}
		return 0

	case wmCtlColorEdit:
		procSetBkMode.Call(wParam, opaqueBk)
		procSetBkColor.Call(wParam, colCardBG)
		procSetTextColor.Call(wParam, colTextMain)
		return app.brCard

	case wmCtlColorBtn:
		if lParam == app.btnTabHome || lParam == app.btnTabWork || lParam == app.btnTabSet {
			return app.brSoft
		}
		return app.brCard

	case wmCtlColorStatic:
		if lParam == app.editURL {
			procSetBkMode.Call(wParam, opaqueBk)
			procSetBkColor.Call(wParam, colInputRO)
			procSetTextColor.Call(wParam, colTextMain)
			return app.brInputRO
		}
		procSetBkMode.Call(wParam, opaqueBk)
		procSetBkColor.Call(wParam, colCardBG)
		switch lParam {
		case app.lblQRHint, app.lblURLLabel, app.lblDirInfo, app.lblSiteTitle, app.lblAnn:
			procSetTextColor.Call(wParam, colTextMuted)
		default:
			procSetTextColor.Call(wParam, colTextMain)
		}
		return app.brCard

	case wmPaint:
		var ps paintStruct
		hdc, _, _ := procBeginPaint.Call(hwnd, uintptr(unsafe.Pointer(&ps)))
		app.paintDoubleBuffered(hdc, ps.rcPaint)
		procEndPaint.Call(hwnd, uintptr(unsafe.Pointer(&ps)))
		return 0

	case wmTimer:
		if wParam == timerAnimID && app != nil {
			app.animTick()
		}
		return 0

	case wmBgSync:
		if app != nil && app.srv != nil {
			if app.activeTab == 1 {
				sig := fastDirSignature(app.srv.store.GetSharedDir(), app.currentRelDir)
				if sig != app.lastFilesSig {
					app.refreshFiles()
				}
			}
			if app.srv.store.GetNotesVersion() != app.lastNotesVer {
				app.refreshNotes(true)
			}
			if app.srv.GetOnlineCount() != app.lastOnline {
				app.refreshHeaderState()
			}
		}
		return 0

	case wmDropFiles:
		hDrop := wParam
		cnt, _, _ := procDragQueryFileW.Call(hDrop, 0xFFFFFFFF, 0, 0)
		var dropped []string
		for i := uintptr(0); i < cnt; i++ {
			buf := make([]uint16, 1024)
			procDragQueryFileW.Call(hDrop, i, uintptr(unsafe.Pointer(&buf[0])), uintptr(len(buf)))
			p := syscall.UTF16ToString(buf)
			if p != "" {
				dropped = append(dropped, p)
			}
		}
		procDragFinish.Call(hDrop)
		if len(dropped) > 0 {
			app.importPaths(dropped)
		}
		return 0

	case wmNotify:
		hdr := (*nmhdr)(unsafe.Pointer(lParam))
		if hdr.idFrom == idListFiles && hdr.code == nmDblClk {
			app.onFileDoubleClick()
		}
		return 0

	case wmTrayIcon:
		ev := uint32(lParam & 0xFFFF)
		if ev == wmLButtonUp || ev == wmLButtonDbl {
			procShowWindow.Call(hwnd, swRestore)
			procSetForegroundWnd.Call(hwnd)
		} else if ev == wmRButtonUp {
			app.showTrayMenu()
		}
		return 0

	case wmCommand:
		id := uint32(wParam & 0xFFFF)
		code := uint32((wParam >> 16) & 0xFFFF)
		switch id {
		case idTabHome:
			app.switchTab(0)
		case idTabWork:
			app.switchTab(1)
		case idTabSettings:
			app.switchTab(2)
		case idBtnCopyURL, cmdTrayCopy:
			copyToClipboard(app.srv.PrimaryLanURL())
			showMsg("轻渡", "已复制访问地址：\n"+app.srv.PrimaryLanURL(), mbOK|mbIconInfo)
		case idBtnOpenWeb:
			OpenInBrowser(app.srv.PrimaryLanURL())
		case idBtnToggleShare:
			app.srv.sharingEnabled.Store(!app.srv.sharingEnabled.Load())
			app.refreshHeaderState()
		case idEditURL, idEditNoteTtl, idEditNoteBody, idEditSiteTitle, idEditAnn:
			if code == enSetFocus || code == enKillFocus {
				app.ensureAnimRunning()
				for _, sh := range app.inputShells {
					if sh.hwnd == lParam {
						r := sh.rc
						pad := app.s(5)
						r.left -= pad
						r.top -= pad
						r.right += pad
						r.bottom += pad
						procInvalidateRect.Call(hwnd, uintptr(unsafe.Pointer(&r)), 0)
						break
					}
				}
			}
		case idBtnCleanCache:
			cnt, freed := CleanOrphanCache(app.srv.store.GetSharedDir(), 0)
			if cnt > 0 {
				showMsg("轻渡", fmt.Sprintf("已清理 %d 个临时缓存文件，释放 %.1f KB", cnt, float64(freed)/1024.0), mbOK|mbIconInfo)
			} else {
				showMsg("轻渡", "当前没有可清理的临时缓存", mbOK|mbIconInfo)
			}
		case idBtnOpenFolder, cmdTrayFolder:
			OpenFolderInExplorer(app.srv.store.GetSharedDir())
		case idChkUpload, idChkDelete, idChkWebSettings:
			app.savePermissions()
		case idBtnSaveCfg:
			app.saveTitleAndAnn()
		case idBtnAddFiles:
			app.addFilesViaDialog()
		case idBtnUpDir:
			if app.currentRelDir != "" {
				parent := filepath.ToSlash(filepath.Dir(app.currentRelDir))
				if parent == "." || parent == "/" {
					parent = ""
				}
				app.currentRelDir = parent
				app.refreshFiles()
			}
		case idBtnRefresh:
			app.refreshFiles()
			app.refreshNotes(true)
			app.refreshHeaderState()
		case idBtnDelFiles:
			app.deleteSelectedFiles()
		case idListNotes:
			if code == lbnSelChange {
				app.loadSelectedNote()
			}
		case idBtnNewNote:
			app.selectedNote = ""
			setText(app.editNoteTtl, "")
			setText(app.editNoteBody, "")
		case idBtnSaveNote:
			ttl := strings.TrimSpace(getText(app.editNoteTtl))
			body := strings.TrimSpace(getText(app.editNoteBody))
			if ttl == "" && body == "" {
				showMsg("轻渡", "请输入便签标题或内容", mbOK|mbIconInfo)
				return 0
			}
			nd := app.srv.store.UpsertNote(app.selectedNote, ttl, body, "host", "主机")
			if len(nd.Items) > 0 {
				app.selectedNote = nd.Items[0].ID
			}
			app.refreshNotes(true)
		case idBtnCopyNote:
			body := getText(app.editNoteBody)
			if body == "" {
				body = getText(app.editNoteTtl)
			}
			if body != "" {
				copyToClipboard(body)
				showMsg("轻渡", "已复制便签内容", mbOK|mbIconInfo)
			}
		case idBtnDelNote:
			if app.selectedNote == "" {
				showMsg("轻渡", "请先在左侧选择要删除的便签", mbOK|mbIconInfo)
				return 0
			}
			if showMsg("删除便签", "确定删除当前选中的便签吗？", mbYesNo|mbIconWarn) == idYes {
				app.srv.store.DeleteNote(app.selectedNote)
				app.selectedNote = ""
				setText(app.editNoteTtl, "")
				setText(app.editNoteBody, "")
				app.refreshNotes(false)
			}
		case cmdTrayShow:
			procShowWindow.Call(hwnd, swRestore)
			procSetForegroundWnd.Call(hwnd)
		case cmdTrayExit:
			procDestroyWindow.Call(hwnd)
		}
		return 0

	case wmClose:
		procDestroyWindow.Call(hwnd)
		return 0

	case wmDestroy:
		procKillTimer.Call(hwnd, timerRefreshID)
		procKillTimer.Call(hwnd, timerAnimID)
		if app != nil {
			app.freeRenderBuffers()
		}
		procShellNotifyIconW.Call(nimDelete, uintptr(unsafe.Pointer(&app.trayNID)))
		for _, obj := range []uintptr{app.brCanvas, app.brCard, app.brSoft, app.brQR, app.brBorder, app.penBorder, app.fontBrand, app.fontHead, app.fontUI, app.fontBold, app.fontSm} {
			procDeleteObject.Call(obj)
		}
		procPostQuitMessage.Call(0)
		return 0
	}
	ret, _, _ := procDefWindowProcW.Call(hwnd, uintptr(msg), wParam, lParam)
	return ret
}

func QuitApplication() {
	if app != nil && app.hwnd != 0 {
		procPostMessageW.Call(app.hwnd, wmClose, 0, 0)
	}
}

func RunPlatformLoop(srv *AppServer) {
	procSetProcessDPIAware.Call()
	initGdiplus()
	defer shutdownGdiplus()
	icc := initCommonControlsExStruct{dwSize: uint32(unsafe.Sizeof(initCommonControlsExStruct{})), dwICC: 0x0000FFFF}
	procInitCommonControlsEx.Call(uintptr(unsafe.Pointer(&icc)))

	hInst, _, _ := procGetModuleHandleW.Call(0)
	brCanvas, _, _ := procCreateSolidBrush.Call(colCanvasBG)
	brCard, _, _ := procCreateSolidBrush.Call(colCardBG)
	brSoft, _, _ := procCreateSolidBrush.Call(colSoftBG)
	brInputRO, _, _ := procCreateSolidBrush.Call(colInputRO)
	dpi := int32(96)
	if sdc, _, _ := procGetDC.Call(0); sdc != 0 {
		if d, _, _ := procGetDeviceCaps.Call(sdc, logPixelsX); d >= 96 {
			dpi = int32(d)
		}
		procReleaseDC.Call(0, sdc)
	}
	brQR, _, _ := procCreateSolidBrush.Call(colTextMain)
	brBorder, _, _ := procCreateSolidBrush.Call(colBorder)
	penBorder, _, _ := procCreatePen.Call(psSolid, 1, colBorder)

	hHand, _, _ := procLoadCursorW.Call(0, idcHand)
	app = &nativeApp{
		dpi:         dpi,
		srv:         srv,
		hInst:       hInst,
		brCanvas:    brCanvas,
		brCard:      brCard,
		brSoft:      brSoft,
		brInputRO:   brInputRO,
		brQR:        brQR,
		brBorder:    brBorder,
		penBorder:   penBorder,
		btnStyles:   make(map[uint32]btnStyle),
		hoverBtnIdx:   -1,
		pressBtnIdx:   -1,
		hoverFileIdx:  -1,
		hoverNoteIdx:   -1,
		lastFileAnchor: -1,
		dropTargetRow:  -1,
		ctxHoverIdx:    -1,
		selectedFiles:  make(map[int]bool),
		hCursorHand: hHand,
	}

	hIcon, _, _ := procLoadIconW.Call(hInst, uintptr(1))
	hCursor, _, _ := procLoadCursorW.Call(0, idcArrow)
	className := utf16Ptr("LiteFerryNativeWinClass")

	wc := wndClassExW{
		cbSize:        uint32(unsafe.Sizeof(wndClassExW{})),
		style:         csHRedraw | csVRedraw | csDblClks,
		lpfnWndProc:   syscall.NewCallback(mainWndProc),
		hInstance:     hInst,
		hIcon:         hIcon,
		hIconSm:       hIcon,
		hCursor:       hCursor,
		hbrBackground: brCanvas,
		lpszClassName: className,
	}
	procRegisterClassExW.Call(uintptr(unsafe.Pointer(&wc)))

	winW := app.s(980)
	winH := app.s(700)
	scrW, _, _ := procGetSystemMetrics.Call(smCxScreen)
	scrH, _, _ := procGetSystemMetrics.Call(smCyScreen)
	posX := (int32(scrW) - winW) / 2
	posY := (int32(scrH) - winH) / 2
	if posX < 20 {
		posX = 20
	}
	if posY < 20 {
		posY = 20
	}

	hwnd, _, _ := procCreateWindowExW.Call(
		0,
		uintptr(unsafe.Pointer(className)),
		uintptr(unsafe.Pointer(utf16Ptr("轻渡 LiteFerry v3.0.4"))),
		wsOverlappedWindow|wsClipChildren,
		uintptr(posX), uintptr(posY), uintptr(winW), uintptr(winH),
		0, 0, hInst, 0,
	)

	app.trayNID = notifyIconDataW{
		cbSize:           uint32(unsafe.Sizeof(notifyIconDataW{})),
		hWnd:             hwnd,
		uID:              1,
		uFlags:           nifMessage | nifIcon | nifTip,
		uCallbackMessage: wmTrayIcon,
		hIcon:            hIcon,
	}
	tip, _ := syscall.UTF16FromString("轻渡 LiteFerry — 点击显示窗口")
	copy(app.trayNID.szTip[:], tip)
	procShellNotifyIconW.Call(nimAdd, uintptr(unsafe.Pointer(&app.trayNID)))

	enableWin11Corners(hwnd)
	procShowWindow.Call(hwnd, swShow)
	procUpdateWindow.Call(hwnd)

	var m msgStruct
	for {
		ret, _, _ := procGetMessageW.Call(uintptr(unsafe.Pointer(&m)), 0, 0, 0)
		if int32(ret) <= 0 {
			break
		}
		// Native Ctrl+A select-all in all EDIT boxes + File Manager shortcuts (F5 / Backspace / Delete)
		if m.message == wmKeyDown && app != nil {
			if m.wParam == 'A' && isCtrlDown() && (m.hwnd == app.editURL || m.hwnd == app.editNoteTtl || m.hwnd == app.editNoteBody || m.hwnd == app.editSiteTitle || m.hwnd == app.editAnn) {
				procSendMessageW.Call(m.hwnd, emSetSel, 0, ^uintptr(0))
				continue
			}
			inEdit := m.hwnd == app.editURL || m.hwnd == app.editNoteTtl || m.hwnd == app.editNoteBody || m.hwnd == app.editSiteTitle || m.hwnd == app.editAnn
			if !inEdit && app.activeTab == 1 {
				if m.wParam == 'A' && isCtrlDown() {
					app.selectAllFiles()
					continue
				} else if m.wParam == vkEscape {
					app.clearFileSelection()
					continue
				} else if m.wParam == vkF5 {
					app.refreshFiles()
					app.refreshNotes(true)
					continue
				} else if m.wParam == vkBack && app.currentRelDir != "" {
					procPostMessageW.Call(app.hwnd, wmCommand, idBtnUpDir, 0)
					continue
				} else if m.wParam == vkDelete && len(app.selectedFiles) > 0 {
					app.deleteSelectedFiles()
					continue
				} else if m.wParam == 0x0D && len(app.selectedFiles) == 1 {
					for idx := range app.selectedFiles {
						app.execFileContextCmd(ctxOpen, []int{idx})
						break
					}
					continue
				}
			}
		}
		procTranslateMessage.Call(uintptr(unsafe.Pointer(&m)))
		procDispatchMessageW.Call(uintptr(unsafe.Pointer(&m)))
	}
}
