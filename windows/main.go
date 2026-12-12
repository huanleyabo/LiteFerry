package main

import (
	"fmt"
	"os"
	"path/filepath"
	"time"
)

func main() {
	exePath, err := os.Executable()
	baseDir := "."
	if err == nil {
		baseDir = filepath.Dir(exePath)
	}
	// Allow override for testing
	if envDir := os.Getenv("LITEFERRY_HOME"); envDir != "" {
		baseDir = envDir
	}

	store, err := NewStore(baseDir)
	if err != nil {
		fmt.Fprintf(os.Stderr, "init store failed: %v\n", err)
		os.Exit(1)
	}

	srv, err := NewAppServer(store)
	if err != nil {
		fmt.Fprintf(os.Stderr, "init server failed: %v\n", err)
		os.Exit(1)
	}

	go CleanOrphanCache(store.GetSharedDir(), 30*time.Minute)
	cfg := store.GetConfig()
	if _, err := srv.Start(cfg.Port); err != nil {
		fmt.Fprintf(os.Stderr, "start server failed: %v\n", err)
		os.Exit(1)
	}
	defer srv.Stop()

	RunPlatformLoop(srv)
}
