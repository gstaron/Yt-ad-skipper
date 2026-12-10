package sk.adskipper;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Bundle;
import android.provider.Settings;
import android.text.TextUtils;
import android.view.View;
import android.widget.Switch;
import android.widget.TextView;

public class MainActivity extends Activity {

    private TextView status;
    private TextView setupSteps;
    private TextView skipCount;
    private Switch switchEnabled;

    private final SharedPreferences.OnSharedPreferenceChangeListener prefsListener =
            (prefs, key) -> refresh();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        status = findViewById(R.id.status);
        setupSteps = findViewById(R.id.setup_steps);
        skipCount = findViewById(R.id.skip_count);
        switchEnabled = findViewById(R.id.switch_enabled);
        Switch switchToast = findViewById(R.id.switch_toast);

        findViewById(R.id.open_accessibility).setOnClickListener(v ->
                startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)));
        findViewById(R.id.open_app_info).setOnClickListener(v ->
                startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.fromParts("package", getPackageName(), null))));
        findViewById(R.id.reset_count).setOnClickListener(v -> Prefs.resetSkipCount(this));

        switchEnabled.setChecked(Prefs.isEnabled(this));
        switchEnabled.setOnCheckedChangeListener((b, checked) -> Prefs.setEnabled(this, checked));
        switchToast.setChecked(Prefs.showToast(this));
        switchToast.setOnCheckedChangeListener((b, checked) -> Prefs.setShowToast(this, checked));
        Switch switchReopen = findViewById(R.id.switch_reopen);
        switchReopen.setChecked(Prefs.reopenOnAd(this));
        switchReopen.setOnCheckedChangeListener((b, checked) -> Prefs.setReopenOnAd(this, checked));
    }

    @Override
    protected void onResume() {
        super.onResume();
        Prefs.get(this).registerOnSharedPreferenceChangeListener(prefsListener);
        refresh();
    }

    @Override
    protected void onPause() {
        Prefs.get(this).unregisterOnSharedPreferenceChangeListener(prefsListener);
        super.onPause();
    }

    private void refresh() {
        boolean serviceOn = isServiceEnabled();
        if (!serviceOn) {
            status.setText(R.string.status_off);
        } else if (!Prefs.isEnabled(this)) {
            status.setText(R.string.status_paused);
        } else {
            status.setText(R.string.status_on);
        }
        setupSteps.setVisibility(serviceOn ? View.GONE : View.VISIBLE);
        skipCount.setText(getString(R.string.skip_count, Prefs.skipCount(this)));
    }

    private boolean isServiceEnabled() {
        String enabled = Settings.Secure.getString(getContentResolver(),
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
        if (TextUtils.isEmpty(enabled)) return false;
        ComponentName me = new ComponentName(this, SkipAdService.class);
        for (String entry : enabled.split(":")) {
            if (me.equals(ComponentName.unflattenFromString(entry))) return true;
        }
        return false;
    }
}
