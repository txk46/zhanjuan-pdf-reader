#!/bin/zsh
# 生成内置的使用指南：tools/guide.html -> app/src/main/assets/guide.pdf
cd "${0:A:h}/.." || exit 1
T=$(mktemp -d)
"/Applications/Google Chrome.app/Contents/MacOS/Google Chrome" --headless --no-pdf-header-footer --generate-pdf-document-outline \
  --virtual-time-budget=8000 --user-data-dir=$T --print-to-pdf=app/src/main/assets/guide.pdf "file://$PWD/tools/guide.html" 2>/dev/null
rm -rf $T; ls -l app/src/main/assets/guide.pdf
