package dev.nickmiyasato.gravadorwa;

import android.Manifest;
import android.accessibilityservice.AccessibilityService;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.media.AudioManager;
import android.media.MediaRecorder;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.provider.MediaStore;
import android.view.accessibility.AccessibilityEvent;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Serviço de acessibilidade: detecta chamada VoIP (modo de áudio IN_COMMUNICATION)
 * enquanto o WhatsApp está em uso e grava pelo microfone.
 */
public class CallRecorderService extends AccessibilityService {

    static volatile CallRecorderService instance;

    static final String CHANNEL = "rec";
    static final int NOTIF_REC = 1;
    static final int NOTIF_INFO = 2;
    static final String ACTION_STOP = "dev.nickmiyasato.gravadorwa.STOP";
    static final String REL_PATH = Environment.DIRECTORY_MUSIC + "/GravadorWA";

    private AudioManager am;
    private Handler handler;
    private String lastPkg = "";
    private long lastWaSeen = 0;
    private long notInCallSince = 0;
    private boolean manual = false;
    private boolean suppressedUntilCallEnds = false;

    private MediaRecorder rec;
    private ParcelFileDescriptor pfd;
    private Uri curUri;
    private long recStart;

    private Object modeListener; // AudioManager.OnModeChangedListener (API 31+)

    private final Runnable poll = new Runnable() {
        @Override public void run() {
            checkMode();
            handler.postDelayed(this, 1000);
        }
    };

