package com.bilistudio.app;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMuxer;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import de.sciss.jump3r.mp3.BitStream;
import de.sciss.jump3r.mp3.GainAnalysis;
import de.sciss.jump3r.mp3.ID3Tag;
import de.sciss.jump3r.mp3.Lame;
import de.sciss.jump3r.mp3.LameGlobalFlags;
import de.sciss.jump3r.mp3.MPEGMode;
import de.sciss.jump3r.mp3.Presets;
import de.sciss.jump3r.mp3.PsyModel;
import de.sciss.jump3r.mp3.Quantize;
import de.sciss.jump3r.mp3.QuantizePVT;
import de.sciss.jump3r.mp3.Reservoir;
import de.sciss.jump3r.mp3.Takehiro;
import de.sciss.jump3r.mp3.VBRTag;
import de.sciss.jump3r.mp3.VbrMode;
import de.sciss.jump3r.mp3.Version;
import de.sciss.jump3r.mpg.MPGLib;

/**
 * m4s 转出：
 *  · MP4 —— MediaExtractor 读两条轨，MediaMuxer 直接封装，不重新编码（画质无损）
 *  · MP3 —— MediaCodec 解码 AAC 成 PCM，再交给纯 Java 的 LAME（jump3r）编码
 */
public class Converter {

    public interface Progress {
        void update(int percent, String message);
    }

    // ------------------------------------------------------------------ MP4

