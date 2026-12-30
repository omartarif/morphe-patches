package voicealerts;

import java.util.Locale;

/** One alert to say: what it is in English and Greek, how far away it was at [at] and how fast it comes closer. */
final class Message {
    private final String english, greek, limit;
    private final double meters;
    private final float speed;
    private final boolean miles;
    private final long at;

    /** [limit]: the digits of a camera's limit, or ""; [meters]: NaN when not known; [at]: SystemClock.elapsedRealtime(). */
    Message(String english, String greek, String limit, double meters, float speed, boolean miles, long at) {
        this.english = english; this.greek = greek; this.limit = limit;
        this.meters = meters; this.speed = speed; this.miles = miles; this.at = at;
    }

    /** "Speed camera in 300 metres, limit 50": the distance is the one left at [now], not when it was seen. */
    String text(boolean inGreek, long now) {
        double left = Math.max(0, meters - speed * Math.max(0, now - at) / 1000.0);
        String text = (inGreek ? greek : english) + distance(left, miles, inGreek);
        return limit.isEmpty() ? text : text + (inGreek ? ", όριο " : ", limit ") + limit;
    }

    /** " in 300 metres", " in 1.2 kilometres", " in 500 feet", " in 0.3 miles"; " ahead" when almost there or not known. */
    static String distance(double m, boolean miles, boolean inGreek) {
        String ahead = inGreek ? " μπροστά" : " ahead";
        if (Double.isNaN(m)) return ahead;
        if (miles) {
            long ft = Math.round(m * 3.28084 / 100) * 100;
            if (ft < 200) return ahead;
            if (ft < 1000) return inGreek ? " σε " + ft + " πόδια" : " in " + ft + " feet";
            String mi = decimal(m / 1609.344, inGreek);
            if (mi.equals("1")) return inGreek ? " σε 1 μίλι" : " in 1 mile";
            return inGreek ? " σε " + mi + " μίλια" : " in " + mi + " miles";
        }
        long r = Math.round(m / 50) * 50;
        if (r < 100) return ahead;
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

    private static String digits(String s) {
        int end = 0;
        while (end < s.length() && s.charAt(end) >= '0' && s.charAt(end) <= '9') end++;
        return s.substring(0, end);
    }

    /** A camera by bearinmind's label: "Speed camera · 50 km/h", "Red light camera", "License plate reader · Genetec". */
    static Message camera(String label, double meters, float speed, boolean miles, long at) {
        String all = label == null ? "" : label.trim();
        int dot = all.indexOf(" · ");
        String en = dot < 0 ? all : all.substring(0, dot), more = dot < 0 ? "" : all.substring(dot + 3).trim();
        String el;
        if (en.startsWith("Red light")) el = "Κάμερα σε φανάρι";
        else if (en.startsWith("Average")) el = "Κάμερα μέσης ταχύτητας";
        else if (en.startsWith("Stop")) el = "Κάμερα σε στοπ";
        else if (en.startsWith("Speed")) el = "Κάμερα ταχύτητας";
        else if (en.startsWith("Flock") || en.startsWith("License plate")) {
            el = "Κάμερα πινακίδων";
            more = "";   // its maker, not a limit
        } else el = "Κάμερα";
        return new Message(en.isEmpty() ? "Camera" : en, el, digits(more), meters, speed, miles, at);
    }

    /** An alert by Waze's AlerterType number (-1: not known); [title] is Waze's own, in Waze's language. */
    static Message waze(int type, String title, double meters, float speed, boolean miles, long at) {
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
                boolean hazard = type == 5 || type == 21;
                en = hazard ? "Hazard" : "Waze alert";
                el = hazard ? "Κίνδυνος στον δρόμο" : "Ειδοποίηση από το Waze";
                // Waze's title says which ("Object on road ahead"): used by the voice of its own language.
                String own = bare(title);
                if (greekLetters(own)) el = own;
                else if (!own.isEmpty() && "en".equals(Locale.getDefault().getLanguage())) en = own;
        }
        return new Message(en, el, "", meters, speed, miles, at);
    }

    /** [title] without the "ahead" it ends in: the distance is said after it. */
    static String bare(String title) {
        return title == null ? "" : title.trim().replaceFirst("(?iu)\\s+(ahead|(πιο\\s+)?μπροστά)[.!]?$", "");
    }

    private static boolean greekLetters(String s) {
        for (int i = 0; i < s.length(); i++) {
            if (Character.UnicodeBlock.of(s.charAt(i)) == Character.UnicodeBlock.GREEK) return true;
        }
        return false;
    }
}