    private final BroadcastReceiver stopReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            if (isInCall()) suppressedUntilCallEnds = true;
            stopRecording();
        }
    };

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        instance = this;
        am = (AudioManager) getSystemService(AUDIO_SERVICE);
        handler = new Handler(Looper.getMainLooper());
        createChannel();

        if (Build.VERSION.SDK_INT >= 31) {
            AudioManager.OnModeChangedListener l = mode -> checkMode();
            modeListener = l;
            am.addOnModeChangedListener(getMainExecutor(), l);
        }
        handler.post(poll);

        IntentFilter f = new IntentFilter(ACTION_STOP);
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(stopReceiver, f, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(stopReceiver, f);
        }
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent e) {
        if (e == null) return;
        CharSequence p = e.getPackageName();
        if (p != null) {
            lastPkg = p.toString();
            if (isWa(lastPkg)) lastWaSeen = SystemClock.elapsedRealtime();
        }
        checkMode();
    }

    @Override public void onInterrupt() {}

    @Override
    public void onDestroy() {
        stopRecording();
        if (handler != null) handler.removeCallbacksAndMessages(null);
        if (Build.VERSION.SDK_INT >= 31 && modeListener != null) {
            try { am.removeOnModeChangedListener((AudioManager.OnModeChangedListener) modeListener); } catch (Exception ignored) {}
        }
        try { unregisterReceiver(stopReceiver); } catch (Exception ignored) {}
        instance = null;
        super.onDestroy();
    }

    // ------------------------------------------------------------------

    static boolean isWa(String pkg) {
        return pkg != null && (pkg.equals("com.whatsapp") || pkg.equals("com.whatsapp.w4b"));
    }

    boolean isInCall() {
        return am != null && am.getMode() == AudioManager.MODE_IN_COMMUNICATION;
    }

    boolean isRecording() { return rec != null; }

    private void checkMode() {
        if (am == null) return;
        boolean inCall = isInCall();
        long now = SystemClock.elapsedRealtime();

        if (inCall) {
            notInCallSince = 0;
            if (rec == null && !suppressedUntilCallEnds && Prefs.auto(this)) {
                boolean wa = isWa(lastPkg) || (now - lastWaSeen) < 60_000;
                if (wa || !Prefs.onlyWa(this)) startRecording(false);
            }
        } else {
            if (notInCallSince == 0) notInCallSince = now;
            // espera 3s fora de chamada antes de parar (evita cortes em trocas rápidas de modo)
            if (now - notInCallSince > 3000) {
                suppressedUntilCallEnds = false;
                if (rec != null && !manual) stopRecording();
            }
        }
    }

    synchronized boolean startRecording(boolean manualStart) {
        if (rec != null) return true;
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            info("Sem permissão de microfone", "Abra o Gravador WA e conceda a permissão.");
            return false;
        }

        List<Integer> order = new ArrayList<>();
        order.add(Prefs.SOURCES[Prefs.sourceIndex(this)]);
        for (int s : Prefs.SOURCES) if (!order.contains(s)) order.add(s);

        String name = "WA_" + new SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.US).format(new Date()) + ".m4a";
        String lastErr = "";
        for (int source : order) {
            try {
                ContentValues cv = new ContentValues();
                cv.put(MediaStore.Audio.Media.DISPLAY_NAME, name);
                cv.put(MediaStore.Audio.Media.MIME_TYPE, "audio/mp4");
                cv.put(MediaStore.Audio.Media.RELATIVE_PATH, REL_PATH);
                cv.put(MediaStore.Audio.Media.IS_PENDING, 1);
                curUri = getContentResolver().insert(
                        MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), cv);
                if (curUri == null) throw new IllegalStateException("MediaStore insert falhou");
                pfd = getContentResolver().openFileDescriptor(curUri, "w");

                MediaRecorder r = Build.VERSION.SDK_INT >= 31 ? new MediaRecorder(this) : new MediaRecorder();
                r.setAudioSource(source);
                r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4);
                r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC);
                r.setAudioSamplingRate(44100);
                r.setAudioEncodingBitRate(96000);
                r.setAudioChannels(1);
                r.setOutputFile(pfd.getFileDescriptor());
                r.prepare();
                r.start();
                rec = r;
                manual = manualStart;
                recStart = SystemClock.elapsedRealtime();
                showRecordingNotification(Prefs.sourceName(source));
                return true;
            } catch (Exception ex) {
                lastErr = Prefs.sourceName(source) + ": " + ex.getMessage();
                cleanupFailed();
            }
        }
        info("Não foi possível gravar", lastErr);
        return false;
    }

    synchronized void stopRecording() {
        if (rec == null) return;
        boolean ok = true;
        try { rec.stop(); } catch (Exception ex) { ok = false; }
        try { rec.release(); } catch (Exception ignored) {}
        rec = null;
        manual = false;
        try { if (pfd != null) pfd.close(); } catch (Exception ignored) {}
        pfd = null;

        if (Build.VERSION.SDK_INT >= 29) {
            try { stopForeground(STOP_FOREGROUND_REMOVE); } catch (Exception ignored) {}
        }
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.cancel(NOTIF_REC);

        if (curUri != null) {
            if (ok) {
                ContentValues cv = new ContentValues();
                cv.put(MediaStore.Audio.Media.IS_PENDING, 0);
                getContentResolver().update(curUri, cv, null, null);
                long secs = (SystemClock.elapsedRealtime() - recStart) / 1000;
                info("Gravação salva", "Música/GravadorWA — " + secs + "s");
            } else {
                try { getContentResolver().delete(curUri, null, null); } catch (Exception ignored) {}
            }
        }
        curUri = null;
    }

    private void cleanupFailed() {
        try { if (pfd != null) pfd.close(); } catch (Exception ignored) {}
        pfd = null;
        if (curUri != null) {
            try { getContentResolver().delete(curUri, null, null); } catch (Exception ignored) {}
        }
        curUri = null;
    }

    // ------------------------------------------------------------------

    private void createChannel() {
        NotificationChannel ch = new NotificationChannel(CHANNEL, "Gravação", NotificationManager.IMPORTANCE_LOW);
        getSystemService(NotificationManager.class).createNotificationChannel(ch);
    }

    private PendingIntent openApp() {
        Intent i = new Intent(this, MainActivity.class);
        return PendingIntent.getActivity(this, 0, i, PendingIntent.FLAG_IMMUTABLE);
    }

    private void showRecordingNotification(String sourceName) {
        Intent stop = new Intent(ACTION_STOP).setPackage(getPackageName());
        PendingIntent stopPi = PendingIntent.getBroadcast(this, 1, stop,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification n = new Notification.Builder(this, CHANNEL)
                .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                .setContentTitle("Gravando chamada")
                .setContentText("Fonte: " + sourceName + " — use o viva-voz")
                .setOngoing(true)
                .setContentIntent(openApp())
                .addAction(new Notification.Action.Builder(null, "Parar", stopPi).build())
                .build();
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(NOTIF_REC, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE);
                return;
            }
        } catch (Exception ignored) {
            // alguns sistemas recusam foreground a partir do serviço de acessibilidade; segue só com a notificação
        }
        try { getSystemService(NotificationManager.class).notify(NOTIF_REC, n); } catch (Exception ignored) {}
    }

    private void info(String title, String text) {
        try {
            Notification n = new Notification.Builder(this, CHANNEL)
                    .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                    .setContentTitle(title)
                    .setContentText(text)
                    .setStyle(new Notification.BigTextStyle().bigText(text))
                    .setAutoCancel(true)
                    .setContentIntent(openApp())
                    .build();
            getSystemService(NotificationManager.class).notify(NOTIF_INFO, n);
        } catch (Exception ignored) {}
    }
}
