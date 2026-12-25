// JPEG XR from the PS5 gallery to 8-bit sRGB RGBA. Captures are 10-bit PQ BT.2020 with HDR on, and plain 8-bit BGRA otherwise.
#include <jni.h>
#include <math.h>
#include <android/bitmap.h>
#include "JXRGlue.h"

static unsigned char gGamma[4097];
static float gPq[1024];
static int gReady;

static void tables(void) {
    if (gReady) return;
    for (int i = 0; i < 1024; i++) {
        double p = pow(i / 1023.0, 1 / 78.84375), n = p - 0.8359375;
        gPq[i] = (float)(10000 * pow((n > 0 ? n : 0) / (18.8515625 - 18.6875 * p), 1 / 0.1593017578125) / 203);
    }
    for (int i = 0; i <= 4096; i++) {
        double x = i / 4096.0;
        x *= x; // the table is indexed by sqrt(x), so shadows keep their steps
        gGamma[i] = (unsigned char)(255 * (x <= .0031308 ? 12.92 * x : 1.055 * pow(x, 1 / 2.4) - .055) + .5);
    }
    gReady = 1;
}

static inline unsigned char enc(float x) {
    return x <= 0 ? 0 : x >= 1 ? 255 : gGamma[(int)(sqrtf(x) * 4096)];
}

static inline U32 convert(U32 v, int hdr) {
    if (!hdr) return 0xff000000u | (v & 0xff00) | (v >> 16 & 0xff) | (v & 0xff) << 16;
    float r = gPq[v >> 20 & 1023], g = gPq[v >> 10 & 1023], b = gPq[v & 1023];
    float R = 1.6605f * r - .5876f * g - .0728f * b;
    float G = -.1246f * r + 1.1329f * g - .0083f * b;
    float B = -.0182f * r - .1006f * g + 1.1187f * b;
    float m = R > G ? R : G;
    if (B > m) m = B;
    if (m > .75f) {
        float s = (.75f + .25f * (1 - expf((.75f - m) * 4))) / m;
        R *= s; G *= s; B *= s;
    }
    return 0xff000000u | (U32)enc(B) << 16 | (U32)enc(G) << 8 | enc(R);
}

// Decodes into a new buffer of w * h pixels, stride w * 4. The caller frees it.
static U8 *pixels(void *src, size_t len, I32 *w, I32 *h, int *hdr) {
    PKFactory *factory = NULL; PKCodecFactory *codec = NULL; PKImageDecode *dec = NULL; struct WMPStream *stream = NULL;
    U8 *buf = NULL, *out = NULL; ERR err = WMP_errSuccess; PKPixelFormatGUID fmt; const PKIID *iid = NULL; PKPixelInfo info;
    Call(PKCreateFactory(&factory, PK_SDK_VERSION));
    Call(PKCreateCodecFactory(&codec, WMP_SDK_VERSION));
    Call(factory->CreateStreamFromMemory(&stream, src, len));
    Call(GetImageDecodeIID(".jxr", &iid));
    Call(codec->CreateCodec(iid, (void **)&dec));
    Call(dec->Initialize(dec, stream));
    dec->fStreamOwner = 0;
    Call(dec->GetPixelFormat(dec, &fmt));
    Call(dec->GetSize(dec, w, h));
    *hdr = IsEqualGUID(&fmt, &GUID_PKPixelFormat32bppRGB101010);
    if ((!*hdr && !IsEqualGUID(&fmt, &GUID_PKPixelFormat32bppBGRA) && !IsEqualGUID(&fmt, &GUID_PKPixelFormat32bppBGR)) || *w <= 0 || *h <= 0 || (long long)*w * *h > 40000000) goto Cleanup;
    info.pGUIDPixFmt = &fmt;
    Call(PixelFormatLookup(&info, LOOKUP_FORWARD));
    dec->WMP.wmiSCP.bfBitstreamFormat = SPATIAL;
    dec->WMP.wmiSCP.uAlphaMode = 0;
    dec->WMP.wmiSCP.sbSubband = SB_ALL;
    dec->WMP.bIgnoreOverlap = FALSE;
    if (!*hdr) dec->WMP.wmiI.bRGB = 0;
    dec->WMP.wmiI.cfColorFormat = info.cfColorFormat;
    dec->WMP.wmiI.bdBitDepth = info.bdBitDepth;
    dec->WMP.wmiI.cBitsPerUnit = info.cbitUnit;
    dec->WMP.wmiI.cThumbnailWidth = dec->WMP.wmiI.cWidth;
    dec->WMP.wmiI.cThumbnailHeight = dec->WMP.wmiI.cHeight;
    dec->WMP.wmiI.bSkipFlexbits = FALSE;
    dec->WMP.wmiI.cROILeftX = dec->WMP.wmiI.cROITopY = 0;
    dec->WMP.wmiI.cROIWidth = *w;
    dec->WMP.wmiI.cROIHeight = *h;
    dec->WMP.wmiI.oOrientation = O_NONE;
    // the codec can write whole macroblocks, so leave room for the padded edge
    if (posix_memalign((void **)&buf, 128, (size_t)(*w + 32) * 4 * (*h + 32))) { buf = NULL; goto Cleanup; }
    PKRect rc = {0, 0, *w, *h};
    Call(dec->Copy(dec, &rc, buf, (U32)*w * 4));
    out = buf;
Cleanup:
    if (!out) free(buf);
    if (dec) dec->Release(&dec);
    if (stream) stream->Close(&stream);
    if (codec) codec->Release(&codec);
    if (factory) factory->Release(&factory);
    return out;
}

