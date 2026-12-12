package main

import (
	"crypto/rand"
	"encoding/hex"
	"encoding/json"
	"fmt"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"time"
)

type ShareConfig struct {
	SiteTitle        string `json:"site_title"`
	Announcement     string `json:"announcement"`
	Port             int    `json:"port"`
	SharedDir        string `json:"shared_dir,omitempty"`
	AllowGuestUpload bool   `json:"allow_guest_upload"`
	AllowGuestDelete bool   `json:"allow_guest_delete"`
	AllowWebSettings bool   `json:"allow_web_settings"`
}

func (c ShareConfig) PublicMap() map[string]any {
	return map[string]any{
		"site_title":         c.SiteTitle,
		"announcement":       c.Announcement,
		"port":               c.Port,
		"allow_guest_upload": c.AllowGuestUpload,
		"allow_guest_delete": c.AllowGuestDelete,
		"allow_web_settings": c.AllowWebSettings,
	}
}

type NoteItem struct {
	ID        string `json:"id"`
	Title     string `json:"title"`
	Content   string `json:"content"`
	OwnerID    string `json:"owner_id,omitempty"`
	OwnerLabel string `json:"owner_label,omitempty"`
	UpdatedAt  int64  `json:"updated_at"`
}

type NotesData struct {
	Version int64      `json:"version"`
	Items   []NoteItem `json:"items"`
}

type OwnerRecord struct {
	OwnerID    string `json:"owner_id"`
	OwnerLabel string `json:"owner_label"`
}

type TemplateMeta struct {
	ID        string `json:"id"`
	Name      string `json:"name"`
	UpdatedAt int64  `json:"updated_at"`
	FileCount int64  `json:"file_count,omitempty"`
	TotalSize int64  `json:"total_size,omitempty"`
}

type Store struct {
	mu           sync.RWMutex
	baseDir      string
	dataDir      string
	configPath   string
	notesPath    string
	tplMetaPath  string
	tplRootDir   string
	ownersPath   string
	fileOwners   map[string]OwnerRecord
	config       ShareConfig
	notes        NotesData
	templates    []TemplateMeta
	qrLoginToken string
}

func sanitizeSafeID(in string) string {
	return strings.Map(func(r rune) rune {
		if (r >= 'a' && r <= 'z') || (r >= 'A' && r <= 'Z') || (r >= '0' && r <= '9') || r == '_' || r == '-' {
			return r
		}
		return -1
	}, in)
}

func defaultDownloadsDir(baseDir string) string {
	if envDir := os.Getenv("LITEFERRY_SHARED_DIR"); envDir != "" {
		return envDir
	}
	if home, err := os.UserHomeDir(); err == nil && home != "" {
		dl := filepath.Join(home, "Downloads")
		if err := os.MkdirAll(dl, 0755); err == nil {
			return dl
		}
	}
	return filepath.Join(baseDir, "Downloads")
}

func NewStore(baseDir string) (*Store, error) {
	dataDir := filepath.Join(baseDir, ".liteferry_data")
	tplRoot := filepath.Join(dataDir, "file_templates")
	defaultShared := defaultDownloadsDir(baseDir)

	for _, d := range []string{dataDir, tplRoot, defaultShared} {
		if err := os.MkdirAll(d, 0755); err != nil {
			return nil, err
		}
	}

	tokenBytes := make([]byte, 12)
	_, _ = rand.Read(tokenBytes)

	s := &Store{
		baseDir:      baseDir,
		dataDir:      dataDir,
		configPath:   filepath.Join(dataDir, "config.json"),
		notesPath:    filepath.Join(dataDir, "notes.json"),
		tplMetaPath:  filepath.Join(dataDir, "templates.json"),
		tplRootDir:   tplRoot,
		ownersPath:   filepath.Join(dataDir, "file_owners.json"),
		fileOwners:   make(map[string]OwnerRecord),
		qrLoginToken: hex.EncodeToString(tokenBytes),
		config: ShareConfig{
			SiteTitle:        "LiteFerry Space",
			Announcement:     "欢迎访问 LiteFerry Space，文件直接保存在 Download 文件夹。",
			Port:             8080,
			SharedDir:        defaultShared,
			AllowGuestUpload: true,
			AllowGuestDelete: false,
			AllowWebSettings: false,
		},
		notes: NotesData{
			Version: 0,
			Items:   []NoteItem{},
		},
		templates: []TemplateMeta{},
	}

	s.loadAll()
	return s, nil
}

