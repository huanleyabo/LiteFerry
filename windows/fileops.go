package main

import (
	"archive/zip"
	"fmt"
	"io"
	"os"
	"path/filepath"
	"sort"
	"strings"
	"time"
)

func sanitizeBadChars(in string) string {
	return strings.Map(func(r rune) rune {
		if r < 0x20 || strings.ContainsRune(`<>:"|?*`, r) {
			return '_'
		}
		return r
	}, in)
}

type FileEntry struct {
	Name    string `json:"name"`
	RelPath string `json:"rel_path"`
	IsDir   bool   `json:"is_dir"`
	Size    *int64 `json:"size"`
	MTime   string `json:"mtime"`
	MTimeMs    int64  `json:"mtime_ms,omitempty"`
	OwnerID    string `json:"owner_id,omitempty"`
	OwnerLabel string `json:"owner_label,omitempty"`
}

func SanitizeFilename(name string) (string, error) {
	base := strings.ReplaceAll(name, "\\", "/")
	if idx := strings.LastIndex(base, "/"); idx >= 0 {
		base = base[idx+1:]
	}
	base = strings.TrimSpace(sanitizeBadChars(base))
	if base == "" || base == "." || base == ".." {
		return "", fmt.Errorf("无效的文件名")
	}
	return base, nil
}

func ResolveSafePath(baseDir, relPath string) (string, error) {
	baseAbs, err := filepath.Abs(baseDir)
	if err != nil {
		return "", err
	}
	baseClean := filepath.Clean(baseAbs)
	rel := strings.ReplaceAll(relPath, "\\", "/")
	rel = strings.TrimLeft(rel, "/")
	target := baseClean
	if rel != "" {
		target = filepath.Clean(filepath.Join(baseClean, filepath.FromSlash(rel)))
	}
	if target != baseClean && !strings.HasPrefix(target, baseClean+string(os.PathSeparator)) {
		return "", fmt.Errorf("禁止访问共享目录之外的路径")
	}
	return target, nil
}

func ToRelativePosix(baseDir, target string) string {
	baseAbs, _ := filepath.Abs(baseDir)
	targetAbs, _ := filepath.Abs(target)
	rel, err := filepath.Rel(baseAbs, targetAbs)
	if err != nil || rel == "." {
		return ""
	}
	return filepath.ToSlash(rel)
}

func UniqueTargetPath(dir, filename string) string {
	p := filepath.Join(dir, filename)
	if _, err := os.Stat(p); os.IsNotExist(err) {
		return p
	}
	ext := filepath.Ext(filename)
	stem := strings.TrimSuffix(filename, ext)
	for i := 1; ; i++ {
		cand := filepath.Join(dir, fmt.Sprintf("%s (%d)%s", stem, i, ext))
		if _, err := os.Stat(cand); os.IsNotExist(err) {
			return cand
		}
	}
}

func ListDirEntries(baseDir, relDir, query, sortBy, order string) ([]FileEntry, string, error) {
	targetDir, err := ResolveSafePath(baseDir, relDir)
	if err != nil {
		return nil, "", err
	}
	info, err := os.Stat(targetDir)
	if err != nil || !info.IsDir() {
		return nil, "", fmt.Errorf("目录不存在")
	}

	items := make([]FileEntry, 0)
	q := strings.ToLower(strings.TrimSpace(query))

	if q != "" {
		_ = filepath.WalkDir(targetDir, func(path string, d os.DirEntry, walkErr error) error {
			if walkErr != nil || path == targetDir {
				return nil
			}
			name := d.Name()
			if strings.HasPrefix(name, ".") {
				if d.IsDir() {
					return filepath.SkipDir
				}
				return nil
			}
			if strings.Contains(strings.ToLower(name), q) {
				fi, err := d.Info()
				if err != nil {
					return nil
				}
				var szPtr *int64
				if !fi.IsDir() {
					sz := fi.Size()
					szPtr = &sz
				}
				items = append(items, FileEntry{
					Name:    name,
					RelPath: ToRelativePosix(baseDir, path),
					IsDir:   fi.IsDir(),
					Size:    szPtr,
					MTime:   fi.ModTime().Format("2006-01-02 15:04:05"),
					MTimeMs: fi.ModTime().UnixMilli(),
				})
			}
			return nil
		})
	} else {
		entries, err := os.ReadDir(targetDir)
		if err != nil {
			return nil, "", err
		}
		for _, d := range entries {
			name := d.Name()
			if strings.HasPrefix(name, ".") {
				continue
			}
			fi, err := d.Info()
			if err != nil {
				continue
			}
			var szPtr *int64
			if !fi.IsDir() {
				sz := fi.Size()
				szPtr = &sz
			}
			items = append(items, FileEntry{
				Name:    name,
				RelPath: ToRelativePosix(baseDir, filepath.Join(targetDir, name)),
				IsDir:   fi.IsDir(),
				Size:    szPtr,
				MTime:   fi.ModTime().Format("2006-01-02 15:04:05"),
				MTimeMs: fi.ModTime().UnixMilli(),
			})
		}
	}

	desc := strings.EqualFold(order, "desc")
	sort.Slice(items, func(i, j int) bool {
		if items[i].IsDir != items[j].IsDir {
			return items[i].IsDir
		}
		var less bool
		switch sortBy {
		case "mtime":
			less = items[i].MTimeMs < items[j].MTimeMs
		case "size":
			si, sj := int64(-1), int64(-1)
			if items[i].Size != nil {
				si = *items[i].Size
			}
			if items[j].Size != nil {
				sj = *items[j].Size
			}
			less = si < sj
		default:
			less = strings.ToLower(items[i].Name) < strings.ToLower(items[j].Name)
		}
		if desc {
			return !less
		}
		return less
	})

	return items, ToRelativePosix(baseDir, targetDir), nil
}

