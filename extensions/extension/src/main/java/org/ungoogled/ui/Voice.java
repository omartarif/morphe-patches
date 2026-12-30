package org.ungoogled.ui;

import android.content.Context;
import android.content.SharedPreferences;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.media.AudioPlaybackConfiguration;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;

import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Says what is ahead -- "Speed camera in 300 metres, limit 50", "Police in 400 metres" -- with the phone's own
 * text-to-speech engine, after the chime or in place of it (Alert sound in Waze & external data source). In English
 * or Greek. Everything that touches the engine runs on Chime's audio thread, so alerts are said one at a time.
 */
final class Voice {
    private Voice() {}

    static final String KEY_SOUND = "alert_sound", KEY_LANGUAGE = "alert_voice_language";

    /** Alert sound's choices, in order. */
    static final int CHIME = 0, CHIME_THEN_VOICE = 1, VOICE = 2;
    static final String[] SOUND_LABELS = {"Chime", "Chime, then voice", "Voice"};
    /** Voice language's choices, in order. */
    static final int AS_MAPS = 0, ENGLISH = 1, GREEK = 2;
    static final String[] LANGUAGE_LABELS = {"Same as Maps (Greek, else English)", "English", "Ελληνικά"};

    /** Who listens for alerts now: the engine is kept ready while either does. */
    static final int CAMERAS = 0, WAZE = 1;

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final long READY_MS = 5_000L, SAY_MS = 12_000L, REST_MS = 60_000L;
    /** Longest wait for one of Maps' own spoken directions to finish first. */
    private static final long GUIDANCE_MS = 4_000L;

