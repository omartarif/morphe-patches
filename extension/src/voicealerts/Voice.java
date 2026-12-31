package voicealerts;

import android.content.Context;
import android.content.SharedPreferences;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.media.AudioPlaybackConfiguration;
import android.os.Bundle;
import android.os.SystemClock;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;

import java.io.File;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;

/**
 * Says what bearinmind's Maps patches chime for -- "Speed camera in 300 metres, limit 50", "Police in 400 metres" --
 * with the phone's own text-to-speech engine, after his chime or in place of it, in English or Greek. The patch calls
 * camera() and alert() at the start of his two chimes; all else happens on a thread of its own, one alert at a time.
 *
 * No lambdas in these classes: they are dexed without desugaring.
 */
public final class Voice {
    private Voice() {}

    static final String TAG = "VoiceAlerts";
    private static final String THREAD = "voice-alerts";

    /** Alert sound's choices, in order. */
    static final int CHIME = 0, CHIME_THEN_VOICE = 1, VOICE = 2;
    static final String[] SOUND_LABELS = {"Chime", "Chime, then voice", "Voice"};
    /** Voice language's choices, in order. */
    static final int AS_MAPS = 0, ENGLISH = 1, GREEK = 2;
    static final String[] LANGUAGE_LABELS = {"Same as Maps (Greek, else English)", "English", "Ελληνικά"};

    /** Voice volume's choices, in order, and how loud each makes the words: dB below full scale. */
    static final int NORMAL = 0, LOUD = 1, LOUDEST = 2;
    static final String[] VOLUME_LABELS = {"Normal, as the phone's voice speaks", "Loud", "Loudest"};
    private static final double[] LEVELS = {0, -13, -5};

    private static final long READY_MS = 5_000L, SAY_MS = 12_000L, WRITE_MS = 4_000L, RETRY_MS = 60_000L, IDLE_MIN = 30L;
    /** His chimes take about half a second. */
    private static final long CHIME_MS = 700L;
    /** Longest wait for one of Maps' own spoken directions to finish first. */
    private static final long GUIDANCE_MS = 4_000L;

    static final ScheduledExecutorService AUDIO = Executors.newSingleThreadScheduledExecutor(new ThreadFactory() {
        @Override public Thread newThread(Runnable r) {
            Thread t = new Thread(r, THREAD);
            t.setDaemon(true);
            return t;
        }
    });

    // ---- from the patch ----------------------------------------------------------------

    /** At the start of his camera chime: true when it should not play. */
    public static boolean camera() { return instead(true); }

    /** At the start of his Waze alert chime: true when it should not play. */
    public static boolean alert() { return instead(false); }

    private static boolean instead(final boolean camera) {
        try {
            // His chime asked for by us, because the alert could not be said.
            if (THREAD.equals(Thread.currentThread().getName())) return false;
            final Context c = Bearinmind.app();
            if (c == null) return false;
            final int how = sound(c);
            if (how == CHIME || Bearinmind.muted()) return false;
            final Message m = camera ? Bearinmind.camera(c) : Bearinmind.waze(c);
            AUDIO.execute(new Runnable() {
                @Override public void run() {
                    if (!announce(c, m, how) && how == VOICE) Bearinmind.chime(camera);
                }
            });
            return how == VOICE;
        } catch (Throwable t) {
            android.util.Log.w(TAG, "alert", t);
            return false;
        }
    }

    /** For the settings: a camera alert as it is set now, Muted or not; [failed] when it can't be said. */
    static void sample(final Context c, final Runnable failed) {
        AUDIO.execute(new Runnable() {
            @Override public void run() {
                int how = sound(c);
                if (how != VOICE) Bearinmind.chime(true);
                if (how == CHIME) return;
                Message m = new Message("Speed camera", "Κάμερα ταχύτητας", "50", 300, 0f, false, SystemClock.elapsedRealtime());
                if (!announce(c, m, how)) failed.run();
            }
        });
    }

