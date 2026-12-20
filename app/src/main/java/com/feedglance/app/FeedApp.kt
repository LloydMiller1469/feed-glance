package com.feedglance.app

import android.app.Application
import androidx.appcompat.app.AppCompatDelegate
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.disk.DiskCache
import coil.memory.MemoryCache
import com.google.android.material.color.DynamicColors
import com.google.android.material.color.DynamicColorsOptions

class FeedApp : Application(), ImageLoaderFactory {
    override fun onCreate() {
        super.onCreate()
        applyTheme(Prefs(this).appTheme)
        // Feed Glance teal by default; on Android 12+ you can choose the wallpaper's colours instead.
        DynamicColors.applyToActivitiesIfAvailable(this,
            DynamicColorsOptions.Builder().setPrecondition { _, _ -> Prefs(this).wallpaperColours }.build())
        Refresher.schedule(this)
        Notify.channels(this)
        Notify.scheduleDigest(this)
        Offline.schedule(this)
    }

    /** Pictures in lists and the viewer: kept in memory and in a 150 MB cache for reading offline. */
    override fun newImageLoader(): ImageLoader = ImageLoader.Builder(this)
        .memoryCache { MemoryCache.Builder(this).maxSizePercent(0.2).build() }
        .diskCache { DiskCache.Builder().directory(cacheDir.resolve("pictures")).maxSizeBytes(150L * 1024 * 1024).build() }
        .crossfade(true)
        .respectCacheHeaders(false)
        .okHttpClient { okhttp3.OkHttpClient.Builder().addInterceptor(Demo.interceptor(this)).build() }
        .build()

    companion object {
        /** Light, dark or the phone's own setting, for the whole app. */
        fun applyTheme(theme: String) = AppCompatDelegate.setDefaultNightMode(when (theme) {
            "light" -> AppCompatDelegate.MODE_NIGHT_NO
            "dark" -> AppCompatDelegate.MODE_NIGHT_YES
            else -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
        })
    }
}
