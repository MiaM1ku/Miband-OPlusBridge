// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge;

import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Binder;
import android.os.Process;
import android.os.SystemClock;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.function.IntFunction;
import java.util.function.LongSupplier;

/** The host is identified by package name. A system update rotates the signing cert, so a pinned cert would drop the hooks. */
public final class HostIdentity {
    public static final String MI_PACKAGE = "com.mi.health";
    public static final String HEALTH_PACKAGE = "com.heytap.health";
    public static final String DEVICES_PACKAGE = "com.heytap.mydevices";

    static final long UID_CACHE_TTL_MS = 60_000L;
    static final int UID_CACHE_MAX_ENTRIES = 64;
    private static final String[] EMPTY_PACKAGES = new String[0];

    private record CachedPackages(String[] packages, long cachedAtMs) {}

    private static final Object CACHE_LOCK = new Object();
    private static final WeakHashMap<Object, LinkedHashMap<Integer, CachedPackages>> UID_CACHE =
            new WeakHashMap<>();
    private static volatile LongSupplier clockMs = HostIdentity::defaultNowMs;

    private HostIdentity() {}

    public static boolean isSelf() {
        return Binder.getCallingUid() == Process.myUid();
    }

    public static void requireMiCaller(Context context) {
        requireCaller(context, MI_PACKAGE);
    }

    public static void requireCaller(Context context, String packageName) {
        if (!uidHas(context, Binder.getCallingUid(), packageName)) {
            throw new SecurityException("CALLER_NOT_AUTHORIZED");
        }
    }

    /** This UID owns {@code packageName}. A shared UID can list more than one package. */
    public static boolean uidHas(Context context, int uid, String packageName) {
        if (context == null || packageName == null) return false;
        if (isMyUid(uid) && packageName.equals(context.getPackageName())) return true;
        PackageManager pm = context.getPackageManager();
        if (pm == null) return false;
        return uidHasCached(pm, uid, packageName, pm::getPackagesForUid);
    }

    static boolean uidHasCached(Object scope, int uid, String packageName, IntFunction<String[]> loader) {
        if (scope == null || packageName == null || loader == null) return false;
        String[] packages = packagesForUid(scope, uid, loader);
        for (String name : packages) if (packageName.equals(name)) return true;
        return false;
    }

    private static String[] packagesForUid(Object scope, int uid, IntFunction<String[]> loader) {
        long now = clockMs.getAsLong();
        synchronized (CACHE_LOCK) {
            LinkedHashMap<Integer, CachedPackages> map = UID_CACHE.get(scope);
            if (map != null) {
                CachedPackages cached = map.get(uid);
                if (cached != null) {
                    long age = now - cached.cachedAtMs;
                    if (age >= 0 && age < UID_CACHE_TTL_MS) {
                        return cached.packages;
                    }
                    map.remove(uid);
                }
            }
        }
        String[] resolved = loader.apply(uid);
        String[] stored = resolved == null ? EMPTY_PACKAGES : resolved.clone();
        long cachedAt = clockMs.getAsLong();
        synchronized (CACHE_LOCK) {
            LinkedHashMap<Integer, CachedPackages> map = UID_CACHE.computeIfAbsent(scope, ignored ->
                    new LinkedHashMap<>(16, 0.75f, true) {
                        @Override protected boolean removeEldestEntry(Map.Entry<Integer, CachedPackages> eldest) {
                            return size() > UID_CACHE_MAX_ENTRIES;
                        }
                    });
            map.put(uid, new CachedPackages(stored, cachedAt));
        }
        return stored;
    }

    private static boolean isMyUid(int uid) {
        try {
            return uid == Process.myUid();
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    private static long defaultNowMs() {
        try {
            return SystemClock.elapsedRealtime();
        } catch (RuntimeException unavailable) {
            return System.nanoTime() / 1_000_000L;
        }
    }

    static void setClockForTest(LongSupplier clock) {
        clockMs = clock == null ? HostIdentity::defaultNowMs : clock;
    }

    static void clearCacheForTest() {
        synchronized (CACHE_LOCK) {
            UID_CACHE.clear();
        }
        clockMs = HostIdentity::defaultNowMs;
    }

    public static boolean installed(Context context, String packageName) {
        try {
            context.getPackageManager().getPackageInfo(packageName, 0);
            return true;
        } catch (PackageManager.NameNotFoundException missing) {
            return false;
        }
    }
}