func (s *Store) loadAll() {
	if raw, err := os.ReadFile(s.configPath); err == nil {
		var cfg ShareConfig
		if json.Unmarshal(raw, &cfg) == nil {
			migrated := false
			t := strings.TrimSpace(cfg.SiteTitle)
			isLegacy := t == "" ||
				strings.Contains(t, "热点") || strings.Contains(t, "快传") || strings.Contains(t, "会传") ||
				strings.Contains(t, "中心") || strings.Contains(t, "轻渡") ||
				strings.Contains(t, "文件共享") || strings.Contains(t, "共享空间")
			if !isLegacy {
				s.config.SiteTitle = t
			} else {
				s.config.SiteTitle = "LiteFerry Space"
				migrated = true
			}
			ann := cfg.Announcement
			if strings.Contains(ann, "轻渡局域网传输站") || strings.Contains(ann, "热点快传") || strings.Contains(ann, "手机轻渡站") {
				ann = "欢迎访问 LiteFerry Space，文件直接保存在 Download 文件夹。"
				migrated = true
			}
			s.config.Announcement = ann
			if cfg.Port >= 1024 && cfg.Port <= 65535 {
				s.config.Port = cfg.Port
			}
			if strings.TrimSpace(cfg.SharedDir) != "" {
				if err := os.MkdirAll(cfg.SharedDir, 0755); err == nil {
					s.config.SharedDir = cfg.SharedDir
				}
			}
			s.config.AllowGuestUpload = cfg.AllowGuestUpload
			s.config.AllowGuestDelete = cfg.AllowGuestDelete
			s.config.AllowWebSettings = cfg.AllowWebSettings
			if migrated {
				s.saveConfigLocked()
			}
		}
	} else {
		s.saveConfigLocked()
	}

	if raw, err := os.ReadFile(s.notesPath); err == nil {
		var nd NotesData
		if json.Unmarshal(raw, &nd) == nil {
			if nd.Items == nil {
				nd.Items = []NoteItem{}
			}
			s.notes = nd
		}
	}

	if raw, err := os.ReadFile(s.ownersPath); err == nil {
		var om map[string]OwnerRecord
		if json.Unmarshal(raw, &om) == nil && om != nil {
			s.fileOwners = om
		}
	}
	if raw, err := os.ReadFile(s.tplMetaPath); err == nil {
		var tpls []TemplateMeta
		if json.Unmarshal(raw, &tpls) == nil {
			s.templates = tpls
		}
	}
}

func (s *Store) saveConfigLocked() {
	raw, _ := json.MarshalIndent(s.config, "", "  ")
	_ = os.WriteFile(s.configPath, raw, 0644)
}

func (s *Store) saveNotesLocked() {
	raw, _ := json.MarshalIndent(s.notes, "", "  ")
	_ = os.WriteFile(s.notesPath, raw, 0644)
}

func (s *Store) saveTemplatesLocked() {
	raw, _ := json.MarshalIndent(s.templates, "", "  ")
	_ = os.WriteFile(s.tplMetaPath, raw, 0644)
}

func (s *Store) QRLoginToken() string {
	s.mu.RLock()
	defer s.mu.RUnlock()
	return s.qrLoginToken
}

func (s *Store) GetConfig() ShareConfig {
	s.mu.RLock()
	defer s.mu.RUnlock()
	return s.config
}

func (s *Store) GetSharedDir() string {
	s.mu.RLock()
	defer s.mu.RUnlock()
	_ = os.MkdirAll(s.config.SharedDir, 0755)
	return s.config.SharedDir
}

func (s *Store) UpdateConfig(cfg ShareConfig) (ShareConfig, error) {
	s.mu.Lock()
	defer s.mu.Unlock()

	title := strings.TrimSpace(cfg.SiteTitle)
	if title == "" {
		title = "LiteFerry Space"
	}
	if len([]rune(title)) > 80 {
		title = string([]rune(title)[:80])
	}
	ann := strings.TrimSpace(cfg.Announcement)
	if len([]rune(ann)) > 300 {
		ann = string([]rune(ann)[:300])
	}
	port := cfg.Port
	if port < 1024 {
		port = 1024
	}
	if port > 65535 {
		port = 65535
	}

	sharedDir := strings.TrimSpace(cfg.SharedDir)
	if sharedDir == "" {
		sharedDir = s.config.SharedDir
	} else {
		abs, err := filepath.Abs(sharedDir)
		if err != nil {
			return s.config, fmt.Errorf("无效的共享目录路径")
		}
		if err := os.MkdirAll(abs, 0755); err != nil {
			return s.config, fmt.Errorf("无法创建或访问共享目录: %v", err)
		}
		sharedDir = abs
	}

	s.config = ShareConfig{
		SiteTitle:        title,
		Announcement:     ann,
		Port:             port,
		SharedDir:        sharedDir,
		AllowGuestUpload: cfg.AllowGuestUpload,
		AllowGuestDelete: cfg.AllowGuestDelete,
		AllowWebSettings: cfg.AllowWebSettings,
	}
	s.saveConfigLocked()
	return s.config, nil
}