#ifdef SELFTEST
int main(int c, char **v) {
    for (int i = 1; i < c; i++) {
        static char b[8000000]; FILE *f = fopen(v[i], "rb"); size_t n = fread(b, 1, sizeof b, f); fclose(f);
        I32 w = 0, h = 0; int hdr = 0; U8 *p = pixels(b, n, &w, &h, &hdr); unsigned long long s[3] = {0};
        tables();
        if (p) for (int k = 0; k < w * h; k++) { U32 q = convert(((U32 *)p)[k], hdr); s[0] += q & 255; s[1] += q >> 8 & 255; s[2] += q >> 16 & 255; }
        printf("%s %dx%d %s %llu %llu %llu\n", v[i], (int)w, (int)h, p ? "ok" : "FAILED", s[0] / (w * h + 1), s[1] / (w * h + 1), s[2] / (w * h + 1));
        if (p && getenv("PPM")) {
            f = fopen(getenv("PPM"), "wb"); fprintf(f, "P6 %d %d 255\n", (int)w, (int)h);
            for (int k = 0; k < w * h; k++) { U32 q = convert(((U32 *)p)[k], hdr); fwrite(&q, 1, 3, f); }
            fclose(f);
        }
        free(p);
    }
    return 0;
}
#else
// Returns a Bitmap at 1/step of the original size, or null when the data is not a JPEG XR we know.
JNIEXPORT jobject JNICALL Java_app_payloadhub_media_Jxr_decode(JNIEnv *env, jclass cls, jbyteArray data, jint step) {
    jsize len = (*env)->GetArrayLength(env, data);
    jbyte *src = (*env)->GetByteArrayElements(env, data, NULL);
    if (!src) return NULL;
    I32 w = 0, h = 0; int hdr = 0;
    U8 *buf = pixels(src, (size_t)len, &w, &h, &hdr);
    (*env)->ReleaseByteArrayElements(env, data, src, JNI_ABORT);
    if (!buf) return NULL;
    tables();
    if (step < 1) step = 1;
    int ow = w / step, oh = h / step;
    jclass bc = (*env)->FindClass(env, "android/graphics/Bitmap"), cc = (*env)->FindClass(env, "android/graphics/Bitmap$Config");
    jobject cfg = (*env)->GetStaticObjectField(env, cc, (*env)->GetStaticFieldID(env, cc, "ARGB_8888", "Landroid/graphics/Bitmap$Config;"));
    jobject out = (*env)->CallStaticObjectMethod(env, bc, (*env)->GetStaticMethodID(env, bc, "createBitmap", "(IILandroid/graphics/Bitmap$Config;)Landroid/graphics/Bitmap;"), ow, oh, cfg);
    AndroidBitmapInfo info; void *px;
    // out of memory reaches Kotlin as an exception
    if ((*env)->ExceptionCheck(env) || !out || AndroidBitmap_getInfo(env, out, &info) || AndroidBitmap_lockPixels(env, out, &px)) { free(buf); return NULL; }
    for (int y = 0; y < oh; y++) {
        const U32 *s = (const U32 *)(buf + (size_t)y * step * w * 4);
        U32 *d = (U32 *)((U8 *)px + (size_t)y * info.stride);
        for (int x = 0; x < ow; x++) d[x] = convert(s[x * step], hdr);
    }
    AndroidBitmap_unlockPixels(env, out);
    free(buf);
    return out;
}
#endif