    // ---- settings ----------------------------------------------------------------------

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(Shapes.PREFS, Context.MODE_PRIVATE);
    }

    static int sound(Context c) {
        return Math.max(CHIME, Math.min(VOICE, prefs(c).getInt(KEY_SOUND, CHIME_THEN_VOICE)));
    }

    static void setSound(Context c, int which) {
        prefs(c).edit().putInt(KEY_SOUND, which).commit();
        prepare();
    }

    static int language(Context c) {
        return Math.max(AS_MAPS, Math.min(GREEK, prefs(c).getInt(KEY_LANGUAGE, AS_MAPS)));
    }

    static void setLanguage(Context c, int which) {
        prefs(c).edit().putInt(KEY_LANGUAGE, which).commit();
    }

    /** Whether alerts are said in Greek: chosen, or Maps' own language now. */
    static boolean greek(Context c) {
        int chosen = language(c);
        return chosen == GREEK || chosen == AS_MAPS && "el".equals(Locale.getDefault().getLanguage());
    }

    // ---- the engine --------------------------------------------------------------------

    /** Chime's audio thread only. */
    private static TextToSpeech engine;
    private static long failedAt;
    private static int said;

    /** Main thread only: one bit for each of CAMERAS, WAZE. */
    private static int listeners;
    private static final Runnable REST = () -> Chime.AUDIO.execute(Voice::close);

    /** Main thread: [who] started or stopped looking for alerts. The engine is let go a minute after the last stops. */
    static void listening(int who, boolean on) {
        listeners = on ? listeners | 1 << who : listeners & ~(1 << who);
        MAIN.removeCallbacks(REST);
        if (listeners == 0) MAIN.postDelayed(REST, REST_MS);
        else if (on) prepare();
    }

    /** Starts the engine ahead of the first alert, which would otherwise wait for it. */
    private static void prepare() {
        Context c = Shapes.appContext();
        if (c != null && sound(c) != CHIME) Chime.AUDIO.execute(() -> engine(c));
    }

    private static void close() {
        TextToSpeech t = engine;
        engine = null;
        if (t == null) return;
        try {
            t.shutdown();
        } catch (Throwable ignored) {
        }
    }

    /** The engine, started if need be; null when the phone has none that answers (asked again after a minute). */
    private static TextToSpeech engine(Context c) {
        if (engine != null) return engine;
        long now = SystemClock.elapsedRealtime();
        if (failedAt != 0 && now - failedAt < REST_MS) return null;
        TextToSpeech t = null;
        try {
            CountDownLatch ready = new CountDownLatch(1);
            int[] status = {TextToSpeech.ERROR};
            t = new TextToSpeech(c, s -> {
                status[0] = s;
                ready.countDown();
            });
            if (ready.await(READY_MS, TimeUnit.MILLISECONDS) && status[0] == TextToSpeech.SUCCESS) {
                t.setAudioAttributes(new AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build());
                failedAt = 0;
                return engine = t;
            }
        } catch (Throwable e) {
            android.util.Log.w("UA", "voice: engine", e);
        }
        android.util.Log.i("UA", "voice: no text-to-speech engine answered");
        failedAt = now;
        try {
            if (t != null) t.shutdown();
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static boolean speaks(TextToSpeech t, boolean greek) {
        Locale maps = Locale.getDefault();
        Locale l = greek ? new Locale("el", "GR") : "en".equals(maps.getLanguage()) ? maps : Locale.ENGLISH;
        return t.setLanguage(l) >= TextToSpeech.LANG_AVAILABLE;
    }

    /** Chime's audio thread: says [m] and waits until it is said. False when it could not be. */
    static boolean say(Context c, Message m) {
        // Twice: an engine updated or killed since the last alert answers the first try with an error.
        for (int attempt = 0; attempt < 2; attempt++) {
            TextToSpeech t = engine(c);
            if (t == null) return false;
            try {
                boolean greek = greek(c);
                if (!speaks(t, greek)) {
                    // No Greek voice on the phone: English rather than nothing.
                    if (!greek || !speaks(t, false)) {
                        android.util.Log.i("UA", "voice: the engine has no voice for this language");
                        return false;
                    }
                    greek = false;
                }
                String text = m.text(greek, PowerSaving.miles(), SystemClock.elapsedRealtime());
                String id = "ua-alert-" + ++said;
                CountDownLatch over = new CountDownLatch(1);
                boolean[] failed = {false};
                t.setOnUtteranceProgressListener(new UtteranceProgressListener() {
                    @Override public void onStart(String u) {}
                    @Override public void onDone(String u) { end(u, false); }
                    @Override public void onStop(String u, boolean interrupted) { end(u, false); }
                    @Override public void onError(String u) { end(u, true); }
                    @Override public void onError(String u, int code) { end(u, true); }

                    private void end(String u, boolean bad) {
                        if (!id.equals(u)) return;
                        failed[0] = bad;
                        over.countDown();
                    }
                });
                if (t.speak(text, TextToSpeech.QUEUE_FLUSH, null, id) == TextToSpeech.SUCCESS) {
                    over.await(SAY_MS, TimeUnit.MILLISECONDS);
                    if (!failed[0]) {
                        android.util.Log.i("UA", "voice: " + text);
                        return true;
                    }
                }
            } catch (Throwable e) {
                android.util.Log.w("UA", "voice", e);
            }
            close();
        }
        return false;
    }

    /** Chime's audio thread: waits for a spoken direction of Maps' own to finish, so the two are not said at once. */
    static void afterGuidance(AudioManager am) {
        if (am == null) return;
        try {
            for (long waited = 0; waited < GUIDANCE_MS && guiding(am); waited += 200L) Thread.sleep(200L);
        } catch (Throwable t) {
            android.util.Log.w("UA", "voice: guidance", t);
        }
    }

    private static boolean guiding(AudioManager am) {
        for (AudioPlaybackConfiguration p : am.getActivePlaybackConfigurations()) {
            if (p.getAudioAttributes().getUsage() == AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE) return true;
        }
        return false;
    }

    // ---- what is said ------------------------------------------------------------------

    /** One alert to say: what it is in both languages, how far away it was at [at] and how fast it comes closer. */
    static final class Message {
        private final String english, greek, limit;
        private final double meters;
        private final float speed;
        private final long at;

        /** [limit] as a camera shows it ("50 km/h", "25 mph"), or null; [at] in SystemClock.elapsedRealtime(). */
        Message(String english, String greek, String limit, double meters, float speed, long at) {
            this.english = english; this.greek = greek; this.limit = limit;
            this.meters = meters; this.speed = speed; this.at = at;
        }

        /** "Speed camera in 300 metres, limit 50": the distance is the one left at [now], not when it was seen. */
        String text(boolean inGreek, boolean miles, long now) {
            double left = Math.max(0, meters - speed * Math.max(0, now - at) / 1000.0);
            String text = (inGreek ? greek : english) + distance(left, miles, inGreek);
            String number = number(limit);
            return number.isEmpty() ? text : text + (inGreek ? ", όριο " : ", limit ") + number;
        }

        /** " in 300 metres", " in 1.2 kilometres", " in 500 feet", " in 0.3 miles"; " ahead" when almost there. */
        static String distance(double m, boolean miles, boolean inGreek) {
            if (miles) {
                long ft = Math.round(m * 3.28084 / 100) * 100;
                if (ft < 200) return inGreek ? " μπροστά" : " ahead";
                if (ft < 1000) return inGreek ? " σε " + ft + " πόδια" : " in " + ft + " feet";
                String mi = decimal(m / 1609.344, inGreek);
                if (mi.equals("1")) return inGreek ? " σε 1 μίλι" : " in 1 mile";
                return inGreek ? " σε " + mi + " μίλια" : " in " + mi + " miles";
            }
            long r = Math.round(m / 50) * 50;
            if (r < 100) return inGreek ? " μπροστά" : " ahead";
            if (r < 1000) return inGreek ? " σε " + r + " μέτρα" : " in " + r + " metres";
            String km = decimal(m / 1000, inGreek);
            if (km.equals("1")) return inGreek ? " σε 1 χιλιόμετρο" : " in 1 kilometre";
            return inGreek ? " σε " + km + " χιλιόμετρα" : " in " + km + " kilometres";
        }

        /** One decimal, none when it is 0; Greek writes (and its voices read) a comma. */
        private static String decimal(double v, boolean inGreek) {
            long tenths = Math.round(v * 10);
            return tenths % 10 == 0 ? String.valueOf(tenths / 10) : tenths / 10 + (inGreek ? "," : ".") + tenths % 10;
        }

        /** The digits [limit] starts with, or "". */
        private static String number(String limit) {
            if (limit == null) return "";
            int end = 0;
            while (end < limit.length() && limit.charAt(end) >= '0' && limit.charAt(end) <= '9') end++;
            return limit.substring(0, end);
        }
    }

    /** A camera from OpenStreetMap. */
    static Message camera(SpeedCameras.Camera cam, double meters, float speed) {
        String en, el;
        switch (cam.kind) {
            case SpeedCameras.RED_LIGHT: en = "Red light camera"; el = "Κάμερα σε φανάρι"; break;
            case SpeedCameras.AVERAGE: en = "Average speed camera"; el = "Κάμερα μέσης ταχύτητας"; break;
            case SpeedCameras.STOP: en = "Stop sign camera"; el = "Κάμερα σε στοπ"; break;
            case SpeedCameras.PLATE: en = "License plate reader"; el = "Κάμερα πινακίδων"; break;
            default: en = "Speed camera"; el = "Κάμερα ταχύτητας";
        }
        // A plate reader keeps its maker's name where the others keep their limit.
        String limit = cam.kind == SpeedCameras.PLATE ? null : cam.limit;
        return new Message(en, el, limit, meters, speed, SystemClock.elapsedRealtime());
    }

    /** An alert from Waze, by its AlerterType number; [title] is Waze's own, in Waze's language. */
    static Message waze(int type, int kind, String title, double meters, float speed) {
        String en, el;
        switch (type) {
            case 1: en = "Police"; el = "Αστυνομία"; break;
            case 2: en = "Crash"; el = "Ατύχημα"; break;
            case 3: en = "Traffic jam"; el = "Μποτιλιάρισμα"; break;
            case 4: en = "Traffic"; el = "Κίνηση"; break;
            case 7: en = "Road works"; el = "Έργα"; break;
            case 10: en = "Speed camera"; el = "Κάμερα ταχύτητας"; break;
            case 12: en = "Road closed"; el = "Κλειστός δρόμος"; break;
            case 19: en = "Blocked lane"; el = "Κλειστή λωρίδα"; break;
            case 20: en = "Bad weather"; el = "Κακοκαιρία"; break;
            case 26: en = "Animal on the road"; el = "Ζώο στον δρόμο"; break;
            case 32: en = "Sudden slowdown"; el = "Απότομη επιβράδυνση"; break;
            default:
                boolean hazard = kind == WazeAlerts.HAZARD;
                en = hazard ? "Hazard" : "Waze alert";
                el = hazard ? "Κίνδυνος στον δρόμο" : "Ειδοποίηση από το Waze";
                // Waze's title says which ("Object on road ahead"): used by the voice of its own language.
                String own = bare(title);
                if (greekLetters(own)) el = own;
                else if (!own.isEmpty() && "en".equals(Locale.getDefault().getLanguage())) en = own;
        }
        return new Message(en, el, null, meters, speed, SystemClock.elapsedRealtime());
    }

    /** [title] without the "ahead" it ends in: the distance is said after it. */
    static String bare(String title) {
        return title == null ? "" : title.trim().replaceFirst("(?iu)\\s+(ahead|(πιο\\s+)?μπροστά)[.!]?$", "");
    }

    private static boolean greekLetters(String s) {
        for (int i = 0; i < s.length(); i++) {
            if (Character.UnicodeScript.of(s.charAt(i)) == Character.UnicodeScript.GREEK) return true;
        }
        return false;
    }

    /** What Alert sound and Voice language play when one is chosen. */
    static Message sample() {
        return new Message("Speed camera", "Κάμερα ταχύτητας", "50 km/h", 300, 0f, SystemClock.elapsedRealtime());
    }
}
