#!/bin/bash
# Builds the helper that runs on the console. Needs the source of 7-Zip and, for the console, the PS5 payload SDK.
# usage: build.sh linux|ps5   with SEVENZIP=<7-Zip source> and PS5_PAYLOAD_SDK=<sdk>
set -e
HERE=$(cd "$(dirname "$0")" && pwd); D=$SEVENZIP/CPP/7zip/Bundles/PayloadHub
mkdir -p "$D/src"
cp -u "$HERE/makefile.gcc" "$D/"; cp -u "$HERE"/src/* "$D/src/"
# threads of the console get a small stack, and the engine needs more
grep -q setstacksize "$SEVENZIP/C/Threads.c" || sed -i 's/^  ret = pthread_attr_setdetachstate(&attr, PTHREAD_CREATE_JOINABLE);/&\n  if (!ret) ret = pthread_attr_setstacksize(\&attr, (size_t)2 << 20);/' "$SEVENZIP/C/Threads.c"
# the console's processor has neither of these instructions, and its compiler has no names for them
grep -q __SCE__ "$SEVENZIP/CPP/7zip/Crypto/MyAes.cpp" || sed -i 's/(__clang_major__ >= 8)/& \&\& !defined(__SCE__)/' "$SEVENZIP/C/Aes.c" "$SEVENZIP/C/AesOpt.c" "$SEVENZIP/CPP/7zip/Crypto/MyAes.cpp"
grep -q __SCE__ "$SEVENZIP/C/Sha512.c" || sed -i 's/(Z7_LLVM_CLANG_VERSION  >= 170001)/& \&\& !defined(__SCE__)/' "$SEVENZIP/C/Sha512.c" "$SEVENZIP/C/Sha512Opt.c"
cd "$D"
J=${JOBS:-2}
if [ "$1" = ps5 ]; then make -f makefile.gcc -j$J O=_ps5 HUB_FLAGS=-std=c++17 LIB2="-lpthread -ldl -lSceAppInstUtil" CC="$PS5_PAYLOAD_SDK/bin/prospero-clang" CXX="$PS5_PAYLOAD_SDK/bin/prospero-clang++"; mkdir -p "$HERE/out"; cp _ps5/payloadhub "$HERE/out/payloadhub.elf"
else make -f makefile.gcc -j$J O=_linux HUB_FLAGS=-std=c++17; fi
