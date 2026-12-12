package main

import (
	"bytes"
	"compress/gzip"
	"context"
	"embed"
	"encoding/json"
	"fmt"
	"io"
	"mime"
	"net"
	"net/http"
	"net/url"
	"os"
	"path/filepath"
	"sort"
	"strconv"
	"strings"
	"sync"
	"sync/atomic"
	"time"
)

//go:embed assets/index.html.gz LiteFerry.ico
var embeddedAssets embed.FS

var uploadBufPool = sync.Pool{
	New: func() any {
		b := make([]byte, 512*1024)
		return &b
	},
}

type clientSession struct {
	deviceKey string
	lastSeen  time.Time
}

type AppServer struct {
	store          *Store
	indexHTML      []byte
	indexHTMLGzip  []byte
	faviconICO     []byte
	mu             sync.Mutex
	httpServer     *http.Server
	runningPort    int
	sharingEnabled atomic.Bool

	presenceMu sync.Mutex
	activeTabs map[string]clientSession
}

func NewAppServer(store *Store) (*AppServer, error) {
	idxGz, err := embeddedAssets.ReadFile("assets/index.html.gz")
	if err != nil {
		return nil, err
	}
	gr, err := gzip.NewReader(bytes.NewReader(idxGz))
	if err != nil {
		return nil, err
	}
	idx, err := io.ReadAll(gr)
	_ = gr.Close()
	if err != nil {
		return nil, err
	}
	fav, _ := embeddedAssets.ReadFile("LiteFerry.ico")

	s := &AppServer{
		store:         store,
		indexHTML:     idx,
		indexHTMLGzip: idxGz,
		faviconICO:    fav,
		activeTabs:    make(map[string]clientSession),
	}
	s.sharingEnabled.Store(true)
	return s, nil
}

func (s *AppServer) Start(port int) (int, error) {
	s.mu.Lock()
	defer s.mu.Unlock()

	if s.httpServer != nil {
		ctx, cancel := context.WithTimeout(context.Background(), 2*time.Second)
		_ = s.httpServer.Shutdown(ctx)
		cancel()
		s.httpServer = nil
	}

	var ln net.Listener
	var err error
	actualPort := port
	for attempt := 0; attempt < 20; attempt++ {
		ln, err = net.Listen("tcp4", fmt.Sprintf("0.0.0.0:%d", actualPort))
		if err == nil {
			break
		}
		actualPort++
	}
	if err != nil {
		return 0, err
	}

	s.runningPort = actualPort
	srv := &http.Server{
		Handler:           s,
		ReadHeaderTimeout: 30 * time.Second,
		IdleTimeout:       120 * time.Second,
	}
	s.httpServer = srv

	go func() {
		_ = srv.Serve(tunedListener{ln})
	}()

	return actualPort, nil
}

type tunedListener struct {
	net.Listener
}

func (l tunedListener) Accept() (net.Conn, error) {
	c, err := l.Listener.Accept()
	if err == nil {
		if tc, ok := c.(*net.TCPConn); ok {
			_ = tc.SetNoDelay(true)
			_ = tc.SetKeepAlive(true)
			_ = tc.SetKeepAlivePeriod(30 * time.Second)
			_ = tc.SetReadBuffer(1024 * 1024)
			_ = tc.SetWriteBuffer(1024 * 1024)
		}
	}
	return c, err
}

func (s *AppServer) Stop() {
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.httpServer != nil {
		ctx, cancel := context.WithTimeout(context.Background(), 2*time.Second)
		_ = s.httpServer.Shutdown(ctx)
		cancel()
		s.httpServer = nil
	}
}

func (s *AppServer) RunningPort() int {
	s.mu.Lock()
	defer s.mu.Unlock()
	return s.runningPort
}

func (s *AppServer) PrimaryLanURL() string {
	ips := GetLanIPs()
	port := s.RunningPort()
	if len(ips) > 0 {
		return fmt.Sprintf("http://%s:%d", ips[0], port)
	}
	return fmt.Sprintf("http://127.0.0.1:%d", port)
}

func (s *AppServer) HostConsoleURL() string {
	return fmt.Sprintf("http://127.0.0.1:%d/host", s.RunningPort())
}


func requesterIdentity(r *http.Request) (string, string) {
	cid := strings.TrimSpace(r.Header.Get("X-Client-Id"))
	if cid == "" {
		cid = strings.TrimSpace(r.URL.Query().Get("cid"))
	}
	if cid == "" {
		if isLoopbackRequest(r) {
			return "host", "主机"
		}
		return "guest", "访客"
	}
	if cid == "host" {
		return "host", "主机"
	}
	var alnum []rune
	for _, ch := range cid {
		if (ch >= '0' && ch <= '9') || (ch >= 'a' && ch <= 'z') || (ch >= 'A' && ch <= 'Z') {
			alnum = append(alnum, ch)
		}
	}
	tail := string(alnum)
	if len(tail) > 4 {
		tail = tail[len(tail)-4:]
	}
	tail = strings.ToUpper(tail)
	if tail == "" {
		return cid, "访客"
	}
	return cid, "访客·" + tail
}

func (s *AppServer) attachOwners(items []FileEntry) {
	for i := range items {
		oid, olbl := s.store.GetFileOwner(items[i].RelPath)
		items[i].OwnerID = oid
		items[i].OwnerLabel = olbl
	}
}

func isLoopbackRequest(r *http.Request) bool {
	host, _, err := net.SplitHostPort(r.RemoteAddr)
	if err != nil {
		host = r.RemoteAddr
	}
	ip := net.ParseIP(strings.Trim(host, "[]"))
	return ip != nil && ip.IsLoopback()
}

func (s *AppServer) recordPresence(r *http.Request) {
	cid := r.Header.Get("X-Client-Id")
	if cid == "" {
		cid = r.URL.Query().Get("cid")
	}
	if cid == "" {
		return
	}
	tid := r.Header.Get("X-Tab-Id")
	if tid == "" {
		tid = r.URL.Query().Get("tid")
	}
	if tid == "" {
		tid = "default"
	}
	host, _, err := net.SplitHostPort(r.RemoteAddr)
	if err != nil {
		host = r.RemoteAddr
	}
	deviceKey := host + "|" + cid
	tabKey := deviceKey + "#" + tid

	s.presenceMu.Lock()
	s.activeTabs[tabKey] = clientSession{deviceKey: deviceKey, lastSeen: time.Now()}
	s.presenceMu.Unlock()
}

