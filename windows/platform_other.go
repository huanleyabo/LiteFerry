//go:build !windows

package main

import (
	"fmt"
	"os"
	"os/signal"
	"syscall"
)

func OpenHostWindow(targetURL string) {}

func OpenFolderInExplorer(dir string) {}

func CopyToClipboard(text string) {}

func RunPlatformLoop(srv *AppServer) {
	fmt.Printf("LiteFerry running: LAN=%s HOST=%s\n", srv.PrimaryLanURL(), srv.HostConsoleURL())
	ch := make(chan os.Signal, 1)
	signal.Notify(ch, syscall.SIGINT, syscall.SIGTERM)
	<-ch
}

func QuitApplication() { os.Exit(0) }

func OpenInDefaultBrowser(targetURL string) {}
