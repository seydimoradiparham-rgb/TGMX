package com.zxergram.app;

import android.app.Application;

/** Keeps Telegram's account-owning ApplicationLoader out of ZXERGRAM startup. */
public final class ZxergramApplication extends Application {
    @Override
    public void onCreate() {
        super.onCreate();
    }
}