func (s *AppServer) removePresence(r *http.Request) {
	cid := r.Header.Get("X-Client-Id")
	if cid == "" {
		cid = r.URL.Query().Get("cid")
	}
	if cid == "" {
		return
	}
	tid := r.Header.Get("X-Tab-Id")
	if tid == "" {
		tid = r.URL.Query().Get("tid")
	}
	host, _, err := net.SplitHostPort(r.RemoteAddr)
	if err != nil {
		host = r.RemoteAddr
	}
	prefix := host + "|" + cid + "#"

	s.presenceMu.Lock()
	if tid != "" {
		delete(s.activeTabs, prefix+tid)
	} else {
		for k := range s.activeTabs {
			if strings.HasPrefix(k, prefix) {
				delete(s.activeTabs, k)
			}
		}
	}
	s.presenceMu.Unlock()
}

func (s *AppServer) GetOnlineCount() int {
	now := time.Now()
	unique := make(map[string]struct{})
	s.presenceMu.Lock()
	for k, v := range s.activeTabs {
		if now.Sub(v.lastSeen) > 10*time.Second {
			delete(s.activeTabs, k)
		} else {
			unique[v.deviceKey] = struct{}{}
		}
	}
	s.presenceMu.Unlock()
	return len(unique)
}

func (s *AppServer) hasQRToken(r *http.Request) bool {
	tok := r.Header.Get("X-Login-Token")
	return tok != "" && tok == s.store.QRLoginToken()
}

