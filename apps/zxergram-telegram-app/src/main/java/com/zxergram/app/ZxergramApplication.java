package com.zxergram.app;

import android.app.Application;
import android.os.Handler;
import android.os.Looper;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;

/**
 * Minimal context bootstrap for the Telegram UI widgets reused by ZXERGRAM.
 *
 * Deliberately skips Telegram's full application bootstrap, which would
 * initialize Telegram account/session and MTProto services.
 */
public final class ZxergramApplication extends Application {
    @Override
    public void onCreate() {
        super.onCreate();
        ApplicationLoader.applicationContext = getApplicationContext();
        ApplicationLoader.applicationHandler = new Handler(Looper.getMainLooper());
        AndroidUtilities.density = getResources().getDisplayMetrics().density;
    }
}
