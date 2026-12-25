// SPDX-License-Identifier: AGPL-3.0-or-later
package io.github.miam1ku.mibandoplusbridge.hook;

import io.github.miam1ku.mibandoplusbridge.hook.xposed.HookRuntime;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.os.Handler;
import android.os.Looper;
import io.github.miam1ku.mibandoplusbridge.hook.xposed.XC_MethodHook;
import io.github.miam1ku.mibandoplusbridge.hook.xposed.XposedBridge;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.WeakHashMap;

/** Asks home cards already on screen to read again. The card text stays whatever the host draws. */
public final class OHealthHomeMetricHook {
    private static final String HOST = "com.heytap.health";
    private static final String BASE = "com.heytap.health.main.card.common.HealthBaseCard";
    private static final String CARD_PREFIX = "com.heytap.health.main.card.";
    private static final WeakHashMap<Object, Boolean> CARDS = new WeakHashMap<>();
    private static volatile HostNames renamedNames;
    private static boolean installed;
    private static Handler main;
    private static boolean reloadPosted;
    private static final XC_MethodHook BIND = new XC_MethodHook() {
        @Override protected void afterHookedMethod(MethodHookParam param) {
            Object card = param.thisObject;
            if (card == null) return;
            try {
                synchronized (OHealthHomeMetricHook.class) {
                    CARDS.put(card, Boolean.TRUE);
                }
            } catch (Throwable failure) {
                HookRuntime.log("OHEALTH_HOME_RELOAD_HOOK_FAIL");
            }
        }
    };

    private OHealthHomeMetricHook() {}

    static boolean shouldInstall(String packageName, String processName) {
        return HOST.equals(packageName) && HOST.equals(processName);
    }

    public static synchronized void install(Context supplied, ClassLoader loader) {
        if (installed || supplied == null
                || !shouldInstall(supplied.getPackageName(), android.app.Application.getProcessName())) return;
        Class<?> base;
        boolean renamed = false;
        try {
            base = Class.forName(BASE, false, loader);
        } catch (Throwable missing) {
            try {
                base = Class.forName(HostNames.of(loader).cardBase, false, loader);
                renamed = true;
            } catch (Throwable failure) {
                HookRuntime.log("OHEALTH_HOME_RELOAD_HOOK_FAIL");
                return;
            }
        }
        HostNames names = renamed ? HostNames.of(loader) : null;
        renamedNames = names;
        hookBind(base, names);
        ApplicationInfo info = supplied.getApplicationInfo();
        List<String> apks = new ArrayList<>();
        if (info.sourceDir != null) apks.add(info.sourceDir);
        if (info.splitSourceDirs != null) {
            for (String split : info.splitSourceDirs) apks.add(split);
        }
        Set<String> seen = new HashSet<>();
        for (String apk : apks) {
            try {
                for (String name : DexAnchors.classNames(apk)) {
                    if (!name.startsWith(CARD_PREFIX) || name.indexOf('$') >= 0 || !seen.add(name)) continue;
                    Class<?> type;
                    try {
                        type = Class.forName(name, false, loader);
                    } catch (ClassNotFoundException | NoClassDefFoundError ignored) {
                        continue;
                    }
                    if (type != base && base.isAssignableFrom(type)
                            && !Modifier.isAbstract(type.getModifiers())) {
                        hookBind(type, names);
                    }
                }
            } catch (Throwable failure) {
                HookRuntime.log("OHEALTH_HOME_RELOAD_HOOK_FAIL");
            }
        }
        installed = true;
    }

    /** One main-thread pass. A second call while that pass is queued waits for the same pass. */
    public static void requestReload() {
        synchronized (OHealthHomeMetricHook.class) {
            if (reloadPosted) return;
            if (main == null) main = HookRuntime.main();
            reloadPosted = true;
            main.post(OHealthHomeMetricHook::reload);
        }
    }

    private static void reload() {
        List<Object> cards;
        synchronized (OHealthHomeMetricHook.class) {
            reloadPosted = false;
            cards = new ArrayList<>(CARDS.keySet());
        }
        HostNames names = renamedNames;
        String primary = names != null ? names.cardRefresh : "refresh";
        String secondary = names != null ? names.cardRefreshView : "refreshViewIfNeed";
        for (Object card : cards) {
            if (card == null) continue;
            Class<?> type = card.getClass();
            try {
                Method refresh = declaredVoid(type, primary);
                if (refresh == null) refresh = declaredVoid(type, secondary);
                if (refresh == null) {
                    if (declares(type, primary) || declares(type, secondary)) {
                        HookRuntime.log("OHEALTH_HOME_RELOAD_SKIP " + type.getName());
                    }
                    continue;
                }
                refresh.invoke(card);
            } catch (Throwable failure) {
                HookRuntime.log("OHEALTH_HOME_RELOAD_FAIL " + type.getName());
            }
        }
    }

    private static void hookBind(Class<?> type, HostNames names) {
        String bindName = names != null ? names.cardBind : "onCommonBindViewHolder";
        for (Method method : type.getDeclaredMethods()) {
            if (!method.getName().equals(bindName)) continue;
            if (names != null) {
                Class<?>[] params = method.getParameterTypes();
                if (params.length != 3 || params[1] != int.class
                        || !Context.class.isAssignableFrom(params[2])) continue;
            }
            try {
                XposedBridge.hookMethod(method, BIND);
            } catch (Throwable failure) {
                HookRuntime.log("OHEALTH_HOME_RELOAD_HOOK_FAIL");
            }
            return;
        }
    }

    /** No-arg void declared on this class, not an inherited or abstract method. */
    private static Method declaredVoid(Class<?> type, String name) {
        Method synthetic = null;
        for (Method method : type.getDeclaredMethods()) {
            if (!method.getName().equals(name) || method.getParameterCount() != 0
                    || method.getReturnType() != void.class
                    || Modifier.isAbstract(method.getModifiers())) continue;
            if (method.isSynthetic()) {
                synthetic = method;
                continue;
            }
            method.setAccessible(true);
            return method;
        }
        if (synthetic == null) return null;
        synthetic.setAccessible(true);
        return synthetic;
    }

    private static boolean declares(Class<?> type, String name) {
        for (Method method : type.getDeclaredMethods()) {
            if (method.getName().equals(name)) return true;
        }
        return false;
    }
}