func CalcDirStats(path string) (fileCount, dirCount, totalSize int64) {
	info, err := os.Stat(path)
	if err != nil {
		return 0, 0, 0
	}
	if !info.IsDir() {
		return 1, 0, info.Size()
	}
	_ = filepath.WalkDir(path, func(p string, d os.DirEntry, err error) error {
		if err != nil || p == path {
			return nil
		}
		if strings.HasPrefix(d.Name(), ".") {
			if d.IsDir() {
				return filepath.SkipDir
			}
			return nil
		}
		if d.IsDir() {
			dirCount++
		} else {
			fileCount++
			if fi, e := d.Info(); e == nil {
				totalSize += fi.Size()
			}
		}
		return nil
	})
	return fileCount, dirCount, totalSize
}

func CopyFile(src, dst string) error {
	in, err := os.Open(src)
	if err != nil {
		return err
	}
	defer in.Close()
	if err := os.MkdirAll(filepath.Dir(dst), 0755); err != nil {
		return err
	}
	out, err := os.Create(dst)
	if err != nil {
		return err
	}
	defer out.Close()
	_, err = io.Copy(out, in)
	return err
}

func CopyPathRecursive(src, dst string) error {
	info, err := os.Stat(src)
	if err != nil {
		return err
	}
	if !info.IsDir() {
		return CopyFile(src, dst)
	}
	if err := os.MkdirAll(dst, 0755); err != nil {
		return err
	}
	entries, err := os.ReadDir(src)
	if err != nil {
		return err
	}
	for _, e := range entries {
		if strings.HasPrefix(e.Name(), ".") {
			continue
		}
		if err := CopyPathRecursive(filepath.Join(src, e.Name()), filepath.Join(dst, e.Name())); err != nil {
			return err
		}
	}
	return nil
}

func CopyDirContents(srcDir, dstDir string) (int, error) {
	if err := os.MkdirAll(dstDir, 0755); err != nil {
		return 0, err
	}
	entries, err := os.ReadDir(srcDir)
	if err != nil {
		return 0, err
	}
	count := 0
	for _, e := range entries {
		if strings.HasPrefix(e.Name(), ".") {
			continue
		}
		srcPath := filepath.Join(srcDir, e.Name())
		dstPath := filepath.Join(dstDir, e.Name())
		if e.IsDir() {
			n, err := CopyDirContents(srcPath, dstPath)
			if err != nil {
				return count, err
			}
			count += n
		} else {
			if err := CopyFile(srcPath, dstPath); err != nil {
				return count, err
			}
			count++
		}
	}
	return count, nil
}

func ClearDirContents(dir string) {
	entries, err := os.ReadDir(dir)
	if err != nil {
		return
	}
	for _, e := range entries {
		if strings.HasPrefix(e.Name(), ".") {
			continue
		}
		_ = os.RemoveAll(filepath.Join(dir, e.Name()))
	}
}

func ZipPaths(baseDir string, relPaths []string, outZipPath string) error {
	outFile, err := os.Create(outZipPath)
	if err != nil {
		return err
	}
	defer outFile.Close()
	zw := zip.NewWriter(outFile)
	defer zw.Close()

	for _, rp := range relPaths {
		absPath, err := ResolveSafePath(baseDir, rp)
		if err != nil {
			return err
		}
		info, err := os.Stat(absPath)
		if err != nil {
			continue
		}
		rootName := info.Name()
		if !info.IsDir() {
			if err := addFileToZip(zw, absPath, rootName); err != nil {
				return err
			}
			continue
		}
		err = filepath.WalkDir(absPath, func(p string, d os.DirEntry, walkErr error) error {
			if walkErr != nil {
				return walkErr
			}
			if strings.HasPrefix(d.Name(), ".") && p != absPath {
				if d.IsDir() {
					return filepath.SkipDir
				}
				return nil
			}
			rel, _ := filepath.Rel(absPath, p)
			arcName := rootName
			if rel != "." {
				arcName = filepath.ToSlash(filepath.Join(rootName, rel))
			}
			if d.IsDir() {
				_, err := zw.Create(arcName + "/")
				return err
			}
			return addFileToZip(zw, p, arcName)
		})
		if err != nil {
			return err
		}
	}
	return nil
}

