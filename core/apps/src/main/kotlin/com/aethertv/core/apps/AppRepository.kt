package com.aethertv.core.apps

import android.app.usage.UsageStatsManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.util.Log
import android.util.LruCache
import com.aethertv.core.model.AppEntry
import com.aethertv.core.prefs.ConfigRepository

/**
 * Dynamically discovers installed Android TV & standard apps, maintains a memory-bounded
 * icon/banner LRU cache, provides favourites/recents/hidden filtering, and launches apps reliably.
 */
class AppRepository(
    private val context: Context,
    private val configRepo: ConfigRepository
) {
    private val pm: PackageManager = context.packageManager

    // 10 MB cap for decoded icon/banner bitmaps on 1.8 GB RAM hardware.
    private val iconCache = object : LruCache<String, Drawable>(10 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Drawable): Int {
            val bmp = (value as? BitmapDrawable)?.bitmap ?: return 16 * 1024
            return bmp.allocationByteCount.coerceAtLeast(16 * 1024)
        }
    }

    @Volatile
    private var cachedApps: List<AppEntry> = emptyList()

    fun hasCachedApps(): Boolean = cachedApps.isNotEmpty()

    fun getCachedBannerOrIcon(packageName: String, preferBanner: Boolean = true): Drawable? =
        iconCache.get("${if (preferBanner) "b" else "i"}:$packageName")

    fun getInstalledApps(forceRefresh: Boolean = false): List<AppEntry> {
        if (forceRefresh || cachedApps.isEmpty()) {
            cachedApps = queryAppsInternal()
        }
        return applyPreferences(cachedApps)
    }

    fun getFavouriteApps(): List<AppEntry> {
        val cfg = configRepo.get()
        val all = getInstalledApps().associateBy { it.packageName }
        return cfg.favouritePackages.mapNotNull { pkg ->
            val app = all[pkg] ?: return@mapNotNull null
            if (app.isHidden) null else app
        }
    }

    fun getRecentApps(limit: Int = 6): List<AppEntry> {
        val cfg = configRepo.get()
        val all = getInstalledApps().filterNot { it.isHidden }
        val byPkg = all.associateBy { it.packageName }
        val favSet = cfg.favouritePackages.toSet()

        val usageStats = queryRecentUsagePackages()
        val combinedOrder = (cfg.recentLaunchedPackages + usageStats)
            .distinct()
            .filter { it in byPkg && it !in favSet }

        return combinedOrder.take(limit).mapNotNull { byPkg[it] }
    }

    fun searchApps(query: String, includeHidden: Boolean = false): List<AppEntry> {
        val q = query.trim().lowercase()
        return getInstalledApps()
            .filter { includeHidden || !it.isHidden }
            .filter { q.isEmpty() || it.label.lowercase().contains(q) || it.packageName.lowercase().contains(q) }
    }

    fun launchApp(packageName: String): Boolean {
        return try {
            val intent = pm.getLeanbackLaunchIntentForPackage(packageName)
                ?: pm.getLaunchIntentForPackage(packageName)
                ?: return false
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            configRepo.recordAppLaunch(packageName)
            context.startActivity(intent)
            true
        } catch (t: Throwable) {
            Log.e(TAG, "Failed launching $packageName", t)
            false
        }
    }

    /** Loads a TV banner when available, falling back to the app icon, scaled cleanly. */
    fun loadBannerOrIcon(packageName: String, preferBanner: Boolean = true): Drawable? {
        val key = "${if (preferBanner) "b" else "i"}:$packageName"
        iconCache.get(key)?.let { return it }

        val raw: Drawable? = runCatching {
            val intent = pm.getLeanbackLaunchIntentForPackage(packageName)
                ?: pm.getLaunchIntentForPackage(packageName)
            val resolved = intent?.let { pm.resolveActivity(it, 0) }
            if (preferBanner && resolved != null) {
                resolved.activityInfo.loadBanner(pm)
                    ?: pm.getApplicationBanner(packageName)
                    ?: resolved.loadIcon(pm)
            } else {
                resolved?.loadIcon(pm) ?: pm.getApplicationIcon(packageName)
            }
        }.getOrNull()

        val normalized = raw?.let { downscaleIfOversized(it, maxW = 320, maxH = 180) }
        if (normalized != null) {
            iconCache.put(key, normalized)
        }
        return normalized
    }

    fun trimMemory(level: Int) {
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_MODERATE) {
            iconCache.evictAll()
        } else if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_BACKGROUND) {
            iconCache.trimToSize(iconCache.maxSize() / 2)
        }
    }

    fun registerPackageReceiver(onChanged: () -> Unit): BroadcastReceiver {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                cachedApps = emptyList()
                iconCache.evictAll()
                onChanged()
            }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_CHANGED)
            addAction(Intent.ACTION_PACKAGE_REPLACED)
            addDataScheme("package")
        }
        context.registerReceiver(receiver, filter)
        return receiver
    }

    private fun queryAppsInternal(): List<AppEntry> {
        val seen = LinkedHashMap<String, AppEntry>()

        val leanbackIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER)
        val leanbackList: List<ResolveInfo> = runCatching {
            pm.queryIntentActivities(leanbackIntent, PackageManager.MATCH_ALL)
        }.getOrDefault(emptyList())

        for (ri in leanbackList) {
            val pkg = ri.activityInfo?.packageName ?: continue
            if (pkg == context.packageName) continue
            val label = ri.loadLabel(pm)?.toString()?.trim().takeUnless { it.isNullOrEmpty() } ?: pkg
            seen[pkg] = AppEntry(packageName = pkg, label = label, isLeanback = true)
        }

        val mobileIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val mobileList: List<ResolveInfo> = runCatching {
            pm.queryIntentActivities(mobileIntent, PackageManager.MATCH_ALL)
        }.getOrDefault(emptyList())

        for (ri in mobileList) {
            val pkg = ri.activityInfo?.packageName ?: continue
            if (pkg == context.packageName || pkg in seen) continue
            val label = ri.loadLabel(pm)?.toString()?.trim().takeUnless { it.isNullOrEmpty() } ?: pkg
            seen[pkg] = AppEntry(packageName = pkg, label = label, isLeanback = false)
        }

        return seen.values.sortedBy { it.label.lowercase() }
    }

    private fun applyPreferences(raw: List<AppEntry>): List<AppEntry> {
        val cfg = configRepo.get()
        val favMap = cfg.favouritePackages.withIndex().associate { (i, pkg) -> pkg to i }
        val orderMap = cfg.customAppOrder.withIndex().associate { (i, pkg) -> pkg to i }
        val hidden = cfg.hiddenPackages
        return raw.map { entry ->
            entry.copy(
                isFavourite = entry.packageName in favMap,
                isHidden = entry.packageName in hidden,
                customOrder = orderMap[entry.packageName] ?: favMap[entry.packageName] ?: Int.MAX_VALUE
            )
        }.sortedWith(compareBy<AppEntry> { it.customOrder }.thenBy { it.label.lowercase() })
    }

    private fun queryRecentUsagePackages(): List<String> {
        return runCatching {
            val usm = context.getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager
                ?: return emptyList()
            val now = System.currentTimeMillis()
            val stats = usm.queryUsageStats(UsageStatsManager.INTERVAL_DAILY, now - 48L * 3600_000L, now)
            stats.orEmpty()
                .filter { it.lastTimeUsed > 0L && it.packageName != context.packageName }
                .sortedByDescending { it.lastTimeUsed }
                .map { it.packageName }
                .distinct()
        }.getOrDefault(emptyList())
    }

    private fun downscaleIfOversized(drawable: Drawable, maxW: Int, maxH: Int): Drawable {
        if (drawable is BitmapDrawable && drawable.bitmap != null) {
            val bmp = drawable.bitmap
            if (bmp.width <= maxW && bmp.height <= maxH) return drawable
        }
        val w = drawable.intrinsicWidth.takeIf { it > 0 } ?: 128
        val h = drawable.intrinsicHeight.takeIf { it > 0 } ?: 128
        val scale = minOf(1f, maxW.toFloat() / w, maxH.toFloat() / h)
        val outW = (w * scale).toInt().coerceAtLeast(1)
        val outH = (h * scale).toInt().coerceAtLeast(1)
        val bmp = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        drawable.setBounds(0, 0, outW, outH)
        drawable.draw(canvas)
        return BitmapDrawable(context.resources, bmp)
    }

    companion object {
        private const val TAG = "AppRepository"
    }
}