    // ---- settings ----------------------------------------------------------------------

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("voice_alerts", Context.MODE_PRIVATE);
    }

    static int sound(Context c) {
        return Math.max(CHIME, Math.min(VOICE, prefs(c).getInt("sound", CHIME_THEN_VOICE)));
    }

    static int language(Context c) {
        return Math.max(AS_MAPS, Math.min(GREEK, prefs(c).getInt("language", AS_MAPS)));
    }

    static int volume(Context c) {
        return Math.max(NORMAL, Math.min(LOUDEST, prefs(c).getInt("volume", LOUD)));
    }

    static void set(Context c, String key, int which) {
        prefs(c).edit().putInt(key, which).commit();
    }

    private static boolean greek(Context c) {
        int chosen = language(c);
        return chosen == GREEK || chosen == AS_MAPS && "el".equals(Locale.getDefault().getLanguage());
    }

    // ---- saying it: all on AUDIO's thread ----------------------------------------------

    private static TextToSpeech engine;
    private static long failedAt;
    private static int said;
    private static ScheduledFuture<?> idle;

    /** After the chime and any direction Maps is saying: [m]. False when it could not be said. */
    private static boolean announce(Context c, Message m, int how) {
        AudioManager am = (AudioManager) c.getSystemService(Context.AUDIO_SERVICE);
        AudioFocusRequest focus = null;
        try {
            // Voice alone waits for Maps' direction first; after a chime the music is down already and stays down.
            if (how == VOICE) afterGuidance(am);
            focus = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                    .setAudioAttributes(attributes())
                    .build();
            if (am != null) am.requestAudioFocus(focus);
            if (how == CHIME_THEN_VOICE) {
                long chimed = SystemClock.elapsedRealtime() + CHIME_MS;
                engine(c);   // started meanwhile, when it isn't yet
                Thread.sleep(Math.max(0, chimed - SystemClock.elapsedRealtime()));
                afterGuidance(am);
            }
            return say(c, m);
        } catch (Throwable t) {
            android.util.Log.w(TAG, "announce", t);
            return false;
        } finally {
            if (am != null && focus != null) am.abandonAudioFocusRequest(focus);
            letGoLater();
        }
    }

    private static AudioAttributes attributes() {
        return new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build();
    }

    private static void afterGuidance(AudioManager am) throws InterruptedException {
        if (am == null) return;
        for (long waited = 0; waited < GUIDANCE_MS && guiding(am); waited += 200L) Thread.sleep(200L);
    }

    private static boolean guiding(AudioManager am) {
        for (AudioPlaybackConfiguration p : am.getActivePlaybackConfigurations()) {
            if (p.getAudioAttributes().getUsage() == AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE) return true;
        }
        return false;
    }

    /** The engine, started if need be; null when the phone has none that answers (asked again after a minute). */
    private static TextToSpeech engine(Context c) {
        if (engine != null) return engine;
        long now = SystemClock.elapsedRealtime();
        if (failedAt != 0 && now - failedAt < RETRY_MS) return null;
        TextToSpeech t = null;
        try {
            final CountDownLatch ready = new CountDownLatch(1);
            final int[] status = {TextToSpeech.ERROR};
            t = new TextToSpeech(c, new TextToSpeech.OnInitListener() {
                @Override public void onInit(int s) {
                    status[0] = s;
                    ready.countDown();
                }
            });
            if (ready.await(READY_MS, TimeUnit.MILLISECONDS) && status[0] == TextToSpeech.SUCCESS) {
                t.setAudioAttributes(attributes());
                failedAt = 0;
                engine = t;
                return t;
            }
        } catch (Throwable e) {
            android.util.Log.w(TAG, "engine", e);
        }
        android.util.Log.i(TAG, "no text-to-speech engine answered");
        failedAt = now;
        shutdown(t);
        return null;
    }

    private static void close() {
        TextToSpeech t = engine;
        engine = null;
        shutdown(t);
    }

    private static void shutdown(TextToSpeech t) {
        try {
            if (t != null) t.shutdown();
        } catch (Throwable ignored) {
        }
    }

    /** The engine is let go after half an hour without an alert. */
    private static void letGoLater() {
        if (idle != null) idle.cancel(false);
        idle = engine == null ? null : AUDIO.schedule(new Runnable() {
            @Override public void run() { close(); }
        }, IDLE_MIN, TimeUnit.MINUTES);
    }

    private static boolean speaks(TextToSpeech t, boolean greek) {
        Locale maps = Locale.getDefault();
        Locale l = greek ? new Locale("el", "GR") : "en".equals(maps.getLanguage()) ? maps : Locale.ENGLISH;
        return t.setLanguage(l) >= TextToSpeech.LANG_AVAILABLE;
    }

    /** Says [m] and waits until it is said. False when it could not be. */
    private static boolean say(Context c, Message m) {
        // Twice: an engine updated or killed since the last alert answers the first try with an error.
        for (int attempt = 0; attempt < 2; attempt++) {
            TextToSpeech t = engine(c);
            if (t == null) return false;
            try {
                boolean greek = greek(c);
                if (!speaks(t, greek)) {
                    // No Greek voice on the phone: English rather than nothing.
                    if (!greek || !speaks(t, false)) {
                        android.util.Log.i(TAG, "the engine has no voice for this language");
                        return false;
                    }
                    greek = false;
                }
                String text = m.text(greek, SystemClock.elapsedRealtime());
                if (loudly(c, t, text) || spoken(t, text, null)) {
                    android.util.Log.i(TAG, text);
                    return true;
                }
            } catch (Throwable e) {
                android.util.Log.w(TAG, "say", e);
            }
            close();
        }
        return false;
    }

    /** Says [text] as loud as Voice volume asks. False when it is Normal, or the engine writes nothing to raise. */
    private static boolean loudly(Context c, TextToSpeech t, String text) {
        int volume = volume(c);
        if (volume == NORMAL) return false;
        File wav = new File(c.getCacheDir(), "voice-alert.wav");
        try {
            Speech speech = spoken(t, text, wav) ? Speech.read(wav) : null;
            if (speech == null) {
                android.util.Log.i(TAG, "nothing written to make louder");
                return false;
            }
            speech.raisedTo(LEVELS[volume]).play(attributes());
            return true;
        } catch (Throwable e) {
            android.util.Log.w(TAG, "loudly", e);
            return false;
        } finally {
            wav.delete();
        }
    }

    /** Has the engine say [text], or write it to [wav] when there is one, and waits for it. False when it did not. */
    private static boolean spoken(TextToSpeech t, String text, final File wav) throws InterruptedException {
        final String id = "voice-alert-" + ++said;
        final CountDownLatch over = new CountDownLatch(1);
        final boolean[] failed = {false};
        t.setOnUtteranceProgressListener(new UtteranceProgressListener() {
            @Override public void onStart(String u) {}
            @Override public void onDone(String u) { end(u, false); }
            @Override public void onStop(String u, boolean interrupted) { end(u, wav != null); }
            @Override public void onError(String u) { end(u, true); }
            @Override public void onError(String u, int code) { end(u, true); }

            private void end(String u, boolean bad) {
                if (!id.equals(u)) return;
                failed[0] = bad;
                over.countDown();
            }
        });
        int asked = wav == null ? t.speak(text, TextToSpeech.QUEUE_FLUSH, null, id)
                : t.synthesizeToFile(text, new Bundle(), wav, id);
        if (asked != TextToSpeech.SUCCESS) return false;
        boolean ended = over.await(wav == null ? SAY_MS : WRITE_MS, TimeUnit.MILLISECONDS);
        return !failed[0] && (ended || wav == null);
    }
}
