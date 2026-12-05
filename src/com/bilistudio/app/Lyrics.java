package com.bilistudio.app;

import android.content.Context;
import android.content.Intent;
import android.media.AudioFormat;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 歌词：把缓存里的音频喂给系统语音识别服务，拿回文字后写进 MP3 的 USLT 标签。
 *
 * 说明：Android 12（API 31）起，RecognizerIntent 支持 EXTRA_AUDIO_SOURCE，
 * 可以直接把一段 PCM 交给系统的识别服务，不需要麦克风权限。
 * 老系统或没有识别服务的机型会直接跳过，不影响转换。
 */
public class Lyrics {

    public static final int SAMPLE_RATE = 16000;
    /** 最多识别 15 分钟音频，避免长视频把任务拖死 */
    private static final long MAX_PCM_BYTES = 16000L * 2 * 60 * 15;

    /** 系统是否有可用的识别服务 */
    public static boolean supported(Context ctx) {
        if (Build.VERSION.SDK_INT < 31) return false;
        try {
            return SpeechRecognizer.isRecognitionAvailable(ctx);
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 把 m4s 音频解码成 16k 单声道 16bit 裸 PCM。
     * 返回 null 表示失败。
     */
    public static File extractPcm(File audio, File out, int targetRate) {
        MediaExtractor extractor = null;
        MediaCodec decoder = null;
        FileOutputStream fos = null;
        try {
            extractor = new MediaExtractor();
            extractor.setDataSource(audio.getAbsolutePath());
            int track = -1;
            MediaFormat format = null;
            for (int i = 0; i < extractor.getTrackCount(); i++) {
                MediaFormat f = extractor.getTrackFormat(i);
                String mime = f.getString(MediaFormat.KEY_MIME);
                if (mime != null && mime.startsWith("audio/")) {
                    track = i;
                    format = f;
                    break;
                }
            }
            if (track < 0 || format == null) return null;
            extractor.selectTrack(track);
            String mime = format.getString(MediaFormat.KEY_MIME);
            int srcRate = format.containsKey(MediaFormat.KEY_SAMPLE_RATE) ? format.getInteger(MediaFormat.KEY_SAMPLE_RATE) : 44100;
            int channels = format.containsKey(MediaFormat.KEY_CHANNEL_COUNT) ? format.getInteger(MediaFormat.KEY_CHANNEL_COUNT) : 2;

            decoder = MediaCodec.createDecoderByType(mime);
            decoder.configure(format, null, null, 0);
            decoder.start();

            fos = new FileOutputStream(out);
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            boolean inputDone = false, outputDone = false;
            int idle = 0;

            // 线性重采样用的状态
            double ratio = (double) srcRate / targetRate;
            double pos = 0;
            ArrayList<short[]> pending = new ArrayList<>();
            int pendingIndex = 0;
            int pendingOffset = 0;
            ByteBuffer outBuf = ByteBuffer.allocate(4096).order(ByteOrder.LITTLE_ENDIAN);

            while (!outputDone) {
                if (fos.getChannel().size() > MAX_PCM_BYTES) break;
                if (!inputDone) {
                    int inIdx = decoder.dequeueInputBuffer(10000);
                    if (inIdx >= 0) {
                        ByteBuffer ib = decoder.getInputBuffer(inIdx);
                        ib.clear();
                        int size = extractor.readSampleData(ib, 0);
                        if (size < 0) {
                            decoder.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            inputDone = true;
                        } else {
                            decoder.queueInputBuffer(inIdx, 0, size, extractor.getSampleTime(), 0);
                            extractor.advance();
                        }
                    }
                }
                int outIdx = decoder.dequeueOutputBuffer(info, 10000);
                if (outIdx >= 0) {
                    ByteBuffer ob = decoder.getOutputBuffer(outIdx);
                    if (ob != null && info.size > 0) {
                        ob.position(info.offset);
                        ob.limit(info.offset + info.size);
                        short[] mono = toMono(ob.order(ByteOrder.nativeOrder()), channels);
                        if (mono.length > 0) {
                            writeResampled(fos, mono, ratio, targetRate, outBuf);
                        }
                    }
                    decoder.releaseOutputBuffer(outIdx, false);
                    if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) outputDone = true;
                }
            }
            fos.flush();
            return out;
        } catch (Throwable t) {
            return null;
        } finally {
            try { if (fos != null) fos.close(); } catch (Throwable ignored) { }
            try { if (decoder != null) { decoder.stop(); decoder.release(); } } catch (Throwable ignored) { }
            try { if (extractor != null) extractor.release(); } catch (Throwable ignored) { }
        }
    }

    private static short[] toMono(ByteBuffer buf, int channels) {
        java.nio.ShortBuffer sb = buf.asShortBuffer();
        int frames = sb.remaining() / Math.max(1, channels);
        short[] out = new short[frames];
        for (int i = 0; i < frames; i++) {
            int sum = 0;
            for (int c = 0; c < channels; c++) sum += sb.get();
            out[i] = (short) (sum / Math.max(1, channels));
        }
        return out;
    }

    private static void writeResampled(FileOutputStream fos, short[] mono, double ratio, int targetRate, ByteBuffer outBuf) throws Exception {
        int count = (int) Math.floor((mono.length - 1) / ratio);
        for (int i = 0; i < count; i++) {
            int idx = (int) (i * ratio);
            short v = mono[Math.min(idx, mono.length - 1)];
            if (!outBuf.hasRemaining()) {
                fos.write(outBuf.array(), 0, outBuf.position());
                outBuf.clear();
            }
            outBuf.putShort(v);
        }
        if (outBuf.position() > 0) {
            fos.write(outBuf.array(), 0, outBuf.position());
            outBuf.clear();
        }
    }

    /**
     * 调系统识别服务。返回识别出的文字，失败返回 null。
     */
    public static String recognize(Context ctx, File pcm, int rate, long maxMs) {
        if (Build.VERSION.SDK_INT < 31) return null;
        final CountDownLatch latch = new CountDownLatch(1);
        final StringBuilder text = new StringBuilder();
        final Handler handler = new Handler(Looper.getMainLooper());
        final AtomicReference<SpeechRecognizer> holder = new AtomicReference<>();
        final AtomicReference<ParcelFileDescriptor> pfdHolder = new AtomicReference<>();

        handler.post(() -> {
            try {
                ParcelFileDescriptor pfd = ParcelFileDescriptor.open(pcm, ParcelFileDescriptor.MODE_READ_ONLY);
                pfdHolder.set(pfd);
                SpeechRecognizer recognizer = SpeechRecognizer.createSpeechRecognizer(ctx);
                holder.set(recognizer);
                recognizer.setRecognitionListener(new RecognitionListener() {
                    @Override public void onReadyForSpeech(Bundle params) { }
                    @Override public void onBeginningOfSpeech() { }
                    @Override public void onRmsChanged(float rmsdB) { }
                    @Override public void onBufferReceived(byte[] buffer) { }
                    @Override public void onEndOfSpeech() { }
                    @Override public void onEvent(int eventType, Bundle params) { }

                    @Override public void onError(int error) {
                        latch.countDown();
                    }

                    @Override public void onResults(Bundle results) {
                        ArrayList<String> list = results.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
                        if (list != null) {
                            for (String s : list) {
                                if (s != null && !s.trim().isEmpty()) text.append(s.trim()).append("\n");
                            }
                        }
                        latch.countDown();
                    }

                    @Override public void onPartialResults(Bundle partialResults) {
                        // 部分结果不用，最终结果更完整
                    }
                });
                Intent intent = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
                intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
                intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE, "zh-CN");
                intent.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false);
                intent.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, pfd);
                intent.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT);
                intent.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, rate);
                intent.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1);
                recognizer.startListening(intent);
            } catch (Throwable t) {
                latch.countDown();
            }
        });

        try {
            latch.await(maxMs, TimeUnit.MILLISECONDS);
        } catch (InterruptedException ignored) { }

        handler.post(() -> {
            try {
                SpeechRecognizer r = holder.get();
                if (r != null) {
                    r.cancel();
                    r.destroy();
                }
            } catch (Throwable ignored) { }
            try {
                ParcelFileDescriptor p = pfdHolder.get();
                if (p != null) p.close();
            } catch (Throwable ignored) { }
        });

        String result = text.toString().trim();
        if (result.isEmpty()) return null;
        return normalize(result);
    }

    /** 把一整段话按标点断行，看起来像歌词 */
    private static String normalize(String raw) {
        String s = raw.replaceAll("[ \\t]+", " ");
        s = s.replace("，", "，\n").replace("。", "。\n").replace("！", "！\n")
                .replace("？", "？\n").replace("；", "；\n").replace("、", "、");
        s = s.replaceAll("\n{2,}", "\n").trim();
        StringBuilder sb = new StringBuilder();
        for (String line : s.split("\n")) {
            String t = line.trim();
            if (t.isEmpty()) continue;
            sb.append(t).append('\n');
            if (sb.length() > 6000) break;
        }
        return sb.toString().trim();
    }
}