func (s *AppServer) ServeHTTP(w http.ResponseWriter, r *http.Request) {
	path := r.URL.Path

	if r.Method == http.MethodGet && path == "/favicon.ico" {
		w.Header().Set("Content-Type", "image/x-icon")
		w.Header().Set("Cache-Control", "public, max-age=86400")
		w.WriteHeader(http.StatusOK)
		_, _ = w.Write(s.faviconICO)
		return
	}

	// Host-only management console & APIs (strictly loopback)
	if path == "/host" || strings.HasPrefix(path, "/api/host/") {
		if !isLoopbackRequest(r) {
			writeJSON(w, http.StatusForbidden, map[string]any{"error": "控制台仅限本机访问"})
			return
		}
		s.serveHost(w, r)
		return
	}

	// If LAN sharing is paused, block non-loopback requests
	if !s.sharingEnabled.Load() && !isLoopbackRequest(r) {
		writeJSON(w, http.StatusServiceUnavailable, map[string]any{"error": "主机已暂停局域网共享"})
		return
	}

	if path == "/api/leave" {
		s.removePresence(r)
		writeJSON(w, http.StatusOK, map[string]any{"ok": true})
		return
	}

	if strings.HasPrefix(path, "/api/") {
		s.recordPresence(r)
	}

	switch {
	case r.Method == http.MethodGet && (path == "/" || path == "/index.html"):
		w.Header().Set("Content-Type", "text/html; charset=utf-8")
		w.Header().Set("Cache-Control", "no-store")
		if strings.Contains(strings.ToLower(r.Header.Get("Accept-Encoding")), "gzip") {
			w.Header().Set("Content-Encoding", "gzip")
			w.WriteHeader(http.StatusOK)
			_, _ = w.Write(s.indexHTMLGzip)
		} else {
			w.WriteHeader(http.StatusOK)
			_, _ = w.Write(s.indexHTML)
		}

	case r.Method == http.MethodGet && path == "/api/ping":
		writeJSON(w, http.StatusOK, map[string]any{
			"ok":            true,
			"online_count":  s.GetOnlineCount(),
			"notes_version": s.store.GetNotesVersion(),
			"files_version": CalcFilesSignature(s.store.GetSharedDir()),
		})

	case r.Method == http.MethodGet && path == "/api/notes":
		nd := s.store.GetNotes()
		writeJSON(w, http.StatusOK, map[string]any{
			"items":   nd.Items,
			"version": nd.Version,
		})

	case r.Method == http.MethodPost && path == "/api/notes":
		var body struct {
			ID      string `json:"id"`
			Title   string `json:"title"`
			Content string `json:"content"`
		}
		if err := json.NewDecoder(io.LimitReader(r.Body, 1<<20)).Decode(&body); err != nil {
			writeJSON(w, http.StatusBadRequest, map[string]any{"error": "请求格式无效"})
			return
		}
		oid, olbl := requesterIdentity(r)
		nd := s.store.UpsertNote(body.ID, body.Title, body.Content, oid, olbl)
		writeJSON(w, http.StatusOK, map[string]any{
			"ok":      true,
			"items":   nd.Items,
			"version": nd.Version,
		})

	case r.Method == http.MethodDelete && path == "/api/notes":
		id := r.URL.Query().Get("id")
		reqID, _ := requesterIdentity(r)
		if reqID != "host" && !s.store.GetConfig().AllowGuestDelete {
			writeJSON(w, http.StatusForbidden, map[string]any{"error": "主机未开启网页端删除权限"})
			return
		}
		nd := s.store.DeleteNote(id)
		writeJSON(w, http.StatusOK, map[string]any{
			"ok":      true,
			"items":   nd.Items,
			"version": nd.Version,
		})

	case r.Method == http.MethodGet && path == "/api/qr-login":
		tok := r.URL.Query().Get("token")
		if tok != "" && tok == s.store.QRLoginToken() {
			writeJSON(w, http.StatusOK, map[string]any{"ok": true})
		} else {
			writeJSON(w, http.StatusUnauthorized, map[string]any{"error": "二维码登录凭证无效或已过期"})
		}

	case r.Method == http.MethodGet && path == "/api/info":
		cfg := s.store.GetConfig()
		port := s.RunningPort()
		ips := GetLanIPs()
		urls := make([]string, 0, len(ips))
		for _, ip := range ips {
			urls = append(urls, fmt.Sprintf("http://%s:%d", ip, port))
		}
		writeJSON(w, http.StatusOK, map[string]any{
			"config":       cfg.PublicMap(),
			"lan_urls":     urls,
			"running_port": port,
			"online_count": s.GetOnlineCount(),
		})

	case r.Method == http.MethodGet && path == "/api/files":
		rel := r.URL.Query().Get("path")
		items, normPath, err := ListDirEntries(s.store.GetSharedDir(), rel, "", "name", "asc")
		if err != nil {
			status := http.StatusNotFound
			if strings.Contains(err.Error(), "禁止") {
				status = http.StatusForbidden
			}
			writeJSON(w, status, map[string]any{"error": err.Error()})
			return
		}
		s.attachOwners(items)
		writeJSON(w, http.StatusOK, map[string]any{
			"path":  normPath,
			"items": items,
		})

	case r.Method == http.MethodGet && strings.HasPrefix(path, "/download/"):
		relRaw := strings.TrimPrefix(path, "/download/")
		rel, err := url.PathUnescape(relRaw)
		if err != nil {
			rel = relRaw
		}
		inline := r.URL.Query().Get("inline") == "1"
		s.serveFileDownload(w, r, s.store.GetSharedDir(), rel, inline)

	case r.Method == http.MethodPost && path == "/api/upload":
		cfg := s.store.GetConfig()
		if !cfg.AllowGuestUpload && !s.hasQRToken(r) && !isLoopbackRequest(r) {
			writeJSON(w, http.StatusForbidden, map[string]any{"error": "主机未开启访客上传权限"})
			return
		}
		s.handleRawUpload(w, r, s.store.GetSharedDir(), r.URL.Query().Get("path"))

	case r.Method == http.MethodPost && path == "/api/mkdir":
		cfg := s.store.GetConfig()
		if !cfg.AllowGuestUpload && !s.hasQRToken(r) && !isLoopbackRequest(r) {
			writeJSON(w, http.StatusForbidden, map[string]any{"error": "主机未开启访客上传权限"})
			return
		}
		var body struct {
			Path string `json:"path"`
			Name string `json:"name"`
		}
		if err := json.NewDecoder(io.LimitReader(r.Body, 1<<20)).Decode(&body); err != nil {
			writeJSON(w, http.StatusBadRequest, map[string]any{"error": "请求格式无效"})
			return
		}
		s.handleMkdirInBase(w, s.store.GetSharedDir(), body.Path, body.Name)

	case r.Method == http.MethodDelete && path == "/api/files":
		reqID, _ := requesterIdentity(r)
		rel := r.URL.Query().Get("path")
		baseDir := s.store.GetSharedDir()
		target, err := ResolveSafePath(baseDir, rel)
		if err != nil {
			writeJSON(w, http.StatusForbidden, map[string]any{"error": err.Error()})
			return
		}
		baseAbs, _ := filepath.Abs(baseDir)
		if filepath.Clean(target) == filepath.Clean(baseAbs) {
			writeJSON(w, http.StatusForbidden, map[string]any{"error": "不能删除根目录"})
			return
		}
		if _, err := os.Stat(target); os.IsNotExist(err) {
			writeJSON(w, http.StatusNotFound, map[string]any{"error": "文件或目录不存在"})
			return
		}
		targetRel := ToRelativePosix(baseDir, target)
		if reqID != "host" && !s.store.GetConfig().AllowGuestDelete {
			writeJSON(w, http.StatusForbidden, map[string]any{"error": "主机未开启网页端删除权限"})
			return
		}
		if err := os.RemoveAll(target); err != nil {
			writeJSON(w, http.StatusInternalServerError, map[string]any{"error": "删除失败: " + err.Error()})
			return
		}
		s.store.RemoveFileOwner(targetRel)
		writeJSON(w, http.StatusOK, map[string]any{"message": "删除成功"})

	case r.Method == http.MethodPost && path == "/api/settings":
		cfg := s.store.GetConfig()
		if !cfg.AllowWebSettings && !isLoopbackRequest(r) {
			writeJSON(w, http.StatusForbidden, map[string]any{"error": "主机未开启网页端设置权限（请在轻渡控制台修改）"})
			return
		}
		var body struct {
			SiteTitle    *string `json:"site_title"`
			Announcement *string `json:"announcement"`
		}
		if err := json.NewDecoder(io.LimitReader(r.Body, 1<<20)).Decode(&body); err != nil {
			writeJSON(w, http.StatusBadRequest, map[string]any{"error": "请求格式无效"})
			return
		}
		updated := s.store.UpdateDisplayOnlyFromWeb(body.SiteTitle, body.Announcement)
		writeJSON(w, http.StatusOK, map[string]any{
			"message": "设置已保存",
			"config":  updated.PublicMap(),
		})


	case r.Method == http.MethodPost && path == "/api/rename":
		cfg := s.store.GetConfig()
		if !cfg.AllowGuestUpload && !s.hasQRToken(r) && !isLoopbackRequest(r) {
			writeJSON(w, http.StatusForbidden, map[string]any{"error": "主机未开启网页端修改权限"})
			return
		}
		var body struct {
			RelPath string `json:"rel_path"`
			NewName string `json:"new_name"`
		}
		if err := json.NewDecoder(io.LimitReader(r.Body, 1<<16)).Decode(&body); err != nil {
			writeJSON(w, http.StatusBadRequest, map[string]any{"error": "请求格式无效"})
			return
		}
		base := s.store.GetSharedDir()
		src, err := ResolveSafePath(base, body.RelPath)
		if err != nil {
			writeJSON(w, http.StatusForbidden, map[string]any{"error": err.Error()})
			return
		}
		safeName, err := SanitizeFilename(body.NewName)
		if err != nil {
			writeJSON(w, http.StatusBadRequest, map[string]any{"error": err.Error()})
			return
		}
		dst := filepath.Join(filepath.Dir(src), safeName)
		if _, err := os.Stat(dst); err == nil {
			writeJSON(w, http.StatusConflict, map[string]any{"error": "同名文件或文件夹已存在"})
			return
		}
		if err := os.Rename(src, dst); err != nil {
			writeJSON(w, http.StatusInternalServerError, map[string]any{"error": "重命名失败: " + err.Error()})
			return
		}
		writeJSON(w, http.StatusOK, map[string]any{"ok": true, "name": safeName})

	case r.Method == http.MethodPost && path == "/api/edit-text":
		cfg := s.store.GetConfig()
		if !cfg.AllowGuestUpload && !s.hasQRToken(r) && !isLoopbackRequest(r) {
			writeJSON(w, http.StatusForbidden, map[string]any{"error": "主机未开启网页端修改权限"})
			return
		}
		var body struct {
			RelPath string `json:"rel_path"`
			Content string `json:"content"`
		}
		if err := json.NewDecoder(io.LimitReader(r.Body, 2<<20)).Decode(&body); err != nil {
			writeJSON(w, http.StatusBadRequest, map[string]any{"error": "请求格式无效"})
			return
		}
		target, err := ResolveSafePath(s.store.GetSharedDir(), body.RelPath)
		if err != nil {
			writeJSON(w, http.StatusForbidden, map[string]any{"error": err.Error()})
			return
		}
		_, statErr := os.Stat(target)
		if err := os.WriteFile(target, []byte(body.Content), 0644); err != nil {
			writeJSON(w, http.StatusInternalServerError, map[string]any{"error": "保存失败: " + err.Error()})
			return
		}
		if os.IsNotExist(statErr) {
			oid, olbl := requesterIdentity(r)
			s.store.SetFileOwner(ToRelativePosix(s.store.GetSharedDir(), target), oid, olbl)
		}
		writeJSON(w, http.StatusOK, map[string]any{"ok": true, "size": len(body.Content)})

	case r.Method == http.MethodPost && path == "/api/unzip":
		cfg := s.store.GetConfig()
		if !cfg.AllowGuestUpload && !s.hasQRToken(r) && !isLoopbackRequest(r) {
			writeJSON(w, http.StatusForbidden, map[string]any{"error": "主机未开启网页端修改权限"})
			return
		}
		var body struct {
			RelPath string `json:"rel_path"`
		}
		if err := json.NewDecoder(io.LimitReader(r.Body, 1<<16)).Decode(&body); err != nil {
			writeJSON(w, http.StatusBadRequest, map[string]any{"error": "请求格式无效"})
			return
		}
		zipPath, err := ResolveSafePath(s.store.GetSharedDir(), body.RelPath)
		if err != nil {
			writeJSON(w, http.StatusForbidden, map[string]any{"error": err.Error()})
			return
		}
		folderName := strings.TrimSuffix(filepath.Base(zipPath), filepath.Ext(zipPath))
		if folderName == "" {
			folderName = "extracted"
		}
		destDir := UniqueTargetPath(filepath.Dir(zipPath), folderName)
		count, err := UnzipSafe(zipPath, destDir)
		if err != nil {
			writeJSON(w, http.StatusBadRequest, map[string]any{"error": err.Error()})
			return
		}
		writeJSON(w, http.StatusOK, map[string]any{"ok": true, "count": count, "folder": filepath.Base(destDir)})

	case r.Method == http.MethodPost && path == "/api/batch":
		cfg := s.store.GetConfig()
		var body struct {
			Action  string   `json:"action"`
			Paths   []string `json:"paths"`
			DestDir string   `json:"dest_dir"`
			ZipName string   `json:"zip_name"`
		}
		if err := json.NewDecoder(io.LimitReader(r.Body, 1<<20)).Decode(&body); err != nil {
			writeJSON(w, http.StatusBadRequest, map[string]any{"error": "请求格式无效"})
			return
		}
		if body.Action == "delete" {
			// Per-device ownership enforced below
		} else if !cfg.AllowGuestUpload && !s.hasQRToken(r) && !isLoopbackRequest(r) {
			writeJSON(w, http.StatusForbidden, map[string]any{"error": "主机未开启网页端修改权限"})
			return
		}
		base := s.store.GetSharedDir()
		switch body.Action {
		case "delete":
			reqID, _ := requesterIdentity(r)
			if reqID != "host" && !s.store.GetConfig().AllowGuestDelete {
				writeJSON(w, http.StatusForbidden, map[string]any{"error": "主机未开启网页端删除权限"})
				return
			}
			baseAbs, _ := filepath.Abs(base)
			deleted := 0
			for _, rp := range body.Paths {
				p, err := ResolveSafePath(base, rp)
				if err != nil || filepath.Clean(p) == filepath.Clean(baseAbs) {
					continue
				}
				relP := ToRelativePosix(base, p)
				if os.RemoveAll(p) == nil {
					s.store.RemoveFileOwner(relP)
					deleted++
				}
			}
			writeJSON(w, http.StatusOK, map[string]any{"ok": true, "count": deleted})
		case "copy", "move":
			dstDirAbs, err := ResolveSafePath(base, body.DestDir)
			if err != nil {
				writeJSON(w, http.StatusForbidden, map[string]any{"error": err.Error()})
				return
			}
			done := 0
			for _, rp := range body.Paths {
				src, err := ResolveSafePath(base, rp)
				if err != nil || dstDirAbs == src || strings.HasPrefix(dstDirAbs, src+string(os.PathSeparator)) {
					continue
				}
				dst := UniqueTargetPath(dstDirAbs, filepath.Base(src))
				if body.Action == "move" {
					if err := os.Rename(src, dst); err != nil {
						if CopyPathRecursive(src, dst) == nil {
							_ = os.RemoveAll(src)
							done++
						}
					} else {
						done++
					}
				} else if CopyPathRecursive(src, dst) == nil {
					done++
				}
			}
			writeJSON(w, http.StatusOK, map[string]any{"ok": true, "count": done})
		case "zip":
			dstDirAbs, err := ResolveSafePath(base, body.DestDir)
			if err != nil {
				writeJSON(w, http.StatusForbidden, map[string]any{"error": err.Error()})
				return
			}
			zName := strings.TrimSpace(body.ZipName)
			if zName == "" {
				zName = fmt.Sprintf("打包_%s.zip", time.Now().Format("0102_1504"))
			}
			if !strings.HasSuffix(strings.ToLower(zName), ".zip") {
				zName += ".zip"
			}
			safeZip, err := SanitizeFilename(zName)
			if err != nil {
				writeJSON(w, http.StatusBadRequest, map[string]any{"error": err.Error()})
				return
			}
			outZip := UniqueTargetPath(dstDirAbs, safeZip)
			if err := ZipPaths(base, body.Paths, outZip); err != nil {
				writeJSON(w, http.StatusInternalServerError, map[string]any{"error": "压缩失败: " + err.Error()})
				return
			}
			writeJSON(w, http.StatusOK, map[string]any{"ok": true, "name": filepath.Base(outZip)})
		default:
			writeJSON(w, http.StatusBadRequest, map[string]any{"error": "不支持的操作"})
		}

	default:
		writeJSON(w, http.StatusNotFound, map[string]any{"error": "接口不存在"})
	}
}

