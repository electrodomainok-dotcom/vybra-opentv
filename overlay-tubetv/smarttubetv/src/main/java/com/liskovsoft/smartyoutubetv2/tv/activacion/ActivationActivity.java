package com.liskovsoft.smartyoutubetv2.tv.activacion;

// ============================================================
// VYBRA TV (SmartTube) — Puerta de activación por código
// Mismo sistema que VYBRA música y Vybra Tube: Supabase,
// RPC validar_codigo_app con p_app = 'tv', código de 8 dígitos
// del mismo panel. Sin dependencias nuevas: HttpURLConnection
// + org.json, que ya vienen con Android. Java puro (el módulo
// smarttubetv no usa Kotlin) y Activity común, sin AndroidX.
//
// - ActivationActivity es la pantalla inicial (LAUNCHER),
//   con teclado numérico en pantalla para el control remoto.
// - GateKeeper revalida cada 60 s: si el código vence o se da
//   de baja desde el panel, frena la reproducción y vuelve a
//   la pantalla de activación. Corte absoluto.
// ============================================================

import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.GridLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

class VybraGate {
    static final String SUPABASE_URL = "https://kvthbonhaamxmfqmeemi.supabase.co";
    static final String SUPABASE_ANON_KEY = "eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9.eyJpc3MiOiJzdXBhYmFzZSIsInJlZiI6Imt2dGhib25oYWFteG1mcW1lZW1pIiwicm9sZSI6ImFub24iLCJpYXQiOjE3OTY2MTQ3MzIsImV4cCI6MjExMjE5MDczMn0.KG6LqYx2YyLzoscX0pWrCy4I9Roi2UpaLVE_jmBF2PE";
    static final String PREFS = "activacion";
    static final String KEY_CODIGO = "codigo_guardado";
    static final String APP_ID = "tv";
    static final String MAIN_ACTIVITY = "com.liskovsoft.smartyoutubetv2.tv.ui.main.SplashActivity";
    static final String GATE_ACTIVITY = "com.liskovsoft.smartyoutubetv2.tv.activacion.ActivationActivity";
    static final String[] SERVICIOS = {
            "com.liskovsoft.smartyoutubetv2.common.misc.RemoteControlService",
            "com.liskovsoft.smartyoutubetv2.common.misc.BackgroundPlaybackService"
    };
    static final long REVALIDAR_CADA_MS = 60_000L;

    static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor();

    static String deviceId(Context context) {
        String id = Settings.Secure.getString(context.getContentResolver(), Settings.Secure.ANDROID_ID);
        return id != null ? id : "sin-id";
    }

    /** Nombre legible del equipo para el panel: marca, modelo y Android. */
    static String deviceNombre() {
        String marca = android.os.Build.MANUFACTURER != null ? android.os.Build.MANUFACTURER.trim() : "";
        String modelo = android.os.Build.MODEL != null ? android.os.Build.MODEL.trim() : "";
        String base;
        if (modelo.isEmpty()) base = marca;
        else if (marca.isEmpty() || modelo.toLowerCase().startsWith(marca.toLowerCase())) base = modelo;
        else base = marca + " " + modelo;
        if (!base.isEmpty()) base = Character.toUpperCase(base.charAt(0)) + base.substring(1);
        String versionAndroid = android.os.Build.VERSION.RELEASE != null ? android.os.Build.VERSION.RELEASE.trim() : "";
        return versionAndroid.isEmpty() ? base : base + " \u00b7 Android " + versionAndroid;
    }