func (s *Store) UpdateDisplayOnlyFromWeb(title, announcement *string) ShareConfig {
	s.mu.Lock()
	defer s.mu.Unlock()
	if title != nil {
		t := strings.TrimSpace(*title)
		if t != "" {
			if len([]rune(t)) > 80 {
				t = string([]rune(t)[:80])
			}
			s.config.SiteTitle = t
		}
	}
	if announcement != nil {
		a := strings.TrimSpace(*announcement)
		if len([]rune(a)) > 300 {
			a = string([]rune(a)[:300])
		}
		s.config.Announcement = a
	}
	s.saveConfigLocked()
	return s.config
}

func (s *Store) GetNotes() NotesData {
	s.mu.RLock()
	defer s.mu.RUnlock()
	items := make([]NoteItem, len(s.notes.Items))
	copy(items, s.notes.Items)
	return NotesData{Version: s.notes.Version, Items: items}
}

func (s *Store) GetNotesVersion() int64 {
	s.mu.RLock()
	defer s.mu.RUnlock()
	return s.notes.Version
}

func (s *Store) UpsertNote(id, title, content, ownerID, ownerLabel string) NotesData {
	s.mu.Lock()
	defer s.mu.Unlock()

	safeTitle := strings.TrimSpace(title)
	if len([]rune(safeTitle)) > 80 {
		safeTitle = string([]rune(safeTitle)[:80])
	}
	if len([]rune(content)) > 100000 {
		content = string([]rune(content)[:100000])
	}
	if safeTitle == "" {
		firstLine := strings.TrimSpace(strings.Split(strings.ReplaceAll(content, "\r\n", "\n"), "\n")[0])
		runes := []rune(firstLine)
		if len(runes) > 24 {
			safeTitle = string(runes[:24]) + "…"
		} else if firstLine == "" {
			safeTitle = "新便签"
		} else {
			safeTitle = firstLine
		}
	}

	now := time.Now().UnixMilli()
	noteID := strings.TrimSpace(id)
	if noteID == "" {
		noteID = fmt.Sprintf("n_%d", now)
	}

	newItems := make([]NoteItem, 0, len(s.notes.Items)+1)
	finalOwnerID := strings.TrimSpace(ownerID)
	if finalOwnerID == "" { finalOwnerID = "host" }
	finalOwnerLbl := strings.TrimSpace(ownerLabel)
	if finalOwnerLbl == "" { finalOwnerLbl = "主机" }
	for _, it := range s.notes.Items {
		if it.ID == noteID && it.OwnerID != "" {
			finalOwnerID = it.OwnerID
			if it.OwnerLabel != "" { finalOwnerLbl = it.OwnerLabel }
			break
		}
	}
	newItems = append(newItems, NoteItem{
		ID:         noteID,
		Title:      safeTitle,
		Content:    content,
		OwnerID:    finalOwnerID,
		OwnerLabel: finalOwnerLbl,
		UpdatedAt:  now,
	})
	for _, it := range s.notes.Items {
		if it.ID != noteID {
			newItems = append(newItems, it)
		}
	}
	s.notes.Items = newItems
	s.notes.Version++
	s.saveNotesLocked()
	return NotesData{Version: s.notes.Version, Items: newItems}
}

func (s *Store) DeleteNote(id string) NotesData {
	s.mu.Lock()
	defer s.mu.Unlock()
	newItems := make([]NoteItem, 0, len(s.notes.Items))
	for _, it := range s.notes.Items {
		if it.ID != id {
			newItems = append(newItems, it)
		}
	}
	s.notes.Items = newItems
	s.notes.Version++
	s.saveNotesLocked()
	return NotesData{Version: s.notes.Version, Items: newItems}
}

func (s *Store) GetTemplateDir(id string) string {
	safe := sanitizeSafeID(id)
	if safe == "" {
		safe = "tpl"
	}
	dir := filepath.Join(s.tplRootDir, safe)
	_ = os.MkdirAll(dir, 0755)
	return dir
}

func (s *Store) ListTemplates() []TemplateMeta {
	s.mu.RLock()
	defer s.mu.RUnlock()
	out := make([]TemplateMeta, 0, len(s.templates))
	for _, t := range s.templates {
		dir := s.GetTemplateDir(t.ID)
		fc, _, sz := CalcDirStats(dir)
		t.FileCount = fc
		t.TotalSize = sz
		out = append(out, t)
	}
	return out
}

