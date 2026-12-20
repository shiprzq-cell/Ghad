package com.ghad.app;

import android.app.admin.DeviceAdminReceiver;

/**
 * Device admin exists only to prevent accidental removal of the app while
 * protection is enabled. No device policies are declared or enforced.
 */
public final class GhadAdminReceiver extends DeviceAdminReceiver {
}