    public static long muxMp4(File video, File audio, File out, long durationMs, Progress p) throws Exception {
        MediaExtractor ve = null;
        MediaExtractor ae = null;
        MediaMuxer muxer = null;
        try {
            MediaFormat vFmt = null, aFmt = null;
            if (video != null && video.exists() && video.length() > 0) {
                ve = new MediaExtractor();
                ve.setDataSource(video.getAbsolutePath());
                int t = firstTrack(ve, "video/");
                if (t >= 0) {
                    vFmt = ve.getTrackFormat(t);
                    ve.selectTrack(t);
                } else {
                    ve.release();
                    ve = null;
                }
            }
            if (audio != null && audio.exists() && audio.length() > 0) {
                ae = new MediaExtractor();
                ae.setDataSource(audio.getAbsolutePath());
                int t = firstTrack(ae, "audio/");
                if (t >= 0) {
                    aFmt = ae.getTrackFormat(t);
                    ae.selectTrack(t);
                } else {
                    ae.release();
                    ae = null;
                }
            }
            if (vFmt == null && aFmt == null) throw new Exception("缓存里没有可用的音视频轨道");
            if (durationMs <= 0) {
                MediaFormat f = vFmt != null ? vFmt : aFmt;
                if (f.containsKey(MediaFormat.KEY_DURATION)) durationMs = f.getLong(MediaFormat.KEY_DURATION) / 1000;
            }

            muxer = new MediaMuxer(out.getAbsolutePath(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            int vOut = vFmt != null ? muxer.addTrack(vFmt) : -1;
            int aOut = aFmt != null ? muxer.addTrack(aFmt) : -1;
            muxer.start();

            ByteBuffer vBuf = ByteBuffer.allocateDirect(4 * 1024 * 1024);
            ByteBuffer aBuf = ByteBuffer.allocateDirect(2 * 1024 * 1024);
            MediaCodec.BufferInfo vInfo = new MediaCodec.BufferInfo();
            MediaCodec.BufferInfo aInfo = new MediaCodec.BufferInfo();

            long vPts = ve != null ? readSample(ve, vBuf, vInfo) : -1;
            long aPts = ae != null ? readSample(ae, aBuf, aInfo) : -1;
            int lastPct = -1;
            long lastReport = 0;

            while (vPts >= 0 || aPts >= 0) {
                if (vPts >= 0 && (aPts < 0 || vPts <= aPts)) {
                    muxer.writeSampleData(vOut, vBuf, vInfo);
                    ve.advance();
                    vPts = readSample(ve, vBuf, vInfo);
                } else {
                    muxer.writeSampleData(aOut, aBuf, aInfo);
                    ae.advance();
                    aPts = readSample(ae, aBuf, aInfo);
                }
                long now = System.currentTimeMillis();
                if (p != null && durationMs > 0 && now - lastReport > 300) {
                    long cur = Math.max(vPts, aPts);
                    if (cur < 0) cur = durationMs * 1000;
                    int pct = (int) Math.min(99, Math.max(0, cur * 100 / (durationMs * 1000)));
                    if (pct != lastPct) {
                        lastPct = pct;
                        p.update(pct, "封装中 " + pct + "%");
                    }
                    lastReport = now;
                }
            }
            muxer.stop();
            return out.length();
        } finally {
            try { if (muxer != null) muxer.release(); } catch (Throwable ignored) { }
            try { if (ve != null) ve.release(); } catch (Throwable ignored) { }
            try { if (ae != null) ae.release(); } catch (Throwable ignored) { }
        }
    }

    private static int firstTrack(MediaExtractor ex, String prefix) {
        for (int i = 0; i < ex.getTrackCount(); i++) {
            MediaFormat f = ex.getTrackFormat(i);
            String mime = f.getString(MediaFormat.KEY_MIME);
            if (mime != null && mime.startsWith(prefix)) return i;
        }
        return -1;
    }

    private static long readSample(MediaExtractor ex, ByteBuffer buf, MediaCodec.BufferInfo info) {
        buf.clear();
        int size = ex.readSampleData(buf, 0);
        if (size < 0) return -1;
        info.offset = 0;
        info.size = size;
        info.presentationTimeUs = ex.getSampleTime();
        info.flags = ex.getSampleFlags();
        return info.presentationTimeUs;
    }


    // ------------------------------------------------------------ ID3

    /** 把封面缩到 600px 内再嵌进 MP3，避免每条音频多出几百 KB */
    private static byte[] prepareCover(File file) {
        if (file == null || !file.exists() || file.length() < 512) return null;
        try {
            BitmapFactory.Options probe = new BitmapFactory.Options();
            probe.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(file.getAbsolutePath(), probe);
            int max = 600;
            int sample = 1;
            while (probe.outWidth / (sample * 2) >= max && probe.outHeight / (sample * 2) >= max) sample *= 2;
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inSampleSize = sample;
            Bitmap bmp = BitmapFactory.decodeFile(file.getAbsolutePath(), opts);
            if (bmp == null) return readFileBytes(file);
            int w = bmp.getWidth(), h = bmp.getHeight();
            float scale = Math.min(1f, (float) max / Math.max(w, h));
            if (scale < 1f) {
                Bitmap scaled = Bitmap.createScaledBitmap(bmp, Math.max(1, Math.round(w * scale)),
                        Math.max(1, Math.round(h * scale)), true);
                if (scaled != bmp) bmp.recycle();
                bmp = scaled;
            }
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            bmp.compress(Bitmap.CompressFormat.JPEG, 85, bos);
            bmp.recycle();
            byte[] data = bos.toByteArray();
            return data.length > 512 ? data : null;
        } catch (Throwable t) {
            return null;
        }
    }

    private static byte[] readFileBytes(File f) {
        try {
            byte[] data = new byte[(int) f.length()];
            java.io.FileInputStream fis = new java.io.FileInputStream(f);
            int off = 0, n;
            while (off < data.length && (n = fis.read(data, off, data.length - off)) > 0) off += n;
            fis.close();
            return data;
        } catch (Throwable t) {
            return null;
        }
    }

    private static void writeId3(java.io.OutputStream out, String title, String artist, String lyrics, byte[] cover) throws Exception {
        ByteArrayOutputStream frames = new ByteArrayOutputStream();
        if (title != null && !title.isEmpty()) frames.write(textFrame("TIT2", title));
        if (artist != null && !artist.isEmpty()) frames.write(textFrame("TPE1", artist));
        frames.write(textFrame("TSSE", "BiliStudio"));
        if (lyrics != null && !lyrics.trim().isEmpty()) frames.write(usltFrame(lyrics));
        if (cover != null && cover.length > 0) frames.write(apicFrame(cover));
        int size = frames.size();
        if (size <= 0) return;
        byte[] header = new byte[]{
                'I', 'D', '3', 3, 0, 0,
                (byte) ((size >> 21) & 0x7f), (byte) ((size >> 14) & 0x7f),
                (byte) ((size >> 7) & 0x7f), (byte) (size & 0x7f)
        };
        out.write(header);
        out.write(frames.toByteArray());
    }

    private static byte[] textFrame(String id, String text) throws Exception {
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        body.write(1);
        body.write(0xFF);
        body.write(0xFE);
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            body.write(c & 0xff);
            body.write((c >> 8) & 0xff);
        }
        body.write(0);
        body.write(0);
        return frame(id, body.toByteArray());
    }

    /** 歌词（非同步）：ID3v2.3 USLT */
    private static byte[] usltFrame(String lyrics) throws Exception {
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        body.write(1);
        body.write('c');
        body.write('h');
        body.write('i');
        body.write(0xFF);
        body.write(0xFE);
        body.write(0);
        body.write(0);
        body.write(0xFF);
        body.write(0xFE);
        String text = lyrics.length() > 4000 ? lyrics.substring(0, 4000) : lyrics;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            body.write(c & 0xff);
            body.write((c >> 8) & 0xff);
        }
        body.write(0);
        body.write(0);
        return frame("USLT", body.toByteArray());
    }

