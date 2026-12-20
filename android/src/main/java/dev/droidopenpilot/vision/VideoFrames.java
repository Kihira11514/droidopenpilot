package dev.droidopenpilot.vision;

import android.content.Context;
import android.media.Image;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.net.Uri;
import android.os.SystemClock;
import java.io.IOException;
import java.util.function.BooleanSupplier;

/** Select the first decoded frame at or after each 50 ms video-time boundary. */
final class VideoFrames {
    interface Consumer { void accept(Image image, long timeUs, long durationUs) throws Exception; }

    static VideoOptics probe(Context context, Uri uri, BooleanSupplier running, VideoOptics.Lens preset) throws Exception {
        if (!preset.estimateCenter()) return new VideoOptics(preset);
        var probe=new VideoOptics.Probe();
        read(context,uri,() -> running.getAsBoolean() && !probe.done(),(image,time,duration) -> {
            var crop=image.getCropRect();
            var plane=image.getPlanes()[0];
            var data=plane.getBuffer().duplicate();
            int row=plane.getRowStride(), step=plane.getPixelStride();
            data.position(data.position()+crop.top*row+crop.left*step);
            probe.add(data,crop.width(),crop.height(),row,step);
        });
        return probe.result(preset);
    }

    static void read(Context context, Uri uri, BooleanSupplier running, Consumer consumer) throws Exception {
        MediaExtractor extractor = new MediaExtractor();
        MediaCodec decoder = null;
        try {
            extractor.setDataSource(context, uri, null);
            MediaFormat format = null;
            for (int i = 0; i < extractor.getTrackCount(); i++) {
                MediaFormat f = extractor.getTrackFormat(i);
                if (f.getString(MediaFormat.KEY_MIME).startsWith("video/")) {
                    format = f;
                    extractor.selectTrack(i);
                    break;
                }
            }
            if (format == null) throw new IOException("映像トラックがありません");
            if (format.getInteger(MediaFormat.KEY_ROTATION, 0) != 0 ||
                    format.getInteger(MediaFormat.KEY_WIDTH) < format.getInteger(MediaFormat.KEY_HEIGHT)) {
                throw new IOException("回転情報のない横向き動画を選択してください");
            }
            long duration = format.getLong(MediaFormat.KEY_DURATION, -1L);
            decoder = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME));
            format.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible);
            decoder.configure(format, null, null, 0);
            decoder.start();

            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            boolean ended = false;
            long first = Long.MIN_VALUE, next = 0;
            long lastProgress = SystemClock.elapsedRealtime();
            while (running.getAsBoolean()) {
                if (!ended) {
                    int in = decoder.dequeueInputBuffer(5000);
                    if (in >= 0) {
                        int size = extractor.readSampleData(decoder.getInputBuffer(in), 0);
                        ended = size < 0;
                        decoder.queueInputBuffer(in, 0, Math.max(0, size), ended ? 0 : extractor.getSampleTime(),
                                ended ? MediaCodec.BUFFER_FLAG_END_OF_STREAM : 0);
                        if (!ended) extractor.advance();
                    }
                }
                int out = decoder.dequeueOutputBuffer(info, 10000);
                if (out < 0) {
                    if (SystemClock.elapsedRealtime() - lastProgress > 15000) throw new IOException("動画デコードが停止しました");
                    continue;
                }
                try {
                    if (info.size > 0 && (info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                        if (first == Long.MIN_VALUE) first = info.presentationTimeUs;
                        long time = info.presentationTimeUs - first;
                        if (time + 1 >= next) {
                            try (Image image = decoder.getOutputImage(out)) {
                                if (image == null) throw new IOException("YUV出力に非対応のデコーダです");
                                consumer.accept(image, time, duration);
                            }
                            next = ((time + 1) / 50000 + 1) * 50000;
                        }
                    }
                } finally {
                    decoder.releaseOutputBuffer(out, false);
                }
                lastProgress = SystemClock.elapsedRealtime();
                if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) break;
            }
            if (running.getAsBoolean() && first == Long.MIN_VALUE) throw new IOException("動画が空です");
        } finally {
            try { if (decoder != null) decoder.release(); }
            finally { extractor.release(); }
        }
    }
}
