package lk.thiwak.fdia;

import android.content.ContentResolver;
import android.content.Context;
import android.os.Bundle;
import android.os.Debug;
import android.provider.Settings;
import android.util.Log;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XC_MethodReplacement;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

public class MyDialog {

    private static final String TARGET_PKG = "net.omobio.dialogsc";
    private static final String MAIN_ACTIVITY_CLASS_PATH = TARGET_PKG + ".MainActivity";
    private static final String SEC_MGR_CLASS_PATH = TARGET_PKG + ".security.SecurityManager";
    private static final String SEC_VAL_CLASS_PATH = TARGET_PKG + ".security.SecurityValidator";
    private static final String NATIVE_UTILS_CLASS_PATH = TARGET_PKG + ".utils.NativeUtilsModule";
    private static final String ROOT_INFO_CLASS_PATH = TARGET_PKG + ".support.lib.RootInfoCallable";
    private static final String INTEGRITY_FACTORY_CLASS_PATH = "com.google.android.play.core.integrity.IntegrityManagerFactory";
    private static final String ROOTBEER_NATIVE_CLASS_PATH = "com.scottyab.rootbeer.RootBeerNative";
    private static final String TAG = "FDia:MyDialog";

    private static final Set<String> HIDDEN_SETTINGS_KEYS = new HashSet<>(Arrays.asList(
            "adb_enabled",
            "adb_wifi_enabled",
            "development_settings_enabled"
    ));

    private static final String[] PERMISSIONS_TO_REMOVE = {
            "android.permission.ACCESS_FINE_LOCATION",
            "android.permission.READ_CONTACTS",
            "android.permission.RECEIVE_BOOT_COMPLETED",
            "android.permission.ACCESS_COARSE_LOCATION",
            "android.permission.PROCESS_OUTGOING_CALLS",
            "android.permission.READ_PRIVILEGED_PHONE_STATE",
            "android.permission.READ_PHONE_NUMBERS",
            "android.permission.DOWNLOAD_WITHOUT_NOTIFICATION",
            "android.permission.ACCESS_ADSERVICES_AD_ID"
    };

    private static final ThreadLocal<Integer> MAIN_ACTIVITY_LIFECYCLE_DEPTH = new ThreadLocal<Integer>() {
        @Override
        protected Integer initialValue() {
            return 0;
        }
    };

    public static void patchZygote() {
        Map<String, String> metaOverrides = new LinkedHashMap<>();
        metaOverrides.put("com.facebook.sdk.ApplicationId", "000000000000000");
        metaOverrides.put("com.facebook.sdk.ClientToken", "00000000000000000000000000000000");
        metaOverrides.put("com.appsflyer.devKey", "null");
        Utilities.hookManifest(TARGET_PKG, metaOverrides);
        try {
            Utilities.removePermissions(TARGET_PKG, PERMISSIONS_TO_REMOVE);
        } catch (Throwable t) {
            Log.w(TAG, "patchZygote removePermissions failed: " + t);
        }
    }

    public void patch(final XC_LoadPackage.LoadPackageParam lpparam) {
        if (!TARGET_PKG.equals(lpparam.packageName)) return;
        Log.d(TAG, "Loaded app: " + lpparam.packageName);
        XposedBridge.log(TAG + ": Patching " + lpparam.packageName);

        Utilities utilities = new Utilities();
        ClassLoader cl = lpparam.classLoader;

        // 1. Block security & Play Integrity check threads spawned directly by MainActivity
        patchMainActivityThreads(cl);

        // 2. Patch MainActivity boolean security check methods (both 18.7+ and legacy 18.3)
        patchMainActivityMethods(cl, utilities);

        // 3. Defense-in-depth: skip Play Integrity startup verification initiated with MainActivity
        patchStartupPlayIntegrity(cl);

        // 4. Patch React Native NativeUtilsModule root & installer checks
        patchNativeUtilsModule(cl);

        // 5. Patch SecurityManager checks
        patchSecurityManager(cl, utilities);

        // 6. Patch RootBeer native check (best-effort)
        patchRootBeerNative(cl);

        // 7. Hide developer options, ADB, and debugger state inside MyDialog process
        patchDeveloperAndDebugChecks();

        // 8. Legacy classes from earlier MyDialog versions (silently skipped if absent)
        utilities.hookBooleanReturn(cl, SEC_VAL_CLASS_PATH, "isSecure", true);
        utilities.hookBooleanReturn(cl, ROOT_INFO_CLASS_PATH, "a", false);
    }

