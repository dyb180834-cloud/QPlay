/*
 * QPlay CarLink 通话软件 AEC JNI 桥接（原创实现，链接 BSD-3-Clause 许可的 SpeexDSP）。
 *
 * 设计要点（2026-12-31 v2 实车回声问题修订）：
 * - 下行参考经 nativePushRef 写入环形缓冲；首次采集时先【预填参考】攒够 lag_samples（目标参考滞后，
 *   覆盖下行队列剩余排队 + AudioTrack/DSP 播放链路延迟，使参考块不晚于扬声器回声），预填期间上行发静音，
 *   一旦启动 AEC 则游标【每帧固定前进 frame_size】，与麦克风物理时钟严格 1:1 同步，绝不因欠载少前进造成永久错位。
 * - 每个麦克风通道 = Speex MDF 线性回声消除 + Speex preprocess 残余回声抑制（通过 SET_ECHO_STATE
 *   关联 speex_echo_get_residual 的泄漏估计，静默期抑制 -40dB、双讲/活跃期抑制 -22dB，另加 -12dB 轻降噪，不开 AGC 防残余回声被放大）。
 * - 输出样本数严格等于输入样本数，不改变回传手机的数据格式；支持 16k/32kHz 单通道或 1～4 通道。
 */
#include <jni.h>
#include <pthread.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>

#include <speex/speex_echo.h>
#include <speex/speex_preprocess.h>

#define REF_RING_CAP 131072   /* 2 的幂：32kHz 下 4 秒 / 16kHz 下 8 秒参考容量 */
#define REF_MASK     (REF_RING_CAP - 1)
#define MAX_CHANNELS 4
#define SUB_FRAMES   1024    /* 单次循环最多处理 1024 帧 */
#define STAGE_CAP    (SUB_FRAMES * MAX_CHANNELS)

typedef struct {
    int frame_size;
    int rate;
    int nb_mic;
    int lag_samples;
    int max_lag_samples;
    int max_prime_samples;
    int priming_done;

    SpeexEchoState *echo[MAX_CHANNELS];
    SpeexPreprocessState *pp[MAX_CHANNELS];
    short *ring;
    int64_t ref_w;   /* 已写入参考总样本数 */
    int64_t ref_r;   /* 下次要读的参考样本序号（<0 表示尚未完成预填对齐） */

    short *mic_buf[MAX_CHANNELS];
    int mic_count;   /* 每声道在 mic_buf 中的待处理样本数 */
    short *out_buf[MAX_CHANNELS];
    int out_count;   /* 每声道在 out_buf 中已处理待输出的样本数 */

    short work_ref[2048];
    short work_mic[2048];
    short work_out[2048];
    short in_stage[STAGE_CAP];
    short out_stage[STAGE_CAP];

    uint64_t frames_done;
    uint64_t ref_underruns;
    uint64_t prime_blocks;
    pthread_mutex_t lock;
} AecCtx;

static void push_mono_to_ring(AecCtx *c, const short *src, int n) {
    for (int i = 0; i < n; i++) {
        c->ring[(size_t)(c->ref_w & REF_MASK)] = src[i];
        c->ref_w++;
    }
    /* 极端保护：读游标落后写指针超过半环（防被覆盖），仅当完成预填后发生时才推进读游标 */
    if (c->ref_r >= 0 && (c->ref_w - c->ref_r) > (REF_RING_CAP / 2)) {
        c->ref_r = c->ref_w - c->lag_samples;
    }
}

