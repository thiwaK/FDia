package lk.thiwak.fdia;

import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PermissionInfo;
import android.os.Build;
import android.os.Bundle;
import android.util.Log;

import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.net.HttpURLConnection;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XC_MethodReplacement;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

public class Utilities {
    private static final String TAG = "FDia:Utilities";

    /**
     * Replace all overloads of methodName in the target class with an empty implementation.
     * Silently skips if the class or method does not exist in this app version.
     */
    public void makeFunctionEmpty(ClassLoader classLoader, String className, String methodName) {
        try {
            Class<?> cls = XposedHelpers.findClassIfExists(className, classLoader);
            if (cls == null) {
                Log.d(TAG, "makeFunctionEmpty: class not found (skipping): " + className);
                return;
            }
            for (final Method targetMethod : cls.getDeclaredMethods()) {
                if (!targetMethod.getName().equals(methodName)) continue;
                if (Modifier.isNative(targetMethod.getModifiers())) {
                    Log.w(TAG, "Skipping native method: " + targetMethod);
                    continue;
                }
                try {
                    XposedBridge.hookMethod(targetMethod, new XC_MethodReplacement() {
                        @Override
                        protected Object replaceHookedMethod(MethodHookParam param) {
                            Class<?> ret = targetMethod.getReturnType();
                            if (ret == void.class) return null;
                            if (ret == boolean.class) return false;
                            if (ret == byte.class) return (byte) 0;
                            if (ret == char.class) return (char) 0;
                            if (ret == short.class) return (short) 0;
                            if (ret == int.class) return 0;
                            if (ret == long.class) return 0L;
                            if (ret == float.class) return 0f;
                            if (ret == double.class) return 0d;
                            return null;
                        }
                    });
                    Log.d(TAG, "Replaced method: " + targetMethod);
                } catch (Throwable t) {
                    Log.e(TAG, "Failed to replace method " + targetMethod, t);
                }
            }
        } catch (Throwable t) {
            Log.e(TAG, "makeFunctionEmpty: failed for " + className + "#" + methodName, t);
        }
    }

    /**
     * Hook all methods named methodName in className to always return the given boolean value.
     * Silently skips if the class or method does not exist in this app version.
     */
    public void hookBooleanReturn(ClassLoader classLoader, String className, String methodName, final boolean returnValue) {
        try {
            Class<?> cls = XposedHelpers.findClassIfExists(className, classLoader);
            if (cls == null) {
                Log.d(TAG, "hookBooleanReturn: class not found (skipping): " + className);
                return;
            }
            for (final Method m : cls.getDeclaredMethods()) {
                if (!m.getName().equals(methodName)) continue;
                hookSingleBooleanMethod(m, returnValue);
            }
        } catch (Throwable t) {
            Log.e(TAG, "hookBooleanReturn: failed for " + className + "#" + methodName, t);
        }
    }

