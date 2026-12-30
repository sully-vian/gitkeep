package com.sully_vian.gitkeep;

import org.jspecify.annotations.Nullable;

import android.content.Context;
import android.os.Bundle;
import android.text.InputType;
import androidx.appcompat.app.ActionBar;
import androidx.appcompat.app.AppCompatActivity;
import androidx.preference.EditTextPreference;
import androidx.preference.PreferenceDataStore;
import androidx.preference.PreferenceFragmentCompat;

/** The settings: the remote repository and its credentials. */
public class SettingsActivity extends AppCompatActivity {

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        ActionBar bar = getSupportActionBar();
        if (bar != null) {
            bar.setDisplayHomeAsUpEnabled(true);
        }
        if (savedInstanceState == null) {
            getSupportFragmentManager().beginTransaction()
                    .replace(android.R.id.content, new SettingsFragment())
                    .commit();
        }
    }

    @Override
    public boolean onSupportNavigateUp() {
        finish();
        return true;
    }

    public static class SettingsFragment extends PreferenceFragmentCompat {

        @Override
        public void onCreatePreferences(@Nullable Bundle savedInstanceState, @Nullable String rootKey) {
            setPreferencesFromResource(R.xml.settings, rootKey);
            Context app = requireContext().getApplicationContext();

            EditTextPreference url = findPreference(Settings.URL);
            if (url != null) {
                url.setOnBindEditTextListener(field -> field.setInputType(
                        InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI));
            }

            EditTextPreference token = findPreference(Settings.TOKEN);
            if (token != null) {
                // never in the default preferences: in the Keystore-encrypted store
                token.setPreferenceDataStore(new PreferenceDataStore() {
                    @Override
                    public void putString(String key, @Nullable String value) {
                        TokenStore.set(app, value == null ? "" : value.trim());
                    }

                    @Override
                    public @Nullable String getString(String key, @Nullable String defaultValue) {
                        String saved = TokenStore.get(app);
                        return saved == null ? defaultValue : saved;
                    }
                });
                token.setOnBindEditTextListener(field -> field.setInputType(
                        InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD));
                // whether one is saved, never the token itself
                token.setSummaryProvider(preference -> getString(
                        TokenStore.get(app) == null ? R.string.token_not_set : R.string.token_set));
            }
        }
    }
}
