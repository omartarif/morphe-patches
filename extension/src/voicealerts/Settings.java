package voicealerts;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

/** Rows at the top of bearinmind's Waze &amp; external data source page: Alert sound, Voice volume, Voice language. */
public final class Settings {
    private Settings() {}

    /** From the patch, as [page] starts filling [body]. */
    public static void rows(Activity page, LinearLayout body) {
        try {
            add(page, body, "Alert sound", "sound", Voice.SOUND_LABELS, Voice.sound(page));
            add(page, body, "Voice volume", "volume", Voice.VOLUME_LABELS, Voice.volume(page));
            add(page, body, "Voice language", "language", Voice.LANGUAGE_LABELS, Voice.language(page));
        } catch (Throwable t) {
            android.util.Log.w(Voice.TAG, "settings", t);
        }
    }

    private static void add(final Activity page, LinearLayout body, final String title, final String key,
                            final String[] labels, int now) {
        final View row = row(page, title, labels[now]);
        final int[] chosen = {now};
        row.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                int theme = dark(page) ? android.R.style.Theme_DeviceDefault_Dialog_Alert
                        : android.R.style.Theme_DeviceDefault_Light_Dialog_Alert;
                new AlertDialog.Builder(page, theme)
                        .setTitle(title)
                        .setSingleChoiceItems(labels, chosen[0], new DialogInterface.OnClickListener() {
                            @Override public void onClick(DialogInterface d, int which) {
                                d.dismiss();
                                chosen[0] = which;
                                // Read at every alert, so no restart; played now, to hear it.
                                Voice.set(page, key, which);
                                TextView sub = subtitle(row);
                                if (sub != null) sub.setText(labels[which]);
                                Voice.sample(page.getApplicationContext(), unsaid(page));
                            }
                        })
                        .setNegativeButton("Cancel", null)
                        .show();
            }
        });
        body.addView(row);
    }

    private static Runnable unsaid(final Activity page) {
        return new Runnable() {
            @Override public void run() {
                page.runOnUiThread(new Runnable() {
                    @Override public void run() {
                        Toast.makeText(page, "This phone's text-to-speech can't say it", Toast.LENGTH_LONG).show();
                    }
                });
            }
        };
    }

    /** One of his own rows, to look like the rest of the page; else a plain one. */
    private static View row(Activity page, String title, String sub) {
        try {
            Method m = page.getClass().getDeclaredMethod("rowBase", String.class, String.class);
            m.setAccessible(true);
            View row = (View) m.invoke(page, title, sub);
            if (subtitle(row) != null) return row;
        } catch (Throwable t) {
            android.util.Log.i(Voice.TAG, "not found: rowBase (" + t + ")");
        }
        int pad = Math.round(20 * page.getResources().getDisplayMetrics().density);
        int color = dark(page) ? 0xFFE3E3E3 : 0xFF1F1F1F;
        LinearLayout row = new LinearLayout(page), column = new LinearLayout(page);
        column.setOrientation(LinearLayout.VERTICAL);
        row.setPadding(pad, pad / 2, pad, pad / 2);
        for (int i = 0; i < 2; i++) {
            TextView t = new TextView(page);
            t.setText(i == 0 ? title : sub);
            t.setTextColor(color);
            t.setTextSize(i == 0 ? 16 : 14);
            column.addView(t);
        }
        row.addView(column);
        return row;
    }

    private static TextView subtitle(View row) {
        if (!(row instanceof ViewGroup) || !(((ViewGroup) row).getChildAt(0) instanceof ViewGroup)) return null;
        View second = ((ViewGroup) ((ViewGroup) row).getChildAt(0)).getChildAt(1);
        return second instanceof TextView ? (TextView) second : null;
    }

    private static boolean dark(Activity page) {
        try {
            Field f = page.getClass().getDeclaredField("dark");
            f.setAccessible(true);
            return f.getBoolean(page);
        } catch (Throwable t) {
            return (page.getResources().getConfiguration().uiMode & 0x30) == 0x20;
        }
    }
}