func (s *Store) CreateTemplate(name string, copyFromShared bool) (TemplateMeta, error) {
	s.mu.Lock()
	defer s.mu.Unlock()
	n := strings.TrimSpace(name)
	if n == "" {
		return TemplateMeta{}, fmt.Errorf("模版名称不能为空")
	}
	if len([]rune(n)) > 50 {
		n = string([]rune(n)[:50])
	}
	now := time.Now().UnixMilli()
	id := fmt.Sprintf("tpl_%d", now)
	dir := s.GetTemplateDir(id)
	if copyFromShared {
		_, _ = CopyDirContents(s.config.SharedDir, dir)
	}
	meta := TemplateMeta{ID: id, Name: n, UpdatedAt: now}
	s.templates = append([]TemplateMeta{meta}, s.templates...)
	s.saveTemplatesLocked()
	fc, _, sz := CalcDirStats(dir)
	meta.FileCount = fc
	meta.TotalSize = sz
	return meta, nil
}

func (s *Store) RenameTemplate(id, newName string) error {
	s.mu.Lock()
	defer s.mu.Unlock()
	n := strings.TrimSpace(newName)
	if n == "" {
		return fmt.Errorf("模版名称不能为空")
	}
	for i := range s.templates {
		if s.templates[i].ID == id {
			s.templates[i].Name = n
			s.templates[i].UpdatedAt = time.Now().UnixMilli()
			s.saveTemplatesLocked()
			return nil
		}
	}
	return fmt.Errorf("模版不存在")
}

func (s *Store) DeleteTemplate(id string) error {
	s.mu.Lock()
	defer s.mu.Unlock()
	out := make([]TemplateMeta, 0, len(s.templates))
	found := false
	for _, t := range s.templates {
		if t.ID == id {
			found = true
			continue
		}
		out = append(out, t)
	}
	if !found {
		return fmt.Errorf("模版不存在")
	}
	s.templates = out
	s.saveTemplatesLocked()
	_ = os.RemoveAll(s.GetTemplateDir(id))
	return nil
}

func (s *Store) DeployTemplate(id, mode string) (int, error) {
	s.mu.RLock()
	sharedDir := s.config.SharedDir
	exists := false
	for _, t := range s.templates {
		if t.ID == id {
			exists = true
			break
		}
	}
	s.mu.RUnlock()
	if !exists {
		return 0, fmt.Errorf("模版不存在")
	}
	tplDir := s.GetTemplateDir(id)
	if mode == "overwrite" {
		ClearDirContents(sharedDir)
	}
	return CopyDirContents(tplDir, sharedDir)
}

func (s *Store) GetNoteOwnerID(id string) string {
	s.mu.RLock()
	defer s.mu.RUnlock()
	for _, it := range s.notes.Items {
		if it.ID == id {
			if it.OwnerID == "" {
				return "host"
			}
			return it.OwnerID
		}
	}
	return "host"
}

func (s *Store) saveOwnersLocked() {
	raw, _ := json.MarshalIndent(s.fileOwners, "", "  ")
	_ = os.WriteFile(s.ownersPath, raw, 0644)
}

func (s *Store) SetFileOwner(relPath, ownerID, ownerLabel string) {
	if relPath == "" {
		return
	}
	if ownerID == "" {
		ownerID = "host"
	}
	if ownerLabel == "" {
		ownerLabel = "主机"
	}
	s.mu.Lock()
	s.fileOwners[relPath] = OwnerRecord{OwnerID: ownerID, OwnerLabel: ownerLabel}
	s.saveOwnersLocked()
	s.mu.Unlock()
}

func (s *Store) GetFileOwner(relPath string) (string, string) {
	s.mu.RLock()
	defer s.mu.RUnlock()
	if rec, ok := s.fileOwners[relPath]; ok && rec.OwnerID != "" {
		lbl := rec.OwnerLabel
		if lbl == "" {
			lbl = "主机"
		}
		return rec.OwnerID, lbl
	}
	return "host", "主机"
}

func (s *Store) MoveFileOwner(oldRel, newRel string) {
	s.mu.Lock()
	if rec, ok := s.fileOwners[oldRel]; ok {
		delete(s.fileOwners, oldRel)
		s.fileOwners[newRel] = rec
		s.saveOwnersLocked()
	}
	s.mu.Unlock()
}

func (s *Store) RemoveFileOwner(relPath string) {
	s.mu.Lock()
	if _, ok := s.fileOwners[relPath]; ok {
		delete(s.fileOwners, relPath)
		s.saveOwnersLocked()
	}
	s.mu.Unlock()
}
