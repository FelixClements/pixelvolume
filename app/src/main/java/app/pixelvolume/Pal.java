package app.pixelvolume;

import android.content.Context;
import android.content.res.Configuration;

/** Material You colour roles from the wallpaper, the same tokens Pixel's System UI uses. */
final class Pal {
    final boolean dark;
    final int surface;
    final int surfaceContainer;
    final int surfaceContainerHigh;
    final int surfaceContainerHighest;
    final int onSurface;
    final int onSurfaceVariant;
    final int primary;
    final int onPrimary;
    final int outline;
    final int scrim;

    Pal(Context c) {
        dark = (c.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
        if (dark) {
            surface = c.getColor(android.R.color.system_surface_dark);
            surfaceContainer = c.getColor(android.R.color.system_surface_container_dark);
            surfaceContainerHigh = c.getColor(android.R.color.system_surface_container_high_dark);
            surfaceContainerHighest = c.getColor(android.R.color.system_surface_container_highest_dark);
            onSurface = c.getColor(android.R.color.system_on_surface_dark);
            onSurfaceVariant = c.getColor(android.R.color.system_on_surface_variant_dark);
            primary = c.getColor(android.R.color.system_primary_dark);
            onPrimary = c.getColor(android.R.color.system_on_primary_dark);
            outline = c.getColor(android.R.color.system_outline_variant_dark);
        } else {
            surface = c.getColor(android.R.color.system_surface_light);
            surfaceContainer = c.getColor(android.R.color.system_surface_container_light);
            surfaceContainerHigh = c.getColor(android.R.color.system_surface_container_high_light);
            surfaceContainerHighest = c.getColor(android.R.color.system_surface_container_highest_light);
            onSurface = c.getColor(android.R.color.system_on_surface_light);
            onSurfaceVariant = c.getColor(android.R.color.system_on_surface_variant_light);
            primary = c.getColor(android.R.color.system_primary_light);
            onPrimary = c.getColor(android.R.color.system_on_primary_light);
            outline = c.getColor(android.R.color.system_outline_variant_light);
        }
        scrim = 0x52000000; // Material dialog scrim, 32% black
    }
}
