#!/usr/bin/env bash
set -euo pipefail
if command -v x86_64-w64-mingw32-windres >/dev/null 2>&1; then
  x86_64-w64-mingw32-windres --preprocessor=/usr/bin/cpp -i app.rc -O coff -o rsrc_windows_amd64.syso
fi
GOOS=windows GOARCH=amd64 CGO_ENABLED=0 go build \
  -trimpath \
  -ldflags="-H=windowsgui -s -w -buildid=" \
  -o LiteFerry_Windows_x64.exe .
echo "Built LiteFerry_Windows_x64.exe ($(du -h LiteFerry_Windows_x64.exe | cut -f1))"
