package org.schabi.newpipe.apoyo;

import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;

import androidx.appcompat.app.AppCompatActivity;

import org.schabi.newpipe.R;

/**
 * Pantalla "Apoyame" de Mathias (Mathibostero), equivalente a la de Vybra Music.
 * Reemplaza la sección de donación original: foto, biografía, Instagram y
 * los tres niveles de suscripción mensual de Mercado Pago.
 */
public class ApoyoActivity extends AppCompatActivity {

    private static final String INSTAGRAM_URL = "https://www.instagram.com/mathibostero";
    private static final String LINK_5000 = "https://mpago.la/2LEDE65";
    private static final String LINK_10000 = "https://mpago.la/1GZKQyf";
    private static final String LINK_25000 = "https://mpago.la/292XYhH";

    @Override
    protected void onCreate(final Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_apoyo);
        setTitle("Apoyame");

        findViewById(R.id.apoyo_nivel_5000).setOnClickListener(v -> openUrl(LINK_5000));
        findViewById(R.id.apoyo_nivel_10000).setOnClickListener(v -> openUrl(LINK_10000));
        findViewById(R.id.apoyo_nivel_25000).setOnClickListener(v -> openUrl(LINK_25000));
        findViewById(R.id.apoyo_instagram).setOnClickListener(v -> openUrl(INSTAGRAM_URL));
    }

    private void openUrl(final String url) {
        startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
    }
}