    private static byte[] apicFrame(byte[] jpeg) throws Exception {
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        body.write(0);
        body.write("image/jpeg".getBytes("ISO-8859-1"));
        body.write(0);
        body.write(3);
        body.write(0);
        body.write(jpeg);
        return frame("APIC", body.toByteArray());
    }

    private static byte[] frame(String id, byte[] body) throws Exception {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        b.write(id.getBytes("ISO-8859-1"));
        int n = body.length;
        b.write((n >> 24) & 0xff);
        b.write((n >> 16) & 0xff);
        b.write((n >> 8) & 0xff);
        b.write(n & 0xff);
        b.write(0);
        b.write(0);
        b.write(body);
        return b.toByteArray();
    }

    // ------------------------------------------------------------------ MP3

    private static Lame newLame() {
        Lame lame = new Lame();
        BitStream bs = new BitStream();
        GainAnalysis ga = new GainAnalysis();
        MPGLib mpg = new MPGLib();
        Presets p = new Presets();
        QuantizePVT qupvt = new QuantizePVT();
        Quantize qu = new Quantize();
        VBRTag vbr = new VBRTag();
        Version ver = new Version();
        ID3Tag id3 = new ID3Tag();
        Reservoir rv = new Reservoir();
        Takehiro tak = new Takehiro();
        PsyModel psm = new PsyModel();
        lame.setModules(ga, bs, p, qupvt, qu, vbr, ver, id3, mpg);
        bs.setModules(ga, mpg, ver, vbr);
        id3.setModules(bs, ver);
        p.setModules(lame);
        qu.setModules(bs, rv, qupvt, tak);
        qupvt.setModules(tak, rv, psm);
        rv.setModules(bs);
        tak.setModules(qupvt);
        vbr.setModules(lame, bs, ver);
        return lame;
    }

