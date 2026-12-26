#!/bin/sh
# Needs the MinGW versions of gcc for x86_64 and i686, openssl and osslsigncode.
set -e
cd "$(dirname "$0")"
temporary=$(mktemp -d)
cat >"$temporary/program.c" <<'C'
__declspec(dllexport) int answer(int number) { return number * 42; }
int start(void) { return answer(1); }
C
x86_64-w64-mingw32-gcc -g -nostdlib -Wl,-e,start "$temporary/program.c" -o x64.exe
i686-w64-mingw32-gcc -g -nostdlib -shared -Wl,-e,_start "$temporary/program.c" -o x86.dll
openssl req -x509 -newkey rsa:2048 -nodes -keyout "$temporary/key" -out "$temporary/certificate" -days 3650 \
  -subj "/CN=Repackage test"
rm -f signed.exe
osslsigncode sign -certs "$temporary/certificate" -key "$temporary/key" -h sha256 -in x64.exe -out signed.exe
rm -r "$temporary"