    public boolean hookSingleBooleanMethod(final Method m, final boolean returnValue) {
        Class<?> ret = m.getReturnType();
        if (!(ret == boolean.class || ret == Boolean.class)) {
            Log.w(TAG, "Skipping " + m + " because return type is not boolean");
            return false;
        }
        if (Modifier.isNative(m.getModifiers())) {
            Log.w(TAG, "Skipping native method: " + m);
            return false;
        }
        try {
            m.setAccessible(true);
            XposedBridge.hookMethod(m, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    Log.d(TAG, "Bypassed " + m.getDeclaringClass().getSimpleName() + "#" + m.getName() + " -> " + returnValue);
                    param.setResult(returnValue);
                }
            });
            Log.d(TAG, "Hooked boolean method: " + m.getDeclaringClass().getSimpleName() + "#" + m.getName() + " -> " + returnValue);
            return true;
        } catch (Throwable t) {
            Log.e(TAG, "Failed to hook method: " + m, t);
            return false;
        }
    }

    /**
     * Check whether a declared method overrides a method in any superclass.
     */
    public static boolean isInheritedMethod(Class<?> cls, Method m) {
        Class<?> superCls = cls.getSuperclass();
        while (superCls != null) {
            try {
                superCls.getDeclaredMethod(m.getName(), m.getParameterTypes());
                return true;
            } catch (NoSuchMethodException ignored) {
            }
            superCls = superCls.getSuperclass();
        }
        return false;
    }

    /**
     * Override ApplicationInfo.metaData keys for targetPackage via ApplicationPackageManager.
     */
    public static void hookManifest(final String targetPackage, final Map<String, String> metaDataOverrides) {
        Class<?> apmClass = XposedHelpers.findClassIfExists("android.app.ApplicationPackageManager", null);
        if (apmClass == null) return;

        XC_MethodHook hook = new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                Object result = param.getResult();
                if (!(result instanceof ApplicationInfo)) return;
                ApplicationInfo appInfo = (ApplicationInfo) result;
                if (appInfo.packageName == null || !targetPackage.equals(appInfo.packageName)) return;
                if (appInfo.metaData == null) {
                    appInfo.metaData = new Bundle();
                }
                for (Map.Entry<String, String> entry : metaDataOverrides.entrySet()) {
                    appInfo.metaData.putString(entry.getKey(), entry.getValue());
                }
            }
        };

        hookIfExists(apmClass, "getApplicationInfo", new Class<?>[]{String.class, int.class}, hook);
        hookIfExists(apmClass, "getApplicationInfoAsUser", new Class<?>[]{String.class, int.class, int.class}, hook);
        if (Build.VERSION.SDK_INT >= 33) {
            Class<?> flagsClass = XposedHelpers.findClassIfExists("android.content.pm.PackageManager$ApplicationInfoFlags", null);
            if (flagsClass != null) {
                hookIfExists(apmClass, "getApplicationInfo", new Class<?>[]{String.class, flagsClass}, hook);
                hookIfExists(apmClass, "getApplicationInfoAsUser", new Class<?>[]{String.class, flagsClass, int.class}, hook);
            }
        }
    }

    /**
     * Filter unwanted permissions out of PackageInfo for targetPackage.
     */
    public static void removePermissions(final String targetPackage, final String[] permissionsToRemove) {
        Class<?> apmClass = XposedHelpers.findClassIfExists("android.app.ApplicationPackageManager", null);
        if (apmClass == null) return;

        final Set<String> removeSet = new HashSet<>(Arrays.asList(permissionsToRemove));
        XC_MethodHook pkgInfoHook = new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                Object result = param.getResult();
                if (result instanceof PackageInfo) {
                    filterPackageInfo((PackageInfo) result, targetPackage, removeSet);
                }
            }
        };

        XC_MethodHook installedPkgsHook = new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                Object result = param.getResult();
                if (result instanceof List) {
                    for (Object item : (List<?>) result) {
                        if (item instanceof PackageInfo) {
                            filterPackageInfo((PackageInfo) item, targetPackage, removeSet);
                        }
                    }
                }
            }
        };

        hookIfExists(apmClass, "getPackageInfo", new Class<?>[]{String.class, int.class}, pkgInfoHook);
        hookIfExists(apmClass, "getPackageInfoAsUser", new Class<?>[]{String.class, int.class, int.class}, pkgInfoHook);
        hookIfExists(apmClass, "getInstalledPackages", new Class<?>[]{int.class}, installedPkgsHook);
        if (Build.VERSION.SDK_INT >= 33) {
            Class<?> flagsClass = XposedHelpers.findClassIfExists("android.content.pm.PackageManager$PackageInfoFlags", null);
            if (flagsClass != null) {
                hookIfExists(apmClass, "getPackageInfo", new Class<?>[]{String.class, flagsClass}, pkgInfoHook);
                hookIfExists(apmClass, "getPackageInfoAsUser", new Class<?>[]{String.class, flagsClass, int.class}, pkgInfoHook);
                hookIfExists(apmClass, "getInstalledPackages", new Class<?>[]{flagsClass}, installedPkgsHook);
            }
        }
    }

    private static void hookIfExists(Class<?> cls, String methodName, Class<?>[] paramTypes, XC_MethodHook callback) {
        try {
            Method m = XposedHelpers.findMethodExactIfExists(cls, methodName, (Object[]) paramTypes);
            if (m != null) {
                XposedBridge.hookMethod(m, callback);
            }
        } catch (Throwable t) {
            Log.w(TAG, "Failed to hook " + cls.getName() + "#" + methodName + ": " + t);
        }
    }

    private static void filterPackageInfo(PackageInfo pkgInfo, String targetPackage, Set<String> removeSet) {
        if (pkgInfo == null || pkgInfo.packageName == null || !targetPackage.equals(pkgInfo.packageName)) {
            return;
        }
        if (pkgInfo.requestedPermissions != null && pkgInfo.requestedPermissions.length > 0) {
            List<String> keptPerms = new ArrayList<>();
            List<Integer> keptFlags = new ArrayList<>();
            int[] oldFlags = pkgInfo.requestedPermissionsFlags;
            for (int i = 0; i < pkgInfo.requestedPermissions.length; i++) {
                String perm = pkgInfo.requestedPermissions[i];
                if (!removeSet.contains(perm)) {
                    keptPerms.add(perm);
                    if (oldFlags != null && i < oldFlags.length) {
                        keptFlags.add(oldFlags[i]);
                    }
                }
            }
            pkgInfo.requestedPermissions = keptPerms.toArray(new String[0]);
            if (oldFlags != null) {
                int[] newFlags = new int[keptFlags.size()];
                for (int i = 0; i < keptFlags.size(); i++) {
                    newFlags[i] = keptFlags.get(i);
                }
                pkgInfo.requestedPermissionsFlags = newFlags;
            }
        }
        if (pkgInfo.permissions != null && pkgInfo.permissions.length > 0) {
            List<PermissionInfo> kept = new ArrayList<>();
            for (PermissionInfo pi : pkgInfo.permissions) {
                if (pi != null && !removeSet.contains(pi.name)) {
                    kept.add(pi);
                }
            }
            pkgInfo.permissions = kept.toArray(new PermissionInfo[0]);
        }
    }

    public void logNetworkCommunication(ClassLoader classLoader) {
        XposedHelpers.findAndHookMethod(
                "java.net.Socket", classLoader,
                "getOutputStream", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        OutputStream out = (OutputStream) param.getResult();
                        OutputStream proxy = new FilterOutputStream(out) {
                            @Override
                            public void write(byte[] b, int off, int len) throws IOException {
                                XposedBridge.log("Socket OUT: " + new String(b, off, len));
                                super.write(b, off, len);
                            }
                        };
                        param.setResult(proxy);
                    }
                });

        XposedHelpers.findAndHookMethod(
                "java.net.HttpURLConnection", classLoader,
                "getInputStream", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                        HttpURLConnection conn = (HttpURLConnection) param.thisObject;
                        String url = conn.getURL().toString();
                        int code = conn.getResponseCode();
                        XposedBridge.log("HttpURLConnection: " + url + " => " + code);
                    }
                });

        XposedHelpers.findAndHookMethod(
                "okhttp3.RealCall", classLoader,
                "execute", new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        Object request = XposedHelpers.getObjectField(param.thisObject, "originalRequest");
                        Object url = XposedHelpers.callMethod(request, "url");
                        Object method = XposedHelpers.callMethod(request, "method");
                        XposedBridge.log("OKHTTP REQUEST: " + method + " " + url);
                    }
                });
    }
}
