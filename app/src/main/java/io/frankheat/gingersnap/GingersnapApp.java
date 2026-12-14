package io.frankheat.gingersnap;

import android.app.Application;
import androidx.appcompat.app.AppCompatDelegate;

public final class GingersnapApp extends Application {
    @Override
    public void onCreate() {
        super.onCreate();
        AppLock.get(this);
        AppCompatDelegate.setDefaultNightMode(new AppSettings(this).themeMode());
    }
}
