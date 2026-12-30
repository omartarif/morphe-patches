package voicealerts;

import android.content.Context;
import android.location.Location;
import android.os.SystemClock;
import android.telephony.TelephonyManager;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * What bearinmind's Maps extension (org.ungoogled.ui) knows about the alert it is chiming for now, read by name. Only
 * its two chimes are hooked by the patch; everything here is best effort, so that an update of his that renames
 * something leaves a plainer sentence ("Camera ahead"), not a broken Maps.
 */
final class Bearinmind {
    private Bearinmind() {}

    private static final String UI = "org.ungoogled.ui.";

    private static Object field(String type, Object of, String name) throws Exception {
        Field f = (of == null ? Class.forName(UI + type) : of.getClass()).getDeclaredField(name);
        f.setAccessible(true);
        return f.get(of);
    }

    private static Object call(String type, String name) throws Exception {
        Method m = Class.forName(UI + type).getDeclaredMethod(name);
        m.setAccessible(true);
        return m.invoke(null);
    }

    private static void missing(String what, Throwable t) {
        android.util.Log.i(Voice.TAG, "not found: " + what + " (" + t + ")");
    }

    static Context app() {
        try {
            return (Context) Class.forName("android.app.ActivityThread").getMethod("currentApplication").invoke(null);
        } catch (Throwable t) {
            return null;
        }
    }

    /** Navigation's Mute state: his chimes keep quiet by themselves while it is on. */
    static boolean muted() {
        try {
            return (Boolean) call("NavMute", "muted");
        } catch (Throwable t) {
            missing("NavMute.muted", t);
            return false;
        }
    }

    /**
     * Whether distances are said in miles: by the country the phone's network is in, where the roads are; without a
     * network, as Maps shows them. Not by the phone's language alone: English (US) is common where roads are in km.
     */
    static boolean miles(Context c) {
        try {
            String country = ((TelephonyManager) c.getSystemService(Context.TELEPHONY_SERVICE)).getNetworkCountryIso();
            if (country != null && country.length() == 2) return "us gb lr mm".contains(country.toLowerCase(Locale.ROOT));
        } catch (Throwable t) {
            missing("network country", t);
        }
        try {
            return (Boolean) call("PowerSaving", "miles");
        } catch (Throwable t) {
            missing("PowerSaving.miles", t);
            return false;
        }
    }

    /** His own chime, from Voice's thread: the hook lets it through there. */
    static void chime(boolean camera) {
        try {
            call("Chime", camera ? "camera" : "alert");
        } catch (Throwable t) {
            missing("Chime", t);
        }
    }

    private static float speed(String type) {
        try {
            Location l = (Location) field(type, null, "last");
            return l != null && l.hasSpeed() ? l.getSpeed() : 0f;
        } catch (Throwable t) {
            return 0f;
        }
    }

    /** The camera chimed for: Ahead was told of it just before, as a label ("Speed camera · 50 km/h") and a distance. */
    static Message camera(Context c) {
        String label = "";
        double meters = Double.NaN;
        try {
            label = ((String[]) field("Ahead", null, "label"))[1];
            meters = ((double[]) field("Ahead", null, "meters"))[1];
        } catch (Throwable t) {
            missing("Ahead", t);
        }
        return Message.camera(label, meters, speed("SpeedCameras"), miles(c), SystemClock.elapsedRealtime());
    }

    /** The Waze alert chimed for: the one WazeAlerts noted last as alerted. */
    static Message waze(Context c) {
        long now = SystemClock.elapsedRealtime();
        try {
            String id = null;
            long latest = Long.MIN_VALUE;
            for (Map.Entry<?, ?> e : ((Map<?, ?>) field("WazeAlerts", null, "alerted")).entrySet()) {
                if ((Long) e.getValue() <= latest) continue;
                latest = (Long) e.getValue();
                id = (String) e.getKey();
            }
            for (Object a : (List<?>) field("WazeAlerts", null, "alerts")) {
                if (!field(null, a, "id").equals(id)) continue;
                double meters = Double.NaN;
                Location l = (Location) field("WazeAlerts", null, "last");
                if (l != null) {
                    float[] d = new float[1];
                    Location.distanceBetween(l.getLatitude(), l.getLongitude(),
                            (Double) field(null, a, "lat"), (Double) field(null, a, "lng"), d);
                    meters = d[0];
                }
                return Message.waze((Integer) field(null, a, "type"), (String) field(null, a, "title"),
                        meters, speed("WazeAlerts"), miles(c), now);
            }
        } catch (Throwable t) {
            missing("WazeAlerts", t);
        }
        // The nearest alert ahead, as his power saving screen shows it.
        String title = "";
        double meters = Double.NaN;
        try {
            title = ((String[]) field("Ahead", null, "label"))[0];
            meters = ((double[]) field("Ahead", null, "meters"))[0];
        } catch (Throwable t) {
            missing("Ahead", t);
        }
        return Message.waze(-1, title, meters, speed("WazeAlerts"), miles(c), now);
    }
}
