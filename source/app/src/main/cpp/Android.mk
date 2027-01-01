LOCAL_PATH := $(call my-dir)

include $(CLEAR_VARS)
LOCAL_MODULE := qplayaec
LOCAL_SRC_FILES := qplay_aec_jni.c \
    speexdsp/mdf.c speexdsp/fftwrap.c speexdsp/kiss_fft.c \
    speexdsp/kiss_fftr.c speexdsp/filterbank.c speexdsp/preprocess.c
LOCAL_C_INCLUDES := $(LOCAL_PATH)/speexdsp $(LOCAL_PATH)/speexdsp/include
LOCAL_CFLAGS := -O2 -DFLOATING_POINT -DUSE_KISS_FFT -DEXPORT= -fvisibility=hidden -ffunction-sections -fdata-sections -Wno-unused-parameter
LOCAL_LDFLAGS := -Wl,--gc-sections -Wl,--hash-style=both -Wl,-z,max-page-size=16384 -Wl,-z,common-page-size=16384
LOCAL_LDLIBS := -lm
include $(BUILD_SHARED_LIBRARY)