func addFileToZip(zw *zip.Writer, filePath, arcName string) error {
	info, err := os.Stat(filePath)
	if err != nil {
		return err
	}
	hdr, err := zip.FileInfoHeader(info)
	if err != nil {
		return err
	}
	hdr.Name = arcName
	hdr.Method = zip.Deflate
	w, err := zw.CreateHeader(hdr)
	if err != nil {
		return err
	}
	f, err := os.Open(filePath)
	if err != nil {
		return err
	}
	defer f.Close()
	_, err = io.Copy(w, f)
	return err
}

// UnzipSafe extracts a ZIP archive safely with Zip-Slip protection.
func UnzipSafe(zipPath, destDir string) (int, error) {
	r, err := zip.OpenReader(zipPath)
	if err != nil {
		return 0, fmt.Errorf("无法读取 ZIP 文件: %v", err)
	}
	defer r.Close()

	destAbs, err := filepath.Abs(destDir)
	if err != nil {
		return 0, err
	}
	destClean := filepath.Clean(destAbs)
	if err := os.MkdirAll(destClean, 0755); err != nil {
		return 0, err
	}

	extracted := 0
	for _, f := range r.File {
		name := strings.ReplaceAll(f.Name, "\\", "/")
		if strings.HasPrefix(name, "__MACOSX/") || strings.Contains(name, "/._") {
			continue
		}
		target := filepath.Clean(filepath.Join(destClean, filepath.FromSlash(name)))
		if target != destClean && !strings.HasPrefix(target, destClean+string(os.PathSeparator)) {
			return extracted, fmt.Errorf("检测到不安全的压缩包路径: %s", f.Name)
		}
		if f.FileInfo().IsDir() {
			_ = os.MkdirAll(target, 0755)
			continue
		}
		if err := os.MkdirAll(filepath.Dir(target), 0755); err != nil {
			return extracted, err
		}
		rc, err := f.Open()
		if err != nil {
			return extracted, err
		}
		out, err := os.Create(target)
		if err != nil {
			rc.Close()
			return extracted, err
		}
		_, copyErr := io.Copy(out, rc)
		out.Close()
		rc.Close()
		if copyErr != nil {
			return extracted, copyErr
		}
		extracted++
	}
	return extracted, nil
}

func CalcFilesSignature(baseDir string) string {
	var h uint64 = 1469598103934665603
	_ = filepath.WalkDir(baseDir, func(p string, d os.DirEntry, err error) error {
		if err != nil || p == baseDir {
			return nil
		}
		name := d.Name()
		if strings.HasPrefix(name, ".") {
			if d.IsDir() {
				return filepath.SkipDir
			}
			return nil
		}
		var sz int64
		var mt int64
		if fi, e := d.Info(); e == nil {
			sz = fi.Size()
			mt = fi.ModTime().UnixNano()
		}
		rel, _ := filepath.Rel(baseDir, p)
		key := fmt.Sprintf("%s|%v|%d|%d", filepath.ToSlash(rel), d.IsDir(), sz, mt)
		for i := 0; i < len(key); i++ {
			h ^= uint64(key[i])
			h *= 1099511628211
		}
		return nil
	})
	return fmt.Sprintf("%x", h)
}

// CleanOrphanCache removes ONLY leftover .uploading_* temp files (NEVER touches normal files).
func CleanOrphanCache(baseDir string, minAge time.Duration) (int, int64) {
	now := time.Now()
	count := 0
	var freed int64
	_ = filepath.WalkDir(baseDir, func(p string, d os.DirEntry, err error) error {
		if err != nil || p == baseDir {
			return nil
		}
		name := d.Name()
		if d.IsDir() {
			if strings.HasPrefix(name, ".") {
				return filepath.SkipDir
			}
			return nil
		}
		if strings.HasPrefix(name, ".uploading_") {
			if fi, e := d.Info(); e == nil {
				if minAge <= 0 || now.Sub(fi.ModTime()) >= minAge {
					sz := fi.Size()
					if os.Remove(p) == nil {
						count++
						freed += sz
					}
				}
			}
		}
		return nil
	})
	return count, freed
}