// ========== Host Console APIs (Loopback Only) ==========

func (s *AppServer) resolveScopeBase(scope, tplID string) (string, error) {
	if scope == "template" {
		if strings.TrimSpace(tplID) == "" {
			return "", fmt.Errorf("缺少模版 ID")
		}
		return s.store.GetTemplateDir(tplID), nil
	}
	return s.store.GetSharedDir(), nil
}

func (s *AppServer) serveHost(w http.ResponseWriter, r *http.Request) {
	path := r.URL.Path

	switch {
	case r.Method == http.MethodGet && path == "/host":
		w.Header().Set("Content-Type", "text/html; charset=utf-8")
		w.Header().Set("Cache-Control", "no-store")
		w.WriteHeader(http.StatusOK)
		http.Redirect(w, r, "/", http.StatusFound)

	case r.Method == http.MethodGet && path == "/api/host/state":
		cfg := s.store.GetConfig()
		ips := GetLanIPs()
		port := s.RunningPort()
		urls := make([]string, 0, len(ips))
		for _, ip := range ips {
			urls = append(urls, fmt.Sprintf("http://%s:%d", ip, port))
		}
		primaryURL := fmt.Sprintf("http://127.0.0.1:%d", port)
		if len(urls) > 0 {
			primaryURL = urls[0]
		}
		nd := s.store.GetNotes()
		writeJSON(w, http.StatusOK, map[string]any{
			"config":          cfg,
			"running_port":    port,
			"sharing_enabled": s.sharingEnabled.Load(),
			"online_count":    s.GetOnlineCount(),
			"lan_ips":         ips,
			"lan_urls":        urls,
			"primary_url":     primaryURL,
			"qr_token":        s.store.QRLoginToken(),
			"templates":       s.store.ListTemplates(),
			"notes":           nd.Items,
			"notes_version":   nd.Version,
			"files_version":   CalcFilesSignature(s.store.GetSharedDir()),
		})

	case r.Method == http.MethodGet && path == "/api/host/qr":
		target := r.URL.Query().Get("url")
		if target == "" {
			target = s.PrimaryLanURL()
		}
		svg := GenerateQRSVG(target)
		w.Header().Set("Content-Type", "image/svg+xml; charset=utf-8")
		w.Header().Set("Cache-Control", "no-store")
		w.WriteHeader(http.StatusOK)
		_, _ = w.Write([]byte(svg))

	case r.Method == http.MethodPost && path == "/api/host/toggle":
		var body struct {
			Enabled bool `json:"enabled"`
		}
		if err := json.NewDecoder(io.LimitReader(r.Body, 1<<16)).Decode(&body); err != nil {
			writeJSON(w, http.StatusBadRequest, map[string]any{"error": "请求格式无效"})
			return
		}
		s.sharingEnabled.Store(body.Enabled)
		writeJSON(w, http.StatusOK, map[string]any{
			"ok":              true,
			"sharing_enabled": s.sharingEnabled.Load(),
		})

	case r.Method == http.MethodPost && path == "/api/host/settings":
		var body ShareConfig
		if err := json.NewDecoder(io.LimitReader(r.Body, 1<<20)).Decode(&body); err != nil {
			writeJSON(w, http.StatusBadRequest, map[string]any{"error": "请求格式无效"})
			return
		}
		oldPort := s.RunningPort()
		updated, err := s.store.UpdateConfig(body)
		if err != nil {
			writeJSON(w, http.StatusBadRequest, map[string]any{"error": err.Error()})
			return
		}
		needRestart := updated.Port != oldPort
		writeJSON(w, http.StatusOK, map[string]any{
			"ok":           true,
			"config":       updated,
			"need_restart": needRestart,
			"new_host_url": fmt.Sprintf("http://127.0.0.1:%d/host", updated.Port),
		})
		if needRestart {
			go func(p int) {
				time.Sleep(250 * time.Millisecond)
				_, _ = s.Start(p)
			}(updated.Port)
		}

	case r.Method == http.MethodPost && path == "/api/host/open-url":
		var body struct { URL string `json:"url"` }
		_ = json.NewDecoder(io.LimitReader(r.Body, 1<<16)).Decode(&body)
		if body.URL == "" { body.URL = s.PrimaryLanURL() }
		OpenInDefaultBrowser(body.URL)
		writeJSON(w, http.StatusOK, map[string]any{"ok": true})

	case r.Method == http.MethodPost && path == "/api/host/open-folder":
		var body struct {
			Scope string `json:"scope"`
			TplID string `json:"tpl_id"`
			Path  string `json:"path"`
		}
		_ = json.NewDecoder(io.LimitReader(r.Body, 1<<16)).Decode(&body)
		base, err := s.resolveScopeBase(body.Scope, body.TplID)
		if err != nil {
			writeJSON(w, http.StatusBadRequest, map[string]any{"error": err.Error()})
			return
		}
		target, err := ResolveSafePath(base, body.Path)
		if err != nil {
			target = base
		}
		OpenFolderInExplorer(target)
		writeJSON(w, http.StatusOK, map[string]any{"ok": true, "path": target})

	case r.Method == http.MethodGet && path == "/api/host/files":
		q := r.URL.Query()
		base, err := s.resolveScopeBase(q.Get("scope"), q.Get("tpl_id"))
		if err != nil {
			writeJSON(w, http.StatusBadRequest, map[string]any{"error": err.Error()})
			return
		}
		items, normPath, err := ListDirEntries(base, q.Get("path"), q.Get("q"), q.Get("sort"), q.Get("order"))
		if err != nil {
			writeJSON(w, http.StatusNotFound, map[string]any{"error": err.Error()})
			return
		}
		s.attachOwners(items)
		writeJSON(w, http.StatusOK, map[string]any{
			"path":  normPath,
			"items": items,
		})

	case r.Method == http.MethodPost && path == "/api/host/upload":
		q := r.URL.Query()
		base, err := s.resolveScopeBase(q.Get("scope"), q.Get("tpl_id"))
		if err != nil {
			writeJSON(w, http.StatusBadRequest, map[string]any{"error": err.Error()})
			return
		}
		s.handleRawUpload(w, r, base, q.Get("path"))

	case r.Method == http.MethodPost && path == "/api/host/mkdir":
		var body struct {
			Scope string `json:"scope"`
			TplID string `json:"tpl_id"`
			Path  string `json:"path"`
			Name  string `json:"name"`
		}
		if err := json.NewDecoder(io.LimitReader(r.Body, 1<<16)).Decode(&body); err != nil {
			writeJSON(w, http.StatusBadRequest, map[string]any{"error": "请求格式无效"})
			return
		}
		base, err := s.resolveScopeBase(body.Scope, body.TplID)
		if err != nil {
			writeJSON(w, http.StatusBadRequest, map[string]any{"error": err.Error()})
			return
		}
		s.handleMkdirInBase(w, base, body.Path, body.Name)

	case r.Method == http.MethodPost && path == "/api/host/rename":
		var body struct {
			Scope   string `json:"scope"`
			TplID   string `json:"tpl_id"`
			RelPath string `json:"rel_path"`
			NewName string `json:"new_name"`
		}
		if err := json.NewDecoder(io.LimitReader(r.Body, 1<<16)).Decode(&body); err != nil {
			writeJSON(w, http.StatusBadRequest, map[string]any{"error": "请求格式无效"})
			return
		}
		base, err := s.resolveScopeBase(body.Scope, body.TplID)
		if err != nil {
			writeJSON(w, http.StatusBadRequest, map[string]any{"error": err.Error()})
			return
		}
		src, err := ResolveSafePath(base, body.RelPath)
		if err != nil {
			writeJSON(w, http.StatusForbidden, map[string]any{"error": err.Error()})
			return
		}
		safeName, err := SanitizeFilename(body.NewName)
		if err != nil {
			writeJSON(w, http.StatusBadRequest, map[string]any{"error": err.Error()})
			return
		}
		dst := filepath.Join(filepath.Dir(src), safeName)
		if _, err := os.Stat(dst); err == nil {
			writeJSON(w, http.StatusConflict, map[string]any{"error": "同名文件或文件夹已存在"})
			return
		}
		if err := os.Rename(src, dst); err != nil {
			writeJSON(w, http.StatusInternalServerError, map[string]any{"error": "重命名失败: " + err.Error()})
			return
		}
		writeJSON(w, http.StatusOK, map[string]any{"ok": true, "name": safeName})

	case r.Method == http.MethodPost && path == "/api/host/batch":
		var body struct {
			Scope   string   `json:"scope"`
			TplID   string   `json:"tpl_id"`
			Action  string   `json:"action"` // delete, copy, move, zip
			Paths   []string `json:"paths"`
			DestDir string   `json:"dest_dir"`
			ZipName string   `json:"zip_name"`
		}
		if err := json.NewDecoder(io.LimitReader(r.Body, 1<<20)).Decode(&body); err != nil {
			writeJSON(w, http.StatusBadRequest, map[string]any{"error": "请求格式无效"})
			return
		}
		base, err := s.resolveScopeBase(body.Scope, body.TplID)
		if err != nil {
			writeJSON(w, http.StatusBadRequest, map[string]any{"error": err.Error()})
			return
		}
		if len(body.Paths) == 0 {
			writeJSON(w, http.StatusBadRequest, map[string]any{"error": "请先选择文件或文件夹"})
			return
		}

		switch body.Action {
		case "delete":
			baseAbs, _ := filepath.Abs(base)
			deleted := 0
			for _, rp := range body.Paths {
				p, err := ResolveSafePath(base, rp)
				if err != nil || filepath.Clean(p) == filepath.Clean(baseAbs) {
					continue
				}
				relP := ToRelativePosix(base, p)
				if os.RemoveAll(p) == nil {
					s.store.RemoveFileOwner(relP)
					deleted++
				}
			}
			writeJSON(w, http.StatusOK, map[string]any{"ok": true, "count": deleted})

		case "copy", "move":
			dstDirAbs, err := ResolveSafePath(base, body.DestDir)
			if err != nil {
				writeJSON(w, http.StatusForbidden, map[string]any{"error": err.Error()})
				return
			}
			done := 0
			for _, rp := range body.Paths {
				src, err := ResolveSafePath(base, rp)
				if err != nil {
					continue
				}
				if dstDirAbs == src || strings.HasPrefix(dstDirAbs, src+string(os.PathSeparator)) {
					continue
				}
				dst := UniqueTargetPath(dstDirAbs, filepath.Base(src))
				if body.Action == "move" {
					if err := os.Rename(src, dst); err != nil {
						if CopyPathRecursive(src, dst) == nil {
							_ = os.RemoveAll(src)
							done++
						}
					} else {
						done++
					}
				} else {
					if CopyPathRecursive(src, dst) == nil {
						done++
					}
				}
			}
			writeJSON(w, http.StatusOK, map[string]any{"ok": true, "count": done})

		case "zip":
			dstDirAbs, err := ResolveSafePath(base, body.DestDir)
			if err != nil {
				writeJSON(w, http.StatusForbidden, map[string]any{"error": err.Error()})
				return
			}
			zName := strings.TrimSpace(body.ZipName)
			if zName == "" {
				zName = fmt.Sprintf("打包_%s.zip", time.Now().Format("0102_1504"))
			}
			if !strings.HasSuffix(strings.ToLower(zName), ".zip") {
				zName += ".zip"
			}
			safeZip, err := SanitizeFilename(zName)
			if err != nil {
				writeJSON(w, http.StatusBadRequest, map[string]any{"error": err.Error()})
				return
			}
			outZip := UniqueTargetPath(dstDirAbs, safeZip)
			if err := ZipPaths(base, body.Paths, outZip); err != nil {
				writeJSON(w, http.StatusInternalServerError, map[string]any{"error": "压缩失败: " + err.Error()})
				return
			}
			writeJSON(w, http.StatusOK, map[string]any{"ok": true, "name": filepath.Base(outZip)})

		default:
			writeJSON(w, http.StatusBadRequest, map[string]any{"error": "不支持的批量操作"})
		}

	case r.Method == http.MethodPost && path == "/api/host/unzip":
		var body struct {
			Scope   string `json:"scope"`
			TplID   string `json:"tpl_id"`
			RelPath string `json:"rel_path"`
		}
		if err := json.NewDecoder(io.LimitReader(r.Body, 1<<16)).Decode(&body); err != nil {
			writeJSON(w, http.StatusBadRequest, map[string]any{"error": "请求格式无效"})
			return
		}
		base, err := s.resolveScopeBase(body.Scope, body.TplID)
		if err != nil {
			writeJSON(w, http.StatusBadRequest, map[string]any{"error": err.Error()})
			return
		}
		zipPath, err := ResolveSafePath(base, body.RelPath)
		if err != nil {
			writeJSON(w, http.StatusForbidden, map[string]any{"error": err.Error()})
			return
		}
		folderName := strings.TrimSuffix(filepath.Base(zipPath), filepath.Ext(zipPath))
		if folderName == "" {
			folderName = "extracted"
		}
		destDir := UniqueTargetPath(filepath.Dir(zipPath), folderName)
		count, err := UnzipSafe(zipPath, destDir)
		if err != nil {
			writeJSON(w, http.StatusBadRequest, map[string]any{"error": err.Error()})
			return
		}
		writeJSON(w, http.StatusOK, map[string]any{"ok": true, "count": count, "folder": filepath.Base(destDir)})

	case r.Method == http.MethodGet && path == "/api/host/props":
		q := r.URL.Query()
		base, err := s.resolveScopeBase(q.Get("scope"), q.Get("tpl_id"))
		if err != nil {
			writeJSON(w, http.StatusBadRequest, map[string]any{"error": err.Error()})
			return
		}
		target, err := ResolveSafePath(base, q.Get("path"))
		if err != nil {
			writeJSON(w, http.StatusForbidden, map[string]any{"error": err.Error()})
			return
		}
		fi, err := os.Stat(target)
		if err != nil {
			writeJSON(w, http.StatusNotFound, map[string]any{"error": "文件或目录不存在"})
			return
		}
		fc, dc, sz := CalcDirStats(target)
		writeJSON(w, http.StatusOK, map[string]any{
			"name":       fi.Name(),
			"is_dir":     fi.IsDir(),
			"full_path":  target,
			"mtime":      fi.ModTime().Format("2006-01-02 15:04:05"),
			"file_count": fc,
			"dir_count":  dc,
			"total_size": sz,
		})

	case r.Method == http.MethodGet && path == "/api/host/preview":
		q := r.URL.Query()
		base, err := s.resolveScopeBase(q.Get("scope"), q.Get("tpl_id"))
		if err != nil {
			writeJSON(w, http.StatusBadRequest, map[string]any{"error": err.Error()})
			return
		}
		s.serveFileDownload(w, r, base, q.Get("path"), true)

	case r.Method == http.MethodPost && path == "/api/host/templates":
		var body struct {
			Action         string `json:"action"` // create, rename, delete, deploy
			ID             string `json:"id"`
			Name           string `json:"name"`
			CopyFromShared bool   `json:"copy_from_shared"`
			Mode           string `json:"mode"` // overwrite, append
		}
		if err := json.NewDecoder(io.LimitReader(r.Body, 1<<16)).Decode(&body); err != nil {
			writeJSON(w, http.StatusBadRequest, map[string]any{"error": "请求格式无效"})
			return
		}
		switch body.Action {
		case "create":
			meta, err := s.store.CreateTemplate(body.Name, body.CopyFromShared)
			if err != nil {
				writeJSON(w, http.StatusBadRequest, map[string]any{"error": err.Error()})
				return
			}
			writeJSON(w, http.StatusOK, map[string]any{"ok": true, "template": meta, "templates": s.store.ListTemplates()})
		case "rename":
			if err := s.store.RenameTemplate(body.ID, body.Name); err != nil {
				writeJSON(w, http.StatusBadRequest, map[string]any{"error": err.Error()})
				return
			}
			writeJSON(w, http.StatusOK, map[string]any{"ok": true, "templates": s.store.ListTemplates()})
		case "delete":
			if err := s.store.DeleteTemplate(body.ID); err != nil {
				writeJSON(w, http.StatusBadRequest, map[string]any{"error": err.Error()})
				return
			}
			writeJSON(w, http.StatusOK, map[string]any{"ok": true, "templates": s.store.ListTemplates()})
		case "deploy":
			n, err := s.store.DeployTemplate(body.ID, body.Mode)
			if err != nil {
				writeJSON(w, http.StatusBadRequest, map[string]any{"error": err.Error()})
				return
			}
			writeJSON(w, http.StatusOK, map[string]any{"ok": true, "copied": n})
		default:
			writeJSON(w, http.StatusBadRequest, map[string]any{"error": "不支持的模版操作"})
		}


	case r.Method == http.MethodPost && path == "/api/host/clean-cache":
		cnt, freed := CleanOrphanCache(s.store.GetSharedDir(), 0)
		writeJSON(w, http.StatusOK, map[string]any{"ok": true, "count": cnt, "freed": freed})

	case r.Method == http.MethodPost && path == "/api/host/quit":
		writeJSON(w, http.StatusOK, map[string]any{"ok": true})
		go func() {
			time.Sleep(120 * time.Millisecond)
			QuitApplication()
		}()

	default:
		writeJSON(w, http.StatusNotFound, map[string]any{"error": "控制台接口不存在"})
	}
}

