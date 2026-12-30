package org.ungoogled.ui;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * The short sounds of the speed alerts, made on the phone: no sound files are added to Maps. They
 * play as navigation guidance does -- through the car on Android Auto and Bluetooth, music turned
 * down for them, silent while navigation is Muted -- one at a time, on a thread of their own. The
 * alerts for something ahead can also be said out loud, after the sound or in place of it (Voice).
 */
final class Chime {
    private Chime() {}

    private static final int RATE = 44100;
    static final ExecutorService AUDIO = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "ua-chime");
        t.setDaemon(true);
        return t;
    });

    /** Over the speed limit: two rising notes, a soft "ding-ding". */
    static void speeding() {
        play(new float[]{988f, 1319f}, 150, 30, null);
    }

    /** A camera ahead: three quick high notes, unlike the speeding chime. */
    static void camera(Voice.Message m) {
        play(CAMERA, 110, 50, m);
    }

    /** A Waze alert ahead: down a note and back up, unlike the other two. */
    static void alert(Voice.Message m) {
        play(new float[]{1319f, 988f, 1319f}, 130, 40, m);
    }

    private static final float[] CAMERA = {1568f, 1568f, 2093f};

    /** For Alert sound and Voice language: a camera alert as it is set now, Muted or not; [failed] when it can't be said. */
    static void sample(Runnable failed) {
        AUDIO.execute(() -> {
            if (!sound(CAMERA, 110, 50, Voice.sample())) failed.run();
        });
    }

    /** Nothing while navigation is Muted. */
    private static void play(float[] notes, int noteMs, int gapMs, Voice.Message m) {
        if (NavMute.muted()) {
            android.util.Log.i("UA", "chime: navigation is muted");
            return;
        }
        AUDIO.execute(() -> sound(notes, noteMs, gapMs, m));
    }

    /**
     * Audio thread: the chime, [m] said, or both, by Alert sound; just the chime without an [m]. What can't be said
     * chimes instead. False when [m] was to be said and wasn't.
     */
    private static boolean sound(float[] notes, int noteMs, int gapMs, Voice.Message m) {
        Context c = Shapes.appContext();
        if (c == null) return false;
        int how = m == null ? Voice.CHIME : Voice.sound(c);
        AudioManager am = (AudioManager) c.getSystemService(Context.AUDIO_SERVICE);
        if (how == Voice.VOICE) Voice.afterGuidance(am);
        AudioAttributes attrs = new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build();
        // Held over both, so music stays down from the chime to the last word.
        AudioFocusRequest focus = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                .setAudioAttributes(attrs)
                .build();
        try {
            if (am != null) am.requestAudioFocus(focus);
            if (how != Voice.VOICE) chime(attrs, notes, noteMs, gapMs);
            if (how == Voice.CHIME) return true;
            if (how == Voice.CHIME_THEN_VOICE) Voice.afterGuidance(am);
            if (Voice.say(c, m)) return true;
            if (how == Voice.VOICE) chime(attrs, notes, noteMs, gapMs);
            return false;
        } catch (Throwable t) {
            android.util.Log.w("UA", "chime", t);
            return false;
        } finally {
            if (am != null) am.abandonAudioFocusRequest(focus);
        }
    }

    /** Audio thread: [notes] in Hz, each [noteMs] long with [gapMs] of silence after it. */
    private static void chime(AudioAttributes attrs, float[] notes, int noteMs, int gapMs) {
        AudioTrack track = null;
        try {
            short[] pcm = synth(notes, noteMs, gapMs);
            track = new AudioTrack.Builder()
                    .setAudioAttributes(attrs)
                    .setAudioFormat(new AudioFormat.Builder()
                            .setSampleRate(RATE)
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .build())
                    .setBufferSizeInBytes(pcm.length * 2)
                    .setTransferMode(AudioTrack.MODE_STATIC)
                    .build();
            track.write(pcm, 0, pcm.length);
            track.play();
            Thread.sleep(pcm.length * 1000L / RATE + 60);
        } catch (Throwable t) {
            android.util.Log.w("UA", "chime", t);
        } finally {
            if (track != null) track.release();
        }
    }

    /** Bell-like notes: a sine with a little of its octave, a 6 ms rise and a fast decay. */
    private static short[] synth(float[] notes, int noteMs, int gapMs) {
        int note = RATE * noteMs / 1000, gap = RATE * gapMs / 1000, rise = RATE * 6 / 1000;
        short[] out = new short[notes.length * (note + gap)];
        for (int n = 0; n < notes.length; n++) {
            int base = n * (note + gap);
            double w = 2 * Math.PI * notes[n] / RATE;
            for (int i = 0; i < note; i++) {
                double env = (i < rise ? i / (double) rise : 1.0) * Math.exp(-4.0 * i / note);
                double s = Math.sin(w * i) + 0.25 * Math.sin(2 * w * i);
                out[base + i] = (short) (s / 1.25 * env * 0.7 * Short.MAX_VALUE);
            }
        }
        return out;
    }
}