static void run_aec_frames(AecCtx *c, int total_frames) {
    for (int off = 0; off < total_frames; off += SUB_FRAMES) {
        int batch = total_frames - off;
        if (batch > SUB_FRAMES) batch = SUB_FRAMES;

        /* 1) 新到交错输入拆成各声道顺序块并追加到 mic_buf */
        for (int i = 0; i < batch; i++) {
            for (int ch = 0; ch < c->nb_mic; ch++) {
                c->mic_buf[ch][c->mic_count + i] = c->in_stage[(off + i) * c->nb_mic + ch];
            }
        }
        c->mic_count += batch;

        /* 2) 预填阶段：攒够目标参考滞后量（或参考迟迟不来达到 600ms 超时）才启动 AEC，预填期间发静音 */
        if (!c->priming_done) {
            if (c->ref_w >= c->lag_samples || c->mic_count >= c->max_prime_samples) {
                c->ref_r = c->ref_w - c->lag_samples;
                if (c->ref_r < 0) c->ref_r = 0;
                c->priming_done = 1;
            } else {
                memset(c->out_stage, 0, (size_t)(batch * c->nb_mic) * sizeof(short));
                c->mic_count = 0;
                c->out_count = 0;
                c->prime_blocks++;
                continue;
            }
        }

        int processed = 0;
        while (c->mic_count - processed >= c->frame_size) {
            /* 仅在积压极端失控（超过 1.2s）时紧急回拉游标；正常波动绝不跳变游标 */
            if (c->ref_w - c->ref_r > c->max_lag_samples) {
                c->ref_r = c->ref_w - c->lag_samples;
            }
            int missing = 0;
            int64_t base = c->ref_r;
            int64_t lowValid = c->ref_w - (int64_t)REF_RING_CAP + 1;
            if (lowValid < 0) lowValid = 0;
            for (int i = 0; i < c->frame_size; i++) {
                int64_t idx = base + i;
                if (idx >= lowValid && idx < c->ref_w) {
                    c->work_ref[i] = c->ring[(size_t)(idx & REF_MASK)];
                } else {
                    c->work_ref[i] = 0;
                    missing = 1;
                }
            }
            if (missing) c->ref_underruns++;
            /* 关键：游标永远整帧前进，与麦克风时钟严格 1:1，杜绝欠载累积错位 */
            c->ref_r += c->frame_size;

            for (int ch = 0; ch < c->nb_mic; ch++) {
                memcpy(c->work_mic, c->mic_buf[ch] + processed, (size_t)c->frame_size * sizeof(short));
                speex_echo_cancellation(c->echo[ch], c->work_mic, c->work_ref, c->work_out);
                /* 残余回声抑制与轻降噪（preprocess 内部通过 echo_state 读取残余泄漏谱） */
                speex_preprocess_run(c->pp[ch], c->work_out);
                memcpy(c->out_buf[ch] + c->out_count, c->work_out, (size_t)c->frame_size * sizeof(short));
            }
            c->out_count += c->frame_size;
            processed += c->frame_size;
            c->frames_done++;
        }

        /* 3) mic_buf 去掉已处理的帧 */
        if (processed > 0) {
            int left = c->mic_count - processed;
            for (int ch = 0; ch < c->nb_mic; ch++) {
                if (left > 0) {
                    memmove(c->mic_buf[ch], c->mic_buf[ch] + processed, (size_t)left * sizeof(short));
                }
            }
            c->mic_count = left;
        }

        /* 4) 从 out_buf 精确弹出 batch 帧输出（不够时补 0，保证返回样本数严格等于输入） */
        for (int i = 0; i < batch; i++) {
            for (int ch = 0; ch < c->nb_mic; ch++) {
                short s = (i < c->out_count) ? c->out_buf[ch][i] : 0;
                c->out_stage[(off + i) * c->nb_mic + ch] = s;
            }
        }
        if (c->out_count > batch) {
            int rem = c->out_count - batch;
            for (int ch = 0; ch < c->nb_mic; ch++) {
                memmove(c->out_buf[ch], c->out_buf[ch] + batch, (size_t)rem * sizeof(short));
            }
            c->out_count = rem;
        } else {
            c->out_count = 0;
        }
    }
}