func (s *AppServer) handleRawUpload(w http.ResponseWriter, r *http.Request, baseDir, relDir string) {
	rawName := r.Header.Get("X-Filename")
	if strings.TrimSpace(rawName) == "" {
		writeJSON(w, http.StatusBadRequest, map[string]any{"error": "缺少 X-Filename 请求头"})
		return
	}
	decoded, err := url.QueryUnescape(rawName)
	if err != nil {
		decoded = rawName
	}
	filename, err := SanitizeFilename(decoded)
	if err != nil {
		writeJSON(w, http.StatusBadRequest, map[string]any{"error": err.Error()})
		return
	}
	targetDir, err := ResolveSafePath(baseDir, relDir)
	if err != nil {
		writeJSON(w, http.StatusForbidden, map[string]any{"error": err.Error()})
		return
	}
	fi, err := os.Stat(targetDir)
	if err != nil || !fi.IsDir() {
		writeJSON(w, http.StatusNotFound, map[string]any{"error": "目标目录不存在"})
		return
	}

	destPath := UniqueTargetPath(targetDir, filename)
	tmpPath := filepath.Join(targetDir, fmt.Sprintf(".uploading_%d_%s", time.Now().UnixNano(), filename))
	f, err := os.Create(tmpPath)
	if err != nil {
		writeJSON(w, http.StatusInternalServerError, map[string]any{"error": "无法创建临时文件: " + err.Error()})
		return
	}
	bufPtr := uploadBufPool.Get().(*[]byte)
	written, copyErr := io.CopyBuffer(f, r.Body, *bufPtr)
	uploadBufPool.Put(bufPtr)
	closeErr := f.Close()
	if copyErr != nil || closeErr != nil {
		_ = os.Remove(tmpPath)
		writeJSON(w, http.StatusInternalServerError, map[string]any{"error": "保存文件失败"})
		return
	}
	if err := os.Rename(tmpPath, destPath); err != nil {
		if err2 := CopyFile(tmpPath, destPath); err2 != nil {
			_ = os.Remove(tmpPath)
			writeJSON(w, http.StatusInternalServerError, map[string]any{"error": "落盘失败: " + err2.Error()})
			return
		}
		_ = os.Remove(tmpPath)
	}

	relOut := ToRelativePosix(baseDir, destPath)
	if filepath.Clean(baseDir) == filepath.Clean(s.store.GetSharedDir()) {
		oid, olbl := requesterIdentity(r)
		s.store.SetFileOwner(relOut, oid, olbl)
	}
	writeJSON(w, http.StatusCreated, map[string]any{
		"message":  "上传成功",
		"name":     filepath.Base(destPath),
		"rel_path": relOut,
		"size":     written,
	})
}

