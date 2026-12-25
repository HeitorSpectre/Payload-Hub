#!/bin/bash
# Builds libhubjxr.so for every phone CPU into app/src/main/jniLibs. Usage: NDK=<ndk folder> native/build.sh
set -e
cd "$(dirname "$0")"
NDK=${NDK:-"/c/Program Files (x86)/Android/AndroidNDK/android-ndk-r23c"}
CC=$(ls "$NDK"/toolchains/llvm/prebuilt/*/bin/clang{,.exe} 2>/dev/null | tail -1)
J=jxrlib
SRC=(hubjxr.c $J/image/sys/{adapthuff,image,strcodec,strPredQuant,strTransform,perfTimerANSI}.c $J/image/decode/{decode,postprocess,segdec,strdec,strInvTransform,strPredQuantDec,JXRTranscode}.c $J/image/encode/{encode,segenc,strenc,strFwdTransform,strPredQuantEnc}.c $J/jxrgluelib/*.c)
for t in arm64-v8a:aarch64-linux-android armeabi-v7a:armv7a-linux-androideabi x86_64:x86_64-linux-android; do (
  out=../app/src/main/jniLibs/${t%%:*}; mkdir -p $out
  "$CC" --target=${t#*:}29 -shared -fPIC -w -O2 -std=gnu99 -fgnu89-inline -D__ANSI__ -DDISABLE_PERF_MEASUREMENT -I$J/common/include -I$J/image/sys -I$J/jxrgluelib \
    -include wchar.h -include stdlib.h -include string.h -ffunction-sections -fdata-sections -fvisibility=hidden \
    -Wl,--gc-sections,-s,-z,max-page-size=16384 -Wl,-soname,libhubjxr.so -o $out/libhubjxr.so "${SRC[@]}" -ljnigraphics -lm
) & done; wait
# native/build.sh test: also builds a command line check of the decoder, one per CPU
if [ "$1" = test ]; then for t in aarch64 x86_64; do
  "$CC" --target=$t-linux-android29 -DSELFTEST -w -O2 $SAN -std=gnu99 -fgnu89-inline -D__ANSI__ -DDISABLE_PERF_MEASUREMENT -I$J/common/include -I$J/image/sys -I$J/jxrgluelib -include wchar.h -include stdlib.h -include string.h -o "$2/jxrtest-$t" "${SRC[@]}" -ljnigraphics -lm &
done; wait; fi
ls -l ../app/src/main/jniLibs/*/
