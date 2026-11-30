package dev.nickmiyasato.gravadorwa;

import android.content.Context;
import android.content.SharedPreferences;
import android.media.MediaRecorder;

final class Prefs {
    static final int[] SOURCES = {
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            MediaRecorder.AudioSource.MIC,
            MediaRecorder.AudioSource.VOICE_COMMUNICATION,
            MediaRecorder.AudioSource.CAMCORDER,
            MediaRecorder.AudioSource.UNPROCESSED
    };
    static final String[] SOURCE_NAMES = {
            "Voice recognition (recomendado)",
            "Microfone",
            "Voice communication",
            "Camcorder",
            "Unprocessed"
    };

    static SharedPreferences get(Context c) {
        return c.getSharedPreferences("cfg", Context.MODE_PRIVATE);
    }

    static boolean auto(Context c) { return get(c).getBoolean("auto", true); }
    static boolean onlyWa(Context c) { return get(c).getBoolean("onlyWa", true); }
    static int sourceIndex(Context c) { return get(c).getInt("src", 0); }

    static String sourceName(int source) {
        for (int i = 0; i < SOURCES.length; i++) if (SOURCES[i] == source) return SOURCE_NAMES[i];
        return String.valueOf(source);
    }

    private Prefs() {}
}