func (s *AppServer) handleMkdirInBase(w http.ResponseWriter, baseDir, relDir, name string) {
	safeName, err := SanitizeFilename(name)
	if err != nil {
		writeJSON(w, http.StatusBadRequest, map[string]any{"error": err.Error()})
		return
	}
	combined := safeName
	if strings.TrimSpace(relDir) != "" {
		combined = strings.TrimRight(relDir, "/") + "/" + safeName
	}
	target, err := ResolveSafePath(baseDir, combined)
	if err != nil {
		writeJSON(w, http.StatusForbidden, map[string]any{"error": err.Error()})
		return
	}
	if _, err := os.Stat(target); err == nil {
		writeJSON(w, http.StatusConflict, map[string]any{"error": "同名文件夹已存在"})
		return
	}
	if err := os.MkdirAll(target, 0755); err != nil {
		writeJSON(w, http.StatusInternalServerError, map[string]any{"error": "创建文件夹失败: " + err.Error()})
		return
	}
	writeJSON(w, http.StatusCreated, map[string]any{"message": "创建成功", "name": safeName})
}

func (s *AppServer) serveFileDownload(w http.ResponseWriter, r *http.Request, baseDir, relPath string, inline bool) {
	target, err := ResolveSafePath(baseDir, relPath)
	if err != nil {
		writeJSON(w, http.StatusForbidden, map[string]any{"error": err.Error()})
		return
	}
	fi, err := os.Stat(target)
	if err != nil || fi.IsDir() {
		writeJSON(w, http.StatusNotFound, map[string]any{"error": "文件不存在"})
		return
	}
	f, err := os.Open(target)
	if err != nil {
		writeJSON(w, http.StatusInternalServerError, map[string]any{"error": "无法读取文件"})
		return
	}
	defer f.Close()

	filename := fi.Name()
	ext := strings.ToLower(filepath.Ext(filename))
	mimeType := mime.TypeByExtension(ext)
	if mimeType == "" {
		switch ext {
		case ".md", ".txt", ".log", ".json", ".xml", ".yaml", ".yml", ".csv", ".ini", ".cfg":
			mimeType = "text/plain; charset=utf-8"
		case ".mp4":
			mimeType = "video/mp4"
		case ".webm":
			mimeType = "video/webm"
		case ".mp3":
			mimeType = "audio/mpeg"
		case ".wav":
			mimeType = "audio/wav"
		case ".webp":
			mimeType = "image/webp"
		default:
			mimeType = "application/octet-stream"
		}
	}
	dispType := "attachment"
	if inline {
		dispType = "inline"
	}
	asciiFallback := strings.Map(func(r rune) rune {
		if r >= 0x20 && r <= 0x7e && r != '"' {
			return r
		}
		return '_'
	}, filename)
	utf8Name := strings.ReplaceAll(url.PathEscape(filename), "+", "%20")

	w.Header().Set("Content-Type", mimeType)
	w.Header().Set("Content-Disposition", fmt.Sprintf(`%s; filename="%s"; filename*=UTF-8''%s`, dispType, asciiFallback, utf8Name))
	w.Header().Set("Cache-Control", "no-store")
	http.ServeContent(w, r, filename, fi.ModTime(), f)
}