    public static long toMp3(File audio, File out, long durationMs, File cover, String title, String artist, String lyrics, Progress p) throws Exception {
        MediaExtractor ex = new MediaExtractor();
        MediaCodec dec = null;
        FileOutputStream fos = null;
        Lame lame = null;
        LameGlobalFlags gfp = null;
        try {
            ex.setDataSource(audio.getAbsolutePath());
            int track = firstTrack(ex, "audio/");
            if (track < 0) throw new Exception("这条缓存没有音频轨");
            MediaFormat fmt = ex.getTrackFormat(track);
            ex.selectTrack(track);
            String mime = fmt.getString(MediaFormat.KEY_MIME);
            int rate = fmt.containsKey(MediaFormat.KEY_SAMPLE_RATE) ? fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE) : 44100;
            int channels = fmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT) ? fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT) : 2;
            if (durationMs <= 0 && fmt.containsKey(MediaFormat.KEY_DURATION)) {
                durationMs = fmt.getLong(MediaFormat.KEY_DURATION) / 1000;
            }

            lame = newLame();
            gfp = lame.lame_init();
            gfp.num_channels = channels;
            gfp.in_samplerate = rate;
            gfp.out_samplerate = rate;
            gfp.brate = 192;
            gfp.VBR = VbrMode.vbr_off;
            gfp.mode = channels == 1 ? MPEGMode.MONO : MPEGMode.JOINT_STEREO;
            gfp.quality = 5;
            gfp.bWriteVbrTag = false;
            gfp.write_id3tag_automatic = false;
            gfp.analysis = false;
            gfp.findReplayGain = false;
            if (lame.lame_init_params(gfp) < 0) throw new Exception("MP3 编码器初始化失败");

            dec = MediaCodec.createDecoderByType(mime);
            dec.configure(fmt, null, null, 0);
            dec.start();

            fos = new FileOutputStream(out);
            // 先把封面、标题、UP 主写进 ID3，音乐播放器就能显示封面
            try {
                writeId3(fos, title, artist, lyrics, prepareCover(cover));
            } catch (Throwable ignored) { }
            int mp3Cap = 1024 * 1024;
            byte[] mp3buf = new byte[mp3Cap];
            int[] left = new int[8192];
            int[] right = new int[8192];

            boolean inputDone = false;
            boolean outputDone = false;
            int idle = 0;
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            long lastReport = 0;

            while (!outputDone) {
                if (!inputDone) {
                    int inIdx = dec.dequeueInputBuffer(10000);
                    if (inIdx >= 0) {
                        ByteBuffer ib = dec.getInputBuffer(inIdx);
                        ib.clear();
                        int size = ex.readSampleData(ib, 0);
                        if (size < 0) {
                            dec.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            inputDone = true;
                        } else {
                            long pts = ex.getSampleTime();
                            dec.queueInputBuffer(inIdx, 0, size, pts, 0);
                            ex.advance();
                        }
                    }
                }
                int outIdx = dec.dequeueOutputBuffer(info, 10000);
                if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    MediaFormat of = dec.getOutputFormat();
                    if (of.containsKey(MediaFormat.KEY_SAMPLE_RATE)) rate = of.getInteger(MediaFormat.KEY_SAMPLE_RATE);
                    if (of.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) channels = of.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
                } else if (outIdx >= 0) {
                    ByteBuffer ob = dec.getOutputBuffer(outIdx);
                    if (ob != null && info.size > 0) {
                        ob.position(info.offset);
                        ob.limit(info.offset + info.size);
                        java.nio.ShortBuffer sb = ob.order(ByteOrder.nativeOrder()).asShortBuffer();
                        int samples = sb.remaining() / channels;
                        if (samples > left.length) {
                            left = new int[samples];
                            right = new int[samples];
                        }
                        if (channels >= 2) {
                            for (int s = 0; s < samples; s++) {
                                int l = sb.get();
                                int r = sb.get();
                                left[s] = l << 16;
                                right[s] = r << 16;
                                for (int c = 2; c < channels; c++) sb.get();
                            }
                        } else {
                            for (int s = 0; s < samples; s++) {
                                int v = sb.get() << 16;
                                left[s] = v;
                                right[s] = v;
                            }
                        }
                        int n = lame.lame_encode_buffer_int(gfp, left, right, samples, mp3buf, 0, mp3Cap);
                        if (n > 0) fos.write(mp3buf, 0, n);
                    }
                    dec.releaseOutputBuffer(outIdx, false);
                    if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) outputDone = true;

                    long now = System.currentTimeMillis();
                    if (p != null && durationMs > 0 && now - lastReport > 400) {
                        int pct = (int) Math.min(99, Math.max(0, info.presentationTimeUs * 100 / (durationMs * 1000)));
                        p.update(pct, "编码 MP3 " + pct + "%");
                        lastReport = now;
                    }
                } else if (outIdx == MediaCodec.INFO_TRY_AGAIN_LATER) {
                    if (inputDone) {
                        if (++idle >= 400) break;   // 解码器迟迟不给 EOS，避免死循环
                    }
                }
            }
            int f = lame.lame_encode_flush(gfp, mp3buf, 0, mp3Cap);
            if (f > 0) fos.write(mp3buf, 0, f);
            fos.flush();
            fos.close();
            fos = null;
            lame.lame_close(gfp);
            gfp = null;
            return out.length();
        } finally {
            try { if (fos != null) fos.close(); } catch (Throwable ignored) { }
            try { if (gfp != null && lame != null) lame.lame_close(gfp); } catch (Throwable ignored) { }
            try { if (dec != null) { dec.stop(); dec.release(); } } catch (Throwable ignored) { }
            try { ex.release(); } catch (Throwable ignored) { }
        }
    }
}