    /** Devuelve: ok | no_existe | vencido | desactivado | otro_dispositivo | sin_conexion */
    static String validarCodigo(Context context, String codigo) {
        try {
            URL url = new URL(SUPABASE_URL + "/rest/v1/rpc/validar_codigo_app");
            HttpURLConnection conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("POST");
            conn.setDoOutput(true);
            conn.setConnectTimeout(10_000);
            conn.setReadTimeout(10_000);
            conn.setRequestProperty("Content-Type", "application/json");
            conn.setRequestProperty("apikey", SUPABASE_ANON_KEY);
            conn.setRequestProperty("Authorization", "Bearer " + SUPABASE_ANON_KEY);
            JSONObject body = new JSONObject()
                    .put("p_codigo", codigo)
                    .put("p_device", deviceId(context))
                    .put("p_app", APP_ID)
                    .put("p_nombre", deviceNombre());
            try (OutputStream os = conn.getOutputStream()) {
                os.write(body.toString().getBytes(StandardCharsets.UTF_8));
            }
            if (conn.getResponseCode() < 200 || conn.getResponseCode() > 299) return "sin_conexion";
            StringBuilder sb = new StringBuilder();
            try (BufferedReader br = new BufferedReader(new InputStreamReader(conn.getInputStream()))) {
                String line;
                while ((line = br.readLine()) != null) sb.append(line);
            }
            return sb.toString().trim().replace("\"", "");
        } catch (Exception e) {
            return "sin_conexion";
        }
    }

    static String mensajePara(String r) {
        switch (r) {
            case "no_existe": return "Ese código no existe. Revisá que esté bien escrito.";
            case "vencido": return "Tu código venció. Contactanos para renovarlo.";
            case "desactivado": return "Este código está desactivado. Contactanos.";
            case "otro_dispositivo": return "Este código ya se usa en otro televisor.";
            default: return "No se pudo validar. Revisá tu conexión e intentá de nuevo.";
        }
    }

    static boolean esRechazo(String r) {
        return r.equals("vencido") || r.equals("desactivado")
                || r.equals("otro_dispositivo") || r.equals("no_existe");
    }

    /** Frena los servicios de reproducción (y su notificación). */
    static void cortarReproduccion(Context context) {
        for (String svc : SERVICIOS) {
            try {
                Intent intent = new Intent();
                intent.setClassName(context, svc);
                context.stopService(intent);
            } catch (Exception ignored) {
            }
        }
    }
}

/** Revalidación en vivo mientras la app está en uso. */
class GateKeeper {
    private static boolean iniciado = false;
    private static final Handler HANDLER = new Handler(Looper.getMainLooper());

    static void iniciar(final Application app) {
        if (iniciado) return;
        iniciado = true;
        final Runnable tick = new Runnable() {
            @Override
            public void run() {
                final SharedPreferences prefs = app.getSharedPreferences(VybraGate.PREFS, Context.MODE_PRIVATE);
                final String guardado = prefs.getString(VybraGate.KEY_CODIGO, null);
                if (guardado != null && !guardado.trim().isEmpty()) {
                    VybraGate.EXECUTOR.execute(() -> {
                        String r = VybraGate.validarCodigo(app, guardado);
                        if (VybraGate.esRechazo(r)) {
                            CartelVencimiento.limpiar();
                            prefs.edit().remove(VybraGate.KEY_CODIGO).apply();
                            VybraGate.cortarReproduccion(app);
                            Intent intent = new Intent();
                            intent.setClassName(app, VybraGate.GATE_ACTIVITY);
                            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
                            app.startActivity(intent);
                        } else {
                            CartelVencimiento.refrescar(app);
                        }
                    });
                }
                HANDLER.postDelayed(this, VybraGate.REVALIDAR_CADA_MS);
            }
        };
        HANDLER.postDelayed(tick, VybraGate.REVALIDAR_CADA_MS);
    }
}

public class ActivationActivity extends Activity {

    private final StringBuilder codigo = new StringBuilder();
    private TextView display;
    private TextView errorView;
    private Button botonIngresar;
    private boolean validando = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        construirUi();

