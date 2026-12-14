package com.liskovsoft.smartyoutubetv2.tv.ui.browse;

import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.view.View;
import android.widget.TextView;

import com.liskovsoft.sharedutils.helpers.MessageHelpers;
import com.liskovsoft.smartyoutubetv2.common.prefs.MainUIData;
import com.liskovsoft.smartyoutubetv2.tv.R;
import com.liskovsoft.smartyoutubetv2.tv.activacion.CartelVencimiento;
import com.liskovsoft.smartyoutubetv2.tv.ui.common.LeanbackActivity;

public class BrowseActivity extends LeanbackActivity {
    private static final String TAG = BrowseActivity.class.getSimpleName();

    private View mCartelContainer;
    private TextView mCartel;
    private final CartelVencimiento.Listener mCartelListener = (texto, rojo) -> {
        if (mCartelContainer == null || mCartel == null) return;
        if (texto == null) {
            mCartelContainer.setVisibility(View.GONE);
            return;
        }
        float density = getResources().getDisplayMetrics().density;
        GradientDrawable fondo = new GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                rojo
                        ? new int[]{Color.rgb(239, 68, 68), Color.rgb(185, 28, 28)}
                        : new int[]{Color.rgb(245, 158, 11), Color.rgb(217, 119, 6)});
        fondo.setCornerRadius(15 * density);
        mCartel.setBackground(fondo);
        mCartel.setText("●  " + texto);
        mCartelContainer.setVisibility(View.VISIBLE);
    };

    @Override
    public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        try {
            setContentView(R.layout.fragment_main);
        } catch (NoClassDefFoundError e) {
            // Failed resolution of: Landroidx/lifecycle/ViewTreeLifecycleOwner;
            MessageHelpers.showMessage(this, e.getMessage());
        }
        mCartelContainer = findViewById(R.id.cartel_vencimiento_container);
        mCartel = findViewById(R.id.cartel_vencimiento);
        CartelVencimiento.registrar(mCartelListener);
        CartelVencimiento.refrescar(this);
    }

    @Override
    protected void onResume() {
        super.onResume();
        CartelVencimiento.refrescar(this);
    }

    @Override
    protected void onDestroy() {
        CartelVencimiento.desregistrar(mCartelListener);
        super.onDestroy();
    }

    @Override
    protected void initTheme() {
        int browseThemeResId = MainUIData.instance(this).getColorScheme().browseThemeResId;
        if (browseThemeResId > 0) {
            setTheme(browseThemeResId);
        }
    }
}