func writeJSON(w http.ResponseWriter, status int, payload any) {
	raw, _ := json.Marshal(payload)
	w.Header().Set("Content-Type", "application/json; charset=utf-8")
	w.Header().Set("Cache-Control", "no-store")
	w.Header().Set("Content-Length", strconv.Itoa(len(raw)))
	w.WriteHeader(status)
	_, _ = w.Write(raw)
}

func GetLanIPs() []string {
	type cand struct {
		ip    string
		score int
	}
	var cands []cand
	ifaces, err := net.Interfaces()
	if err != nil {
		return nil
	}
	for _, iface := range ifaces {
		if iface.Flags&net.FlagUp == 0 || iface.Flags&net.FlagLoopback != 0 {
			continue
		}
		lname := strings.ToLower(iface.Name)
		// Deprioritize virtual adapters (WSL, Hyper-V, VirtualBox, VMware, Docker)
		isVirtual := strings.Contains(lname, "vethernet") ||
			strings.Contains(lname, "wsl") ||
			strings.Contains(lname, "vmware") ||
			strings.Contains(lname, "virtual") ||
			strings.Contains(lname, "docker") ||
			strings.Contains(lname, "loopback")

		addrs, err := iface.Addrs()
		if err != nil {
			continue
		}
		for _, a := range addrs {
			ipNet, ok := a.(*net.IPNet)
			if !ok {
				continue
			}
			ip4 := ipNet.IP.To4()
			if ip4 == nil || ip4.IsLoopback() || ip4.IsLinkLocalUnicast() {
				continue
			}
			ipStr := ip4.String()
			score := 10
			if strings.HasPrefix(ipStr, "192.168.") {
				score = 100
			} else if strings.HasPrefix(ipStr, "10.") {
				score = 80
			} else if strings.HasPrefix(ipStr, "172.") {
				score = 60
			}
			if strings.Contains(lname, "wi-fi") || strings.Contains(lname, "wlan") || strings.Contains(lname, "无线") {
				score += 25
			} else if strings.Contains(lname, "ethernet") || strings.Contains(lname, "以太网") || strings.Contains(lname, "eth") {
				score += 15
			}
			if isVirtual {
				score -= 90
			}
			cands = append(cands, cand{ip: ipStr, score: score})
		}
	}
	sort.Slice(cands, func(i, j int) bool {
		if cands[i].score != cands[j].score {
			return cands[i].score > cands[j].score
		}
		return cands[i].ip < cands[j].ip
	})
	seen := make(map[string]bool)
	out := make([]string, 0, len(cands))
	for _, c := range cands {
		if !seen[c.ip] {
			seen[c.ip] = true
			out = append(out, c.ip)
		}
	}
	return out
}