        SharedPreferences prefs = getSharedPreferences(VybraGate.PREFS, Context.MODE_PRIVATE);
        String guardado = prefs.getString(VybraGate.KEY_CODIGO, null);
        if (guardado != null && !guardado.trim().isEmpty()) {
            mostrarValidando(true);
            VybraGate.EXECUTOR.execute(() -> {
                String r = VybraGate.validarCodigo(this, guardado);
                runOnUiThread(() -> {
                    mostrarValidando(false);
                    if (r.equals("ok") || r.equals("sin_conexion")) {
                        entrar();
                    } else {
                        prefs.edit().remove(VybraGate.KEY_CODIGO).apply();
                        CartelVencimiento.limpiar();
                        errorView.setText(VybraGate.mensajePara(r));
                    }
                });
            });
        }
    }

    private void entrar() {
        GateKeeper.iniciar(getApplication());
        CartelVencimiento.refrescar(this);
        Intent intent = new Intent();
        intent.setClassName(this, VybraGate.MAIN_ACTIVITY);
        startActivity(intent);
        finish();
    }

    private void mostrarValidando(boolean v) {
        validando = v;
        botonIngresar.setEnabled(!v);
        botonIngresar.setText(v ? "Validando…" : "ENTRAR");
    }

    private void agregarDigito(char d) {
        if (validando || codigo.length() >= 8) return;
        codigo.append(d);
        errorView.setText("");
        actualizarDisplay();
    }

    private void borrar() {
        if (validando || codigo.length() == 0) return;
        codigo.deleteCharAt(codigo.length() - 1);
        actualizarDisplay();
    }

    private void actualizarDisplay() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 8; i++) {
            if (i > 0) sb.append(' ');
            sb.append(i < codigo.length() ? codigo.charAt(i) : '–');
        }
        display.setText(sb.toString());
    }

    private void intentar() {
        if (validando) return;
        if (codigo.length() != 8) {
            errorView.setText("El código tiene 8 dígitos: completalo para ingresar.");
            return;
        }
        mostrarValidando(true);
        errorView.setText("");
        final String ingresado = codigo.toString();
        VybraGate.EXECUTOR.execute(() -> {
            String r = VybraGate.validarCodigo(this, ingresado);
            runOnUiThread(() -> {
                mostrarValidando(false);
                if (r.equals("ok")) {
                    getSharedPreferences(VybraGate.PREFS, Context.MODE_PRIVATE)
                            .edit().putString(VybraGate.KEY_CODIGO, ingresado).apply();
                    entrar();
                } else {
                    errorView.setText(VybraGate.mensajePara(r));
                }
            });
        });
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode >= KeyEvent.KEYCODE_0 && keyCode <= KeyEvent.KEYCODE_9) {
            agregarDigito((char) ('0' + (keyCode - KeyEvent.KEYCODE_0)));
            return true;
        }
        if (keyCode >= KeyEvent.KEYCODE_NUMPAD_0 && keyCode <= KeyEvent.KEYCODE_NUMPAD_9) {
            agregarDigito((char) ('0' + (keyCode - KeyEvent.KEYCODE_NUMPAD_0)));
            return true;
        }
        if (keyCode == KeyEvent.KEYCODE_DEL || keyCode == KeyEvent.KEYCODE_FORWARD_DEL) {
            borrar();
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    private int px(int v) {
        return (int) (v * getResources().getDisplayMetrics().density);
    }

    private GradientDrawable fondoBoton(int color) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(px(12));
        return g;
    }

    private Button crearBoton(String texto, final Runnable accion) {
        final Button b = new Button(this);
        b.setText(texto);
        b.setTextColor(Color.WHITE);
        b.setTextSize(22);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setBackground(fondoBoton(Color.rgb(58, 26, 110)));
        b.setFocusable(true);
        b.setFocusableInTouchMode(false);
        GridLayout.LayoutParams lp = new GridLayout.LayoutParams();
        lp.width = px(110);
        lp.height = px(64);
        lp.setMargins(px(6), px(6), px(6), px(6));
        b.setLayoutParams(lp);
        b.setOnFocusChangeListener((v, hasFocus) -> {
            b.setBackground(fondoBoton(hasFocus ? Color.rgb(147, 51, 234) : Color.rgb(58, 26, 110)));
            b.setScaleX(hasFocus ? 1.06f : 1f);
            b.setScaleY(hasFocus ? 1.06f : 1f);
        });
        b.setOnClickListener(v -> accion.run());
        return b;
    }

    private void construirUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER_HORIZONTAL);
        root.setPadding(px(28), px(30), px(28), px(30));
        GradientDrawable fondo = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{Color.rgb(10, 6, 24), Color.rgb(46, 10, 82), Color.rgb(10, 6, 24)});
        root.setBackground(fondo);
        root.setLayoutParams(new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        TextView titulo = new TextView(this);
        titulo.setText("VYBRA TUBE");
        titulo.setTextColor(Color.WHITE);
        titulo.setTextSize(42);
        titulo.setGravity(Gravity.CENTER);
        titulo.setTypeface(Typeface.DEFAULT_BOLD);
        root.addView(titulo);

        TextView subtitulo = new TextView(this);
        subtitulo.setText("Ingresá tu código de acceso de 8 dígitos con el control remoto.");
        subtitulo.setTextColor(Color.rgb(230, 220, 255));
        subtitulo.setTextSize(18);
        subtitulo.setGravity(Gravity.CENTER);
        subtitulo.setPadding(0, px(8), 0, px(14));
        root.addView(subtitulo);

        display = new TextView(this);
        display.setTextColor(Color.WHITE);
        display.setTextSize(38);
        display.setGravity(Gravity.CENTER);
        display.setTypeface(Typeface.DEFAULT_BOLD);
        display.setPadding(px(20), px(10), px(20), px(10));
        GradientDrawable caja = new GradientDrawable();
        caja.setColor(Color.rgb(36, 18, 67));
        caja.setCornerRadius(px(12));
        caja.setStroke(px(2), Color.rgb(123, 31, 224));
        display.setBackground(caja);
        root.addView(display);
        actualizarDisplay();

        errorView = new TextView(this);
        errorView.setTextColor(Color.rgb(255, 179, 179));
        errorView.setTextSize(16);
        errorView.setGravity(Gravity.CENTER);
        errorView.setPadding(0, px(10), 0, px(4));
        errorView.setMinHeight(px(26));
        root.addView(errorView);

        GridLayout pad = new GridLayout(this);
        pad.setColumnCount(3);
        pad.setRowCount(4);
        LinearLayout.LayoutParams padLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        padLp.topMargin = px(8);
        pad.setLayoutParams(padLp);

        final Button[] primerBoton = new Button[1];
        String[][] teclas = {
                {"1", "2", "3"},
                {"4", "5", "6"},
                {"7", "8", "9"},
                {"BORRAR", "0", "INGRESAR"}
        };
        for (int fila = 0; fila < 4; fila++) {
            for (int col = 0; col < 3; col++) {
                String t = teclas[fila][col];
                Button b;
                if (t.equals("BORRAR")) {
                    b = crearBoton("⌫", this::borrar);
                } else if (t.equals("INGRESAR")) {
                    b = crearBoton("ENTRAR", this::intentar);
                    botonIngresar = b;
                } else {
                    final char d = t.charAt(0);
                    b = crearBoton(t, () -> agregarDigito(d));
                }
                if (fila == 0 && col == 0) primerBoton[0] = b;
                pad.addView(b);
            }
        }
        root.addView(pad);

        TextView ayuda = new TextView(this);
        ayuda.setText("Movete con las flechas del control y confirmá con OK. La tecla ⌫ borra.");
        ayuda.setTextColor(Color.rgb(180, 165, 215));
        ayuda.setTextSize(14);
        ayuda.setGravity(Gravity.CENTER);
        ayuda.setPadding(0, px(12), 0, 0);
        root.addView(ayuda);

        setContentView(root);
        if (primerBoton[0] != null) primerBoton[0].requestFocus();
    }
}