JNIEXPORT jlong JNICALL
Java_com_qplay_app_CarLinkSpeexAec_nativeCreate(JNIEnv *env, jclass cls,
                                                jint frameSize, jint filterLength,
                                                jint sampleRate, jint nbMic, jint lagMs) {
    (void)env; (void)cls;
    if (frameSize <= 0 || frameSize > 1024) frameSize = 320;
    if (sampleRate <= 0) sampleRate = 16000;
    if (nbMic < 1 || nbMic > MAX_CHANNELS) nbMic = 1;
    if (filterLength < frameSize) filterLength = 9600;
    if (lagMs < 0 || lagMs > 600) lagMs = 380;

    AecCtx *c = (AecCtx *)calloc(1, sizeof(AecCtx));
    if (!c) return 0;
    c->ring = (short *)malloc(sizeof(short) * REF_RING_CAP);
    if (!c->ring) { free(c); return 0; }

    for (int ch = 0; ch < MAX_CHANNELS; ch++) {
        c->mic_buf[ch] = (short *)malloc(sizeof(short) * 65536);
        c->out_buf[ch] = (short *)malloc(sizeof(short) * 65536);
        if (!c->mic_buf[ch] || !c->out_buf[ch]) {
            for (int k = 0; k <= ch; k++) {
                free(c->mic_buf[k]); free(c->out_buf[k]);
            }
            free(c->ring); free(c);
            return 0;
        }
    }

    int ok = 1;
    for (int ch = 0; ch < nbMic; ch++) {
        c->echo[ch] = speex_echo_state_init_mc(frameSize, filterLength, 1, 1);
        if (!c->echo[ch]) { ok = 0; break; }
        speex_echo_ctl(c->echo[ch], SPEEX_ECHO_SET_SAMPLING_RATE, &sampleRate);

        c->pp[ch] = speex_preprocess_state_init(frameSize, sampleRate);
        if (!c->pp[ch]) { ok = 0; break; }
        int val = 0;
        val = 1; speex_preprocess_ctl(c->pp[ch], SPEEX_PREPROCESS_SET_DENOISE, &val);
        val = -12; speex_preprocess_ctl(c->pp[ch], SPEEX_PREPROCESS_SET_NOISE_SUPPRESS, &val);
        val = -40; speex_preprocess_ctl(c->pp[ch], SPEEX_PREPROCESS_SET_ECHO_SUPPRESS, &val);
        val = -22; speex_preprocess_ctl(c->pp[ch], SPEEX_PREPROCESS_SET_ECHO_SUPPRESS_ACTIVE, &val);
        val = 0; speex_preprocess_ctl(c->pp[ch], SPEEX_PREPROCESS_SET_AGC, &val);
        val = 0; speex_preprocess_ctl(c->pp[ch], SPEEX_PREPROCESS_SET_VAD, &val);
        val = 0; speex_preprocess_ctl(c->pp[ch], SPEEX_PREPROCESS_SET_DEREVERB, &val);
        speex_preprocess_ctl(c->pp[ch], SPEEX_PREPROCESS_SET_ECHO_STATE, (void *)c->echo[ch]);
    }
    if (!ok) {
        for (int ch = 0; ch < MAX_CHANNELS; ch++) {
            if (c->echo[ch]) speex_echo_state_destroy(c->echo[ch]);
            if (c->pp[ch]) speex_preprocess_state_destroy(c->pp[ch]);
            free(c->mic_buf[ch]); free(c->out_buf[ch]);
        }
        free(c->ring); free(c);
        return 0;
    }

    c->frame_size = frameSize;
    c->rate = sampleRate;
    c->nb_mic = nbMic;
    c->lag_samples = (int)((int64_t)sampleRate * lagMs / 1000);
    c->max_lag_samples = (int)((int64_t)sampleRate * 1200 / 1000); /* 极端保护上限 1.2s 净积压 */
    c->max_prime_samples = (int)((int64_t)sampleRate * 600 / 1000); /* 最多预填等待 600ms */
    c->ref_r = -1;
    c->priming_done = 0;
    c->out_count = 0;

    pthread_mutex_init(&c->lock, NULL);
    return (jlong)(intptr_t)c;
}

JNIEXPORT void JNICALL
Java_com_qplay_app_CarLinkSpeexAec_nativePushRef(JNIEnv *env, jclass cls,
                                                 jlong handle, jshortArray data, jint length) {
    (void)cls;
    AecCtx *c = (AecCtx *)(intptr_t)handle;
    if (!c || !data || length <= 0) return;
    jshort *elems = (*env)->GetShortArrayElements(env, data, NULL);
    if (!elems) return;
    pthread_mutex_lock(&c->lock);
    push_mono_to_ring(c, (const short *)elems, length);
    pthread_mutex_unlock(&c->lock);
    (*env)->ReleaseShortArrayElements(env, data, elems, JNI_ABORT);
}

