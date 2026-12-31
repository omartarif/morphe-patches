package voicealerts;

import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTrack;
import android.os.SystemClock;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;

/**
 * One sentence as the text-to-speech engine wrote it to a WAV file, to be played by Maps itself and louder than the
 * engine makes it: engines leave their speech well below Maps' own directions, and can only turn it down.
 */
final class Speech {
    private final short[] pcm;
    private final int rate, channels;

    Speech(short[] pcm, int rate, int channels) {
        this.pcm = pcm; this.rate = rate; this.channels = channels;
    }

    /** Null when [wav] is not 16-bit PCM, or holds nothing. */
    static Speech read(File wav) throws IOException {
        ByteBuffer b = ByteBuffer.wrap(Files.readAllBytes(wav.toPath())).order(ByteOrder.LITTLE_ENDIAN);
        if (b.limit() < 12 || b.getInt(0) != 0x46464952 || b.getInt(8) != 0x45564157) return null;   // RIFF, WAVE
        int rate = 0, channels = 0;
        for (int at = 12; at + 8 <= b.limit(); ) {
            int name = b.getInt(at), size = b.getInt(at + 4), start = at + 8;
            // An engine that streams may leave the size open: the rest of the file, then.
            if (size < 0 || size > b.limit() - start) size = b.limit() - start;
            if (name == 0x20746d66 && size >= 16) {   // "fmt "
                if (b.getShort(start) != 1 || b.getShort(start + 14) != 16) return null;
                channels = b.getShort(start + 2);
                rate = b.getInt(start + 4);
            } else if (name == 0x61746164) {   // "data"
                if (rate < 4000 || rate > 192000 || channels < 1 || channels > 2) return null;
                short[] pcm = new short[size / 2 / channels * channels];
                if (pcm.length == 0) return null;
                b.position(start);
                b.asShortBuffer().get(pcm);
                return new Speech(pcm, rate, channels);
            }
            at = start + size + (size & 1);
        }
        return null;
    }

    /** Never above this, so nothing clips: -0.5 dB. */
    private static final double CEILING = 0.944 * Short.MAX_VALUE;

    /** How loud the words are, in dB below full scale: the pauses between them don't count. */
    double level() {
        int block = Math.max(1, rate / 50) * channels;
        double[] power = new double[(pcm.length + block - 1) / block];
        double loudest = 0;
        for (int i = 0; i < power.length; i++) {
            int from = i * block, to = Math.min(pcm.length, from + block);
            for (int s = from; s < to; s++) power[i] += (double) pcm[s] * pcm[s] / (to - from);
            loudest = Math.max(loudest, power[i]);
        }
        double sum = 0;
        int counted = 0;
        for (double p : power) {
            if (p <= 0 || p < loudest / 1000) continue;   // 30 dB below the loudest: a pause
            sum += p;
            counted++;
        }
        return counted == 0 ? Double.NEGATIVE_INFINITY
                : 10 * Math.log10(sum / counted / ((double) Short.MAX_VALUE * Short.MAX_VALUE));
    }

    /** Raised to [level] dB (never lowered, by 30 dB at most), its peaks eased down under the ceiling, not cut off. */
    Speech raisedTo(double level) {
        double now = level();
        if (now == Double.NEGATIVE_INFINITY || now >= level) return this;
        double gain = Math.pow(10, Math.min(30, level - now) / 20);
        int n = pcm.length / channels, reach = Math.max(1, rate / 200);   // 5 ms to each side
        double[] fits = new double[n];
        for (int i = 0; i < n; i++) {
            int peak = 1;
            for (int c = 0; c < channels; c++) peak = Math.max(peak, Math.abs((int) pcm[i * channels + c]));
            fits[i] = Math.min(1, CEILING / (peak * gain));
        }
        // The least within reach, then the mean of those within reach: smooth, and never more than what fits.
        double[] least = new double[n];
        int[] queue = new int[n];
        for (int i = 0, in = 0, head = 0, tail = 0; i < n; i++) {
            for (; in < n && in <= i + reach; in++) {
                while (tail > head && fits[queue[tail - 1]] >= fits[in]) tail--;
                queue[tail++] = in;
            }
            while (queue[head] < i - reach) head++;
            least[i] = fits[queue[head]];
        }
        double[] sums = new double[n + 1];
        for (int i = 0; i < n; i++) sums[i + 1] = sums[i] + least[i];
        short[] out = new short[pcm.length];
        for (int i = 0; i < n; i++) {
            int from = Math.max(0, i - reach), to = Math.min(n, i + reach + 1);
            double g = gain * (sums[to] - sums[from]) / (to - from);
            for (int c = 0; c < channels; c++) {
                double v = pcm[i * channels + c] * g;
                out[i * channels + c] = (short) Math.round(Math.max(-Short.MAX_VALUE, Math.min(Short.MAX_VALUE, v)));
            }
        }
        return new Speech(out, rate, channels);
    }

    /** Plays it to its end. */
    void play(AudioAttributes attributes) throws InterruptedException {
        AudioTrack track = new AudioTrack.Builder()
                .setAudioAttributes(attributes)
                .setAudioFormat(new AudioFormat.Builder()
                        .setSampleRate(rate)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setChannelMask(channels == 2 ? AudioFormat.CHANNEL_OUT_STEREO : AudioFormat.CHANNEL_OUT_MONO)
                        .build())
                .setBufferSizeInBytes(pcm.length * 2)
                .setTransferMode(AudioTrack.MODE_STATIC)
                .build();
        try {
            if (track.write(pcm, 0, pcm.length) != pcm.length) throw new IllegalStateException("not all written");
            track.play();
            int frames = pcm.length / channels;
            long latest = SystemClock.elapsedRealtime() + frames * 1000L / rate + 1000;
            while (track.getPlaybackHeadPosition() < frames && SystemClock.elapsedRealtime() < latest) Thread.sleep(40);
            Thread.sleep(100);
        } finally {
            track.release();
        }
    }
}
