package dev.nickmiyasato.gravadorwa;

import android.Manifest;
import android.app.Activity;
import android.content.ComponentName;
import android.content.ContentUris;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.PowerManager;
import android.provider.MediaStore;
import android.provider.Settings;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;

public class MainActivity extends Activity {

    private TextView status;
    private LinearLayout list;
    private int pad;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        pad = (int) (12 * getResources().getDisplayMetrics().density);

        ScrollView sv = new ScrollView(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(pad * 2, pad * 2, pad * 2, pad * 2);
        sv.addView(root);

        status = new TextView(this);
        status.setTextSize(15);
        root.addView(status);

        header(root, "Configuração (uma vez)");
        root.addView(button("1. Permitir microfone e notificações", v -> askPermissions()));
        root.addView(text("Se o passo 2 aparecer como \"configuração restrita\": toque em \"Informações do app\" abaixo → menu ⋮ → \"Permitir configurações restritas\", e volte ao passo 2."));
        root.addView(button("Informações do app", v -> startActivity(new Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + getPackageName())))));
        root.addView(button("2. Ativar acessibilidade (Gravador WA)", v ->
                startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))));
        root.addView(button("3. Bateria sem restrições", v -> askBattery()));
        root.addView(button("4. Início automático (MIUI)", v -> openAutostart()));

        header(root, "Opções");
        Switch auto = new Switch(this);
        auto.setText("Gravar chamadas automaticamente");
        auto.setChecked(Prefs.auto(this));
        auto.setOnCheckedChangeListener((c, on) -> Prefs.get(this).edit().putBoolean("auto", on).apply());
        root.addView(auto);

        Switch onlyWa = new Switch(this);
        onlyWa.setText("Somente WhatsApp (desligue para gravar qualquer app de chamada)");
        onlyWa.setChecked(Prefs.onlyWa(this));
        onlyWa.setOnCheckedChangeListener((c, on) -> Prefs.get(this).edit().putBoolean("onlyWa", on).apply());
        root.addView(onlyWa);

        root.addView(text("Fonte de áudio (se a voz do outro lado não sair, teste outra):"));
        RadioGroup rg = new RadioGroup(this);
        for (int i = 0; i < Prefs.SOURCE_NAMES.length; i++) {
            RadioButton rb = new RadioButton(this);
            rb.setId(1000 + i);
            rb.setText(Prefs.SOURCE_NAMES[i]);
            rg.addView(rb);
        }
        rg.check(1000 + Prefs.sourceIndex(this));
        rg.setOnCheckedChangeListener((g, id) -> Prefs.get(this).edit().putInt("src", id - 1000).apply());
        root.addView(rg);

        header(root, "Manual");
        root.addView(button("● Gravar agora", v -> {
            CallRecorderService s = CallRecorderService.instance;
            if (s == null) { toast("Ative a acessibilidade primeiro (passo 2)"); return; }
            toast(s.startRecording(true) ? "Gravando" : "Falhou — veja a notificação");
            refresh();
        }));
        root.addView(button("■ Parar", v -> {
            CallRecorderService s = CallRecorderService.instance;
            if (s != null) s.stopRecording();
            refresh();
        }));

        header(root, "Gravações (toque = ouvir, segure = compartilhar)");
        list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        root.addView(list);

        root.addView(text("\nDica: coloque a chamada no VIVA-VOZ para a voz da outra pessoa ser gravada. "
                + "Arquivos ficam em Música/GravadorWA."));

        setContentView(sv);
    }

    @Override
    protected void onResume() {
        super.onResume();
        refresh();
    }

    private void refresh() {
        boolean mic = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;
        boolean a11y = a11yEnabled();
        PowerManager pm = getSystemService(PowerManager.class);
        boolean batt = pm.isIgnoringBatteryOptimizations(getPackageName());
        CallRecorderService s = CallRecorderService.instance;
        String st = (mic ? "✅" : "❌") + " Microfone\n"
                + (a11y ? "✅" : "❌") + " Acessibilidade\n"
                + (batt ? "✅" : "⚠️") + " Bateria sem restrições\n"
                + (s != null && s.isRecording() ? "🔴 GRAVANDO AGORA" : "Pronto");
        status.setText(st);
        loadRecordings();
    }

    private boolean a11yEnabled() {
        String v = Settings.Secure.getString(getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
        return v != null && v.contains(getPackageName() + "/");
    }

    private void askPermissions() {
        List<String> p = new ArrayList<>();
        p.add(Manifest.permission.RECORD_AUDIO);
        if (Build.VERSION.SDK_INT >= 33) p.add(Manifest.permission.POST_NOTIFICATIONS);
        requestPermissions(p.toArray(new String[0]), 1);
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] res) {
        refresh();
    }

    private void askBattery() {
        try {
            startActivity(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:" + getPackageName())));
        } catch (Exception e) {
            startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
        }
    }

    private void openAutostart() {
        try {
            Intent i = new Intent();
            i.setComponent(new ComponentName("com.miui.securitycenter",
                    "com.miui.permcenter.autostart.AutoStartManagementActivity"));
            startActivity(i);
        } catch (Exception e) {
            startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:" + getPackageName())));
            toast("Procure \"Início automático\" e ative");
        }
    }

    private void loadRecordings() {
        list.removeAllViews();
        Uri coll = MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
        String[] proj = {MediaStore.Audio.Media._ID, MediaStore.Audio.Media.DISPLAY_NAME, MediaStore.Audio.Media.DURATION};
        String sel = MediaStore.Audio.Media.RELATIVE_PATH + " LIKE ?";
        String[] args = {CallRecorderService.REL_PATH + "%"};
        int count = 0;
        try (Cursor c = getContentResolver().query(coll, proj, sel, args,
                MediaStore.Audio.Media.DATE_ADDED + " DESC")) {
            while (c != null && c.moveToNext()) {
                long id = c.getLong(0);
                String name = c.getString(1);
                long dur = c.getLong(2) / 1000;
                Uri uri = ContentUris.withAppendedId(coll, id);
                TextView t = new TextView(this);
                t.setText("▶ " + name + "  (" + dur / 60 + ":" + String.format("%02d", dur % 60) + ")");
                t.setPadding(0, pad, 0, pad);
                t.setTextSize(15);
                t.setOnClickListener(v -> {
                    Intent i = new Intent(Intent.ACTION_VIEW).setDataAndType(uri, "audio/*")
                            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    try { startActivity(i); } catch (Exception e) { toast("Nenhum player encontrado"); }
                });
                t.setOnLongClickListener(v -> {
                    Intent i = new Intent(Intent.ACTION_SEND).setType("audio/mp4")
                            .putExtra(Intent.EXTRA_STREAM, uri)
                            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    startActivity(Intent.createChooser(i, "Compartilhar gravação"));
                    return true;
                });
                list.addView(t);
                count++;
            }
        } catch (Exception e) {
            list.addView(text("Erro ao listar: " + e.getMessage()));
        }
        if (count == 0) list.addView(text("Nenhuma gravação ainda."));
    }

    // helpers -----------------------------------------------------------

    private void header(LinearLayout root, String s) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(17);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setPadding(0, pad * 2, 0, pad / 2);
        root.addView(t);
    }

    private TextView text(String s) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setPadding(0, pad / 2, 0, pad / 2);
        return t;
    }

    private Button button(String label, View.OnClickListener l) {
        Button btn = new Button(this);
        btn.setText(label);
        btn.setAllCaps(false);
        btn.setOnClickListener(l);
        return btn;
    }

    private void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_SHORT).show(); }
}