JNIEXPORT jint JNICALL
Java_com_qplay_app_CarLinkSpeexAec_nativeProcess(JNIEnv *env, jclass cls,
                                                 jlong handle, jshortArray inArr,
                                                 jint numShorts, jshortArray outArr) {
    (void)cls;
    AecCtx *c = (AecCtx *)(intptr_t)handle;
    if (!c || !inArr || !outArr || numShorts <= 0) return 0;
    jshort *in = (*env)->GetShortArrayElements(env, inArr, NULL);
    jshort *out = (*env)->GetShortArrayElements(env, outArr, NULL);
    if (!in || !out) {
        if (in) (*env)->ReleaseShortArrayElements(env, inArr, in, JNI_ABORT);
        if (out) (*env)->ReleaseShortArrayElements(env, outArr, out, 0);
        return 0;
    }

    int fullShorts = numShorts - (numShorts % c->nb_mic);
    pthread_mutex_lock(&c->lock);
    int doneShorts = 0;
    while (doneShorts < fullShorts) {
        int chunkShorts = fullShorts - doneShorts;
        int maxChunk = SUB_FRAMES * c->nb_mic;
        if (chunkShorts > maxChunk) chunkShorts = maxChunk;
        int frames = chunkShorts / c->nb_mic;
        memcpy(c->in_stage, in + doneShorts, (size_t)chunkShorts * sizeof(short));
        run_aec_frames(c, frames);
        memcpy(out + doneShorts, c->out_stage, (size_t)chunkShorts * sizeof(short));
        doneShorts += chunkShorts;
    }
    if (doneShorts < numShorts) {
        memcpy(out + doneShorts, in + doneShorts, (size_t)(numShorts - doneShorts) * sizeof(short));
    }
    pthread_mutex_unlock(&c->lock);

    (*env)->ReleaseShortArrayElements(env, inArr, in, JNI_ABORT);
    (*env)->ReleaseShortArrayElements(env, outArr, out, 0);
    return numShorts;
}

JNIEXPORT void JNICALL
Java_com_qplay_app_CarLinkSpeexAec_nativeSyncAfterRestart(JNIEnv *env, jclass cls, jlong handle) {
    (void)env; (void)cls;
    AecCtx *c = (AecCtx *)(intptr_t)handle;
    if (!c) return;
    pthread_mutex_lock(&c->lock);
    /* 开关麦重启：重新预填参考对齐（保留已收敛滤波器权重与 preprocess 的 echo_state 关联） */
    c->mic_count = 0;
    c->out_count = 0;
    c->ref_r = -1;
    c->priming_done = 0;
    pthread_mutex_unlock(&c->lock);
}

JNIEXPORT jstring JNICALL
Java_com_qplay_app_CarLinkSpeexAec_nativeStats(JNIEnv *env, jclass cls, jlong handle) {
    (void)cls;
    AecCtx *c = (AecCtx *)(intptr_t)handle;
    if (!c) return (*env)->NewStringUTF(env, "handle=0");
    pthread_mutex_lock(&c->lock);
    char buf[224];
    int64_t backlogSamples = (c->ref_r >= 0) ? (c->ref_w - c->ref_r) : c->ref_w;
    if (backlogSamples < 0) backlogSamples = 0;
    snprintf(buf, sizeof(buf), "frames=%llu refBacklogMs=%d refUnderruns=%llu primeBlk=%llu primed=%d micBuf=%d outBuf=%d",
             (unsigned long long)c->frames_done,
             c->rate > 0 ? (int)(backlogSamples * 1000 / c->rate) : 0,
             (unsigned long long)c->ref_underruns,
             (unsigned long long)c->prime_blocks, c->priming_done,
             c->mic_count, c->out_count);
    pthread_mutex_unlock(&c->lock);
    return (*env)->NewStringUTF(env, buf);
}

JNIEXPORT void JNICALL
Java_com_qplay_app_CarLinkSpeexAec_nativeDestroy(JNIEnv *env, jclass cls, jlong handle) {
    (void)env; (void)cls;
    AecCtx *c = (AecCtx *)(intptr_t)handle;
    if (!c) return;
    pthread_mutex_lock(&c->lock);
    for (int ch = 0; ch < MAX_CHANNELS; ch++) {
        if (c->echo[ch]) speex_echo_state_destroy(c->echo[ch]);
        if (c->pp[ch]) speex_preprocess_state_destroy(c->pp[ch]);
        free(c->mic_buf[ch]);
        free(c->out_buf[ch]);
    }
    free(c->ring);
    pthread_mutex_unlock(&c->lock);
    pthread_mutex_destroy(&c->lock);
    free(c);
}