    private void patchMainActivityThreads(ClassLoader cl) {
        Class<?> mainActCls = XposedHelpers.findClassIfExists(MAIN_ACTIVITY_CLASS_PATH, cl);
        if (mainActCls == null) {
            Log.e(TAG, "MainActivity class not found");
            return;
        }

        XC_MethodHook lifecycleDepthHook = new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                MAIN_ACTIVITY_LIFECYCLE_DEPTH.set(MAIN_ACTIVITY_LIFECYCLE_DEPTH.get() + 1);
            }

            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                int depth = MAIN_ACTIVITY_LIFECYCLE_DEPTH.get() - 1;
                MAIN_ACTIVITY_LIFECYCLE_DEPTH.set(Math.max(0, depth));
            }
        };

        try {
            XposedHelpers.findAndHookMethod(mainActCls, "onCreate", Bundle.class, lifecycleDepthHook);
            XposedHelpers.findAndHookMethod(mainActCls, "onResume", lifecycleDepthHook);
            Log.d(TAG, "Hooked MainActivity lifecycle for thread guard");
        } catch (Throwable t) {
            Log.e(TAG, "Failed to hook MainActivity lifecycle", t);
            return;
        }

        try {
            XposedHelpers.findAndHookMethod(Thread.class, "start", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (MAIN_ACTIVITY_LIFECYCLE_DEPTH.get() <= 0) return;

                    StackTraceElement[] stack = Thread.currentThread().getStackTrace();
                    for (int i = 0; i < stack.length - 1; i++) {
                        if ("start".equals(stack[i].getMethodName())) {
                            StackTraceElement caller = stack[i + 1];
                            if (MAIN_ACTIVITY_CLASS_PATH.equals(caller.getClassName())) {
                                String threadName = param.thisObject != null
                                        ? param.thisObject.getClass().getName()
                                        : "unknown";
                                Log.d(TAG, "Blocked security/integrity thread " + threadName
                                        + " started by " + caller.getClassName() + "#" + caller.getMethodName());
                                param.setResult(null);
                            }
                            return;
                        }
                    }
                }
            });
            Log.d(TAG, "Hooked Thread.start() for MainActivity security threads");
        } catch (Throwable t) {
            Log.e(TAG, "Failed to hook Thread.start()", t);
        }
    }

    private void patchMainActivityMethods(ClassLoader cl, Utilities utilities) {
        Class<?> mainActCls = XposedHelpers.findClassIfExists(MAIN_ACTIVITY_CLASS_PATH, cl);
        if (mainActCls == null) return;

        // Legacy 18.3.0 void root checker runners
        utilities.makeFunctionEmpty(cl, MAIN_ACTIVITY_CLASS_PATH, "N1");
        utilities.makeFunctionEmpty(cl, MAIN_ACTIVITY_CLASS_PATH, "O1");

        // Legacy 18.3.0 GPlay integrity boolean method (returns true = pass)
        utilities.hookBooleanReturn(cl, MAIN_ACTIVITY_CLASS_PATH, "P1", true);

        // Version-resilient: hook all declared non-inherited boolean security check methods
        // (e.g., 18.7.0 l/m/n/o/p/q/r/s for Frida, Magisk, root pkgs, emulator, su, TaintDroid)
        for (Method m : mainActCls.getDeclaredMethods()) {
            if (m.isSynthetic() || m.isBridge() || Modifier.isNative(m.getModifiers())) continue;
            if ("P1".equals(m.getName())) continue;

            Class<?> ret = m.getReturnType();
            if (!(ret == boolean.class || ret == Boolean.class)) continue;
            if (Utilities.isInheritedMethod(mainActCls, m)) continue;

            Class<?>[] params = m.getParameterTypes();
            boolean matchingSignature = params.length == 0
                    || (params.length == 1 && (params[0] == mainActCls || Context.class.isAssignableFrom(params[0])));
            if (matchingSignature) {
                utilities.hookSingleBooleanMethod(m, false);
            }
        }
    }

    private void patchStartupPlayIntegrity(ClassLoader cl) {
        Class<?> factoryCls = XposedHelpers.findClassIfExists(INTEGRITY_FACTORY_CLASS_PATH, cl);
        if (factoryCls == null) {
            Log.d(TAG, "IntegrityManagerFactory not found (skipping)");
            return;
        }
        try {
            XposedHelpers.findAndHookMethod(factoryCls, "create", Context.class, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    Object ctx = param.args[0];
                    if (ctx != null && MAIN_ACTIVITY_CLASS_PATH.equals(ctx.getClass().getName())) {
                        Log.d(TAG, "Skipped startup Play Integrity check on MainActivity");
                        param.setThrowable(new RuntimeException("FDia: startup Play Integrity skipped"));
                    }
                }
            });
            Log.d(TAG, "Hooked IntegrityManagerFactory#create");
        } catch (Throwable t) {
            Log.e(TAG, "Failed to hook IntegrityManagerFactory#create", t);
        }
    }

    private void patchNativeUtilsModule(ClassLoader cl) {
        Class<?> nativeUtilsCls = XposedHelpers.findClassIfExists(NATIVE_UTILS_CLASS_PATH, cl);
        if (nativeUtilsCls == null) {
            Log.d(TAG, "NativeUtilsModule not found (skipping)");
            return;
        }
        Class<?> promiseCls = XposedHelpers.findClassIfExists("com.facebook.react.bridge.Promise", cl);
        if (promiseCls == null) return;

        try {
            XposedHelpers.findAndHookMethod(nativeUtilsCls, "ci", promiseCls, new XC_MethodReplacement() {
                @Override
                protected Object replaceHookedMethod(MethodHookParam param) {
                    Log.d(TAG, "Bypassed NativeUtilsModule#ci -> false");
                    XposedHelpers.callMethod(param.args[0], "resolve", Boolean.FALSE);
                    return null;
                }
            });
            Log.d(TAG, "Hooked NativeUtilsModule#ci");
        } catch (Throwable t) {
            Log.w(TAG, "NativeUtilsModule#ci hook skipped: " + t);
        }

        try {
            XposedHelpers.findAndHookMethod(nativeUtilsCls, "verifyInstallerId", promiseCls, new XC_MethodReplacement() {
                @Override
                protected Object replaceHookedMethod(MethodHookParam param) {
                    Log.d(TAG, "Bypassed NativeUtilsModule#verifyInstallerId -> true");
                    XposedHelpers.callMethod(param.args[0], "resolve", Boolean.TRUE);
                    return null;
                }
            });
            Log.d(TAG, "Hooked NativeUtilsModule#verifyInstallerId");
        } catch (Throwable t) {
            Log.w(TAG, "NativeUtilsModule#verifyInstallerId hook skipped: " + t);
        }
    }

    private void patchSecurityManager(ClassLoader cl, Utilities utilities) {
        String[] returnTrueMethods = {
                "performComprehensiveSecurityCheck",
                "verifyAppSignature",
                "isProductionSecure",
                "performRuntimeChecks"
        };
        for (String name : returnTrueMethods) {
            utilities.hookBooleanReturn(cl, SEC_MGR_CLASS_PATH, name, true);
        }

        String[] returnFalseMethods = {
                "hasRootManagementApps",
                "isAdvancedRootDetected",
                "isCodeTampered",
                "isDebuggingDetected",
                "isDeveloperOptionsEnabled",
                "isEmulatorEnvironment",
                "isHooked",
                "isSSLClassModified",
                "isSSLPinningBypassed",
                "isSystemTampered"
        };
        for (String name : returnFalseMethods) {
            utilities.hookBooleanReturn(cl, SEC_MGR_CLASS_PATH, name, false);
        }
    }

    private void patchRootBeerNative(ClassLoader cl) {
        Class<?> rbNativeCls = XposedHelpers.findClassIfExists(ROOTBEER_NATIVE_CLASS_PATH, cl);
        if (rbNativeCls == null) return;
        try {
            XposedHelpers.findAndHookMethod(rbNativeCls, "checkForRoot", Object[].class, new XC_MethodReplacement() {
                @Override
                protected Object replaceHookedMethod(MethodHookParam param) {
                    Log.d(TAG, "Bypassed RootBeerNative#checkForRoot -> 0");
                    return 0;
                }
            });
            Log.d(TAG, "Hooked RootBeerNative#checkForRoot");
        } catch (Throwable t) {
            Log.w(TAG, "RootBeerNative#checkForRoot hook skipped: " + t);
        }
    }

    private void patchDeveloperAndDebugChecks() {
        XC_MethodHook intSettingHook = new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                Object key = param.args[1];
                if (key instanceof String && HIDDEN_SETTINGS_KEYS.contains(key)) {
                    param.setResult(0);
                }
            }
        };

        for (Class<?> settingsCls : new Class<?>[]{Settings.Secure.class, Settings.Global.class}) {
            try {
                XposedHelpers.findAndHookMethod(settingsCls, "getInt", ContentResolver.class, String.class, int.class, intSettingHook);
                XposedHelpers.findAndHookMethod(settingsCls, "getInt", ContentResolver.class, String.class, intSettingHook);
            } catch (Throwable t) {
                Log.w(TAG, "Failed to hook " + settingsCls.getSimpleName() + "#getInt: " + t);
            }
        }

        try {
            XposedHelpers.findAndHookMethod(Debug.class, "isDebuggerConnected", XC_MethodReplacement.returnConstant(false));
        } catch (Throwable t) {
            Log.w(TAG, "Failed to hook Debug#isDebuggerConnected: " + t);
        }
    }
}
