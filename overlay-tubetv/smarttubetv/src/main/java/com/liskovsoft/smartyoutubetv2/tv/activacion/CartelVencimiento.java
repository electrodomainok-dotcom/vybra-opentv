package com.liskovsoft.smartyoutubetv2.tv.activacion;

// ============================================================
// Cartelito de vencimiento VYBRA: pastilla chica que aparece
// solo cuando quedan 3 días o menos (naranja) y el último día
// muestra las horas (rojo). Sin dato o con más de 3 días no se
// muestra nada. Se refresca al entrar y con la revalidación
// de 60 s del GateKeeper, así al renovar desaparece solo.
// Datos: RPC estado_codigo_app (la misma de Vybra TV).
// ============================================================

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

public class CartelVencimiento {

    public interface Listener {
        void onCartelCambio(String texto, boolean rojo);
    }

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final List<Listener> LISTENERS = new ArrayList<>();
    private static String textoActual = null;
    private static boolean rojoActual = false;

    /** Regla de umbrales: devuelve el texto a mostrar o null si va oculto. */
    static String textoPara(Integer dias, int horas) {
        if (dias == null || dias > 3) return null;
        if (dias >= 1) return dias == 1 ? "Queda 1 día" : "Quedan " + dias + " días";
        if (horas > 1) return "Quedan " + horas + " horas";
        if (horas == 1) return "Queda 1 hora";
        return "Queda menos de 1 hora";
    }

    public static synchronized void registrar(Listener listener) {
        if (!LISTENERS.contains(listener)) LISTENERS.add(listener);
        final String texto = textoActual;
        final boolean rojo = rojoActual;
        MAIN.post(() -> listener.onCartelCambio(texto, rojo));
    }

    public static synchronized void desregistrar(Listener listener) {
        LISTENERS.remove(listener);
    }

    public static void limpiar() {
        publicar(null, false);
    }

    private static void publicar(String texto, boolean rojo) {
        final List<Listener> copia;
        synchronized (CartelVencimiento.class) {
            textoActual = texto;
            rojoActual = rojo;
            copia = new ArrayList<>(LISTENERS);
        }
        MAIN.post(() -> {
            for (Listener l : copia) l.onCartelCambio(texto, rojo);
        });
    }

    /** Consulta el estado del código guardado en segundo plano. */
    public static void refrescar(final Context context) {
        final Context app = context.getApplicationContext();
        VybraGate.EXECUTOR.execute(() -> {
            SharedPreferences prefs = app.getSharedPreferences(VybraGate.PREFS, Context.MODE_PRIVATE);
            String codigo = prefs.getString(VybraGate.KEY_CODIGO, null);
            if (codigo == null || codigo.trim().isEmpty()) {
                publicar(null, false);
                return;
            }
            int[] estado = obtenerDiasRestantes(codigo.trim());
            if (estado == null) {
                publicar(null, false);
            } else {
                publicar(textoPara(estado[0], estado[1]), estado[0] == 0);
            }
        });
    }

    /** [dias_restantes, horas_restantes] o null si no se sabe. */
    private static int[] obtenerDiasRestantes(String codigo) {
        try {
            URL url = new URL(VybraGate.SUPABASE_URL + "/rest/v1/rpc/estado_codigo_app");
            HttpURLConnection conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("POST");
            conn.setDoOutput(true);
            conn.setConnectTimeout(10_000);
            conn.setReadTimeout(10_000);
            conn.setRequestProperty("Content-Type", "application/json");
            conn.setRequestProperty("apikey", VybraGate.SUPABASE_ANON_KEY);
            conn.setRequestProperty("Authorization", "Bearer " + VybraGate.SUPABASE_ANON_KEY);
            JSONObject body = new JSONObject().put("p_codigo", codigo);
            try (OutputStream os = conn.getOutputStream()) {
                os.write(body.toString().getBytes(StandardCharsets.UTF_8));
            }
            if (conn.getResponseCode() < 200 || conn.getResponseCode() > 299) return null;
            StringBuilder sb = new StringBuilder();
            try (BufferedReader br = new BufferedReader(new InputStreamReader(conn.getInputStream()))) {
                String line;
                while ((line = br.readLine()) != null) sb.append(line);
            }
            JSONObject json = new JSONObject(sb.toString());
            if (!json.has("dias_restantes") || json.isNull("dias_restantes")) return null;
            return new int[]{json.optInt("dias_restantes"), json.optInt("horas_restantes")};
        } catch (Exception e) {
            return null;
        }
    }
}
