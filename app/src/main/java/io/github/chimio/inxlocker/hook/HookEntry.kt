package io.github.chimio.inxlocker.hook

import android.annotation.SuppressLint
import android.content.Intent
import android.os.Build
import io.github.chimio.inxlocker.util.ComponentResolver
import io.github.chimio.inxlocker.util.IntentAnalyzer
import io.github.chimio.inxlocker.util.IntentRedirector
import io.github.chimio.inxlocker.util.PrefsProvider
import io.github.chimio.inxlocker.util.SessionBridge
import io.github.chimio.inxlocker.util.e
import io.github.chimio.inxlocker.util.i
import io.github.chimio.inxlocker.util.initXposed
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface
import io.github.libxposed.api.XposedModuleInterface.HotReloadedParam
import io.github.libxposed.api.XposedModuleInterface.HotReloadingParam
import io.github.libxposed.api.XposedModuleInterface.ModuleLoadedParam
import io.github.libxposed.api.XposedModuleInterface.SystemServerStartingParam
import java.io.File
import java.lang.reflect.Field


class HookEntry : XposedModule() {

    companion object {
        private const val TAG = "InstallerRedirect"
        private val isFixingPermissions = ThreadLocal<Boolean>()
        private var systemServerClassLoader: ClassLoader? = null
        private var appProcessClassLoader: ClassLoader? = null
        private var xposed: XposedInterface? = null

        private fun XposedInterface.HookBuilder.tryId(id: String): XposedInterface.HookBuilder {
            if ((xposed?.apiVersion ?: 0) >= 102) {
                return runCatching { setId(id) }.getOrDefault(this)
            }
            return this
        }
    }

    override fun onModuleLoaded(param: ModuleLoadedParam) {
        xposed = this
        initXposed(this)
        PrefsProvider.init(getRemotePreferences("selected_installer_package"))
    }

    override fun onSystemServerStarting(param: SystemServerStartingParam) {
        systemServerClassLoader = param.classLoader
        hookActivityStarterExecute(param.classLoader)
        hookBridgeForwardIdentity(param.classLoader)
        hookPackageInstallerSession(param.classLoader)
        hookSessionLabel(param.classLoader)
        hookColorOsAdbIntercept(param.classLoader)
    }

    override fun onPackageReady(param: XposedModuleInterface.PackageReadyParam) {
        if (!param.isFirstPackage) return
        appProcessClassLoader = param.classLoader
        hookAppProcess(param.classLoader)
    }

    override fun onHotReloading(param: HotReloadingParam): Boolean {
        i(TAG, "Unloading old hooks")
        PrefsProvider.release()
        return true
    }

    override fun onHotReloaded(param: HotReloadedParam) {
        xposed = this
        initXposed(this)
        PrefsProvider.init(getRemotePreferences("selected_installer_package"))
        ComponentResolver.invalidate()
        i(TAG, "Old hooks count: ${param.oldHookHandles.size}")
        i(TAG, "Loading new hooks")
        i(TAG, "isSystemServer=${param.isSystemServer}, processName=${param.processName}")

        val newHooks = if (param.isSystemServer) {
            val cl = param.oldHookHandles.firstOrNull()
                ?.executable?.declaringClass?.classLoader
                ?: this.javaClass.classLoader
            systemServerClassLoader = cl
            buildSystemServerHooks(cl)
        } else {
            appProcessClassLoader = this.javaClass.classLoader
            buildAppProcessHooks()
        }

        if ((xposed?.apiVersion ?: 0) >= 102) {
            param.oldHookHandles.forEach { handle ->
                val entry = newHooks.remove(handle.id)
                if (entry != null) {
                    runCatching { handle.replaceHook(entry.second) }
                } else {
                    handle.unhook()
                }
            }
        }

        newHooks.forEach { (id, entry) ->
            runCatching {
                val (method, hooker) = entry
                hook(method).tryId(id).intercept(hooker)
                i(TAG, "$method Hook success")
            }
        }
    }

    @SuppressLint("PrivateApi")
    private fun buildSystemServerHooks(cl: ClassLoader): MutableMap<String, Pair<java.lang.reflect.Method, XposedInterface.Hooker>> {
        val map = mutableMapOf<String, Pair<java.lang.reflect.Method, XposedInterface.Hooker>>()
        val targetClassName = if (Build.VERSION.SDK_INT >= 29)
            "com.android.server.wm.ActivityStarter" else "com.android.server.am.ActivityStarter"
        val targetClass = try { cl.loadClass(targetClassName) } catch (_: Exception) { return map }

        if (Build.VERSION.SDK_INT >= 28) {
            runCatching {
                val method = targetClass.getDeclaredMethod("execute")
                map["starter_execute"] = method to XposedInterface.Hooker { chain ->
                    runCatching {
                        val thisObj = chain.thisObject ?: return@Hooker chain.proceed()
                        val reqField = findField(thisObj.javaClass, "mRequest")
                            ?: return@Hooker chain.proceed()
                        val requestObject = reqField.get(thisObj) ?: return@Hooker chain.proceed()
                        val intentField = findField(requestObject.javaClass, "intent")
                            ?: return@Hooker chain.proceed()
                        val intent = intentField.get(requestObject) as? Intent
                        handleIntentIfNeeded(intent, "ActivityStarter.execute") {
                            intent?.let { intentField.set(requestObject, it) }
                        }
                    }
                    chain.proceed()
                }
            }
        } else {
            runCatching {
                val method = targetClass.declaredMethods.firstOrNull { it.name == "startActivityMayWait" }
                    ?: return@runCatching
                map["starter_may_wait"] = method to XposedInterface.Hooker { chain ->
                    runCatching {
                        val args = chain.args
                        val idx = args.indexOfFirst { it is Intent }
                        if (idx != -1) handleIntentIfNeeded(args[idx] as Intent, "ActivityStarter.startActivityMayWait")
                    }
                    chain.proceed()
                }
            }
        }
        @Suppress("PrivateApi")
        if (Build.VERSION.SDK_INT >= 34) {
            runCatching {
                val sessionClass = try { cl.loadClass("com.android.server.pm.PackageInstallerSession") } catch (_: Exception) { return@runCatching }
                val method = sessionClass.declaredMethods.firstOrNull { it.name == "generateInfoInternal" }
                    ?: return@runCatching
                map["pm_generate_info"] = method to XposedInterface.Hooker { chain ->
                    if (PrefsProvider.getBoolean("fix_permissions", false)) isFixingPermissions.set(true)
                    val result = chain.proceed()
                    if (isFixingPermissions.get() == true) {
                        isFixingPermissions.set(false)
                        runCatching {
                            if (result != null) {
                                val infoClass = result.javaClass
                                val currentPath = runCatching {
                                    infoClass.getDeclaredField("resolvedBaseCodePath").apply { isAccessible = true }.get(result) as? String
                                }.getOrNull().orEmpty()
                                if (currentPath.isEmpty()) {
                                    val thisObj = chain.thisObject
                                    val baseFile = thisObj?.let {
                                        runCatching { findField(it.javaClass, "mResolvedBaseFile")?.let { f -> f.isAccessible = true; f.get(it) as? File } }.getOrNull()
                                    }
                                    if (baseFile != null) {
                                        infoClass.getDeclaredField("resolvedBaseCodePath").apply { isAccessible = true }.set(result, baseFile.absolutePath)
                                    }
                                }
                            }
                        }
                    }
                    result
                }
            }

            runCatching {
                val ctxImplClass = try { cl.loadClass("android.app.ContextImpl") } catch (_: Exception) { return@runCatching }
                val method = ctxImplClass.getDeclaredMethod("checkCallingOrSelfPermission", String::class.java)
                map["pm_check_permission"] = method to XposedInterface.Hooker { chain ->
                    val result = chain.proceed()
                    runCatching {
                        if (isFixingPermissions.get() == true &&
                            chain.getArg(0) as? String == "android.permission.READ_INSTALLED_SESSION_PATHS"
                        ) return@Hooker 0
                    }
                    result
                }
            }
        }

        val colorOsClass = try { cl.loadClass("com.android.server.pm.OplusPackageInstallInterceptManager") } catch (_: Exception) { null }
        if (colorOsClass != null) {
            val colorOsMethods = listOf("handleForAdbSessionInstaller", "allowInterceptAdbInstallInInstallStage", "allowInterceptSilentInstallerInStallStage")
            for (methodName in colorOsMethods) {
                runCatching {
                    val method = colorOsClass.declaredMethods.firstOrNull {
                        it.name == methodName && it.returnType == Boolean::class.javaPrimitiveType
                    } ?: return@runCatching
                    map["coloros_bypass_$methodName"] = method to XposedInterface.Hooker { chain ->
                        if (PrefsProvider.getBoolean("bypass_coloros_adb_intercept", false)) {
                            i(TAG, "Bypassing ColorOS ADB intercept (hot-reload): $methodName")
                            return@Hooker false
                        }
                        chain.proceed()
                    }
                }
            }
        }

        return map
    }

    private fun buildAppProcessHooks(): MutableMap<String, Pair<java.lang.reflect.Method, XposedInterface.Hooker>> {
        val map = mutableMapOf<String, Pair<java.lang.reflect.Method, XposedInterface.Hooker>>()
        val cl = this.javaClass.classLoader ?: return map

        runCatching {
            val method = cl.loadClass("android.content.ContextWrapper")
                .getDeclaredMethod("startActivity", Intent::class.java)
            map["cw_start_activity"] = method to XposedInterface.Hooker { chain ->
                runCatching {
                    val intent = chain.getArg(0) as? Intent
                    if (intent != null) handleIntentIfNeeded(intent, "ContextWrapper.startActivity")
                }
                chain.proceed()
            }
        }

        runCatching {
            val method = cl.loadClass("android.app.Activity")
                .getDeclaredMethod("startActivity", Intent::class.java)
            map["act_start_activity"] = method to XposedInterface.Hooker { chain ->
                runCatching {
                    val intent = chain.getArg(0) as? Intent
                    if (intent != null) handleIntentIfNeeded(intent, "Activity.startActivity")
                }
                chain.proceed()
            }
        }

        runCatching {
            val method = cl.loadClass("android.app.Activity")
                .getDeclaredMethod("startActivityForResult", Intent::class.java, Int::class.javaPrimitiveType!!)
            map["act_start_for_result"] = method to XposedInterface.Hooker { chain ->
                runCatching {
                    val intent = chain.getArg(0) as? Intent
                    if (intent != null) handleIntentIfNeeded(intent, "Activity.startActivityForResult")
                }
                chain.proceed()
            }
        }
        return map
    }

    /**
     * The bridge launches the installer from InxLocker's process, so the installer's
     * launchedFromUid would be InxLocker, not the app that owns the session; an installer that checks
     * ownership (InstallerX: caller uid must equal the session's installerUid) then rejects the
     * confirmation. For the bridge's own forward only, start it as the app that launched the bridge,
     * exactly as ActivityTaskManagerService.startActivityAsCaller does (caller cleared, calling
     * uid/package/feature from the source record). executeRequest runs under the global WM lock, so
     * the source record is read safely; nothing here queries a provider or another service.
     */
    private fun hookBridgeForwardIdentity(cl: ClassLoader) {
        if (Build.VERSION.SDK_INT < 30) return
        val starter = runCatching { cl.loadClass("com.android.server.wm.ActivityStarter") }.getOrNull() ?: return
        val record = runCatching { cl.loadClass("com.android.server.wm.ActivityRecord") }.getOrNull() ?: return
        val method = starter.declaredMethods.firstOrNull { it.name == "executeRequest" && it.parameterTypes.size == 1 } ?: return
        val forToken = runCatching {
            record.getDeclaredMethod("forTokenLocked", android.os.IBinder::class.java).apply { isAccessible = true }
        }.getOrNull() ?: return
        runCatching {
            hook(method).tryId("bridge_forward_identity").intercept { chain ->
                try {
                    val request = chain.args[0]
                    if (request != null) asOriginalCaller(request, forToken)
                } catch (t: Throwable) {
                    e(TAG, "bridge identity: ${t.javaClass.simpleName}: ${t.message}", t)
                }
                chain.proceed()
            }
        }
    }

    private fun asOriginalCaller(request: Any, forToken: java.lang.reflect.Method) {
        val rc = request.javaClass
        val intent = findField(rc, "intent")?.get(request) as? Intent ?: return
        val forwarded = runCatching { intent.getBooleanExtra(SessionBridge.EXTRA_FORWARDED, false) }.getOrDefault(false)
        if (!forwarded) return
        val token = findField(rc, "resultTo")?.get(request) as? android.os.IBinder ?: return
        val source = forToken.invoke(null, token) ?: return
        val sc = source.javaClass
        val info = findField(sc, "info")?.get(source) as? android.content.pm.ActivityInfo
        val app = findField(sc, "app")?.get(source)
        val processUid = app?.let { a -> findField(a.javaClass, "mUid")?.getInt(a) } ?: -1
        val fromUid = findField(sc, "launchedFromUid")?.getInt(source) ?: -1
        val fromPackage = findField(sc, "launchedFromPackage")?.get(source) as? String
        val fromFeature = findField(sc, "launchedFromFeatureId")?.get(source) as? String
        val ok = SessionBridge.launchAsOriginalCaller(
            action = intent.action,
            forwarded = true,
            explicit = intent.component != null,
            sourcePackage = info?.packageName,
            sourceClass = info?.name,
            sourceProcessUid = processUid,
            sourceLaunchedFromUid = fromUid,
            sourceLaunchedFromPackage = fromPackage,
        )
        if (!ok) {
            i(TAG, "bridge identity kept: source=${info?.packageName}/${info?.name} fromUid=$fromUid")
            return
        }
        val callingUid = findField(rc, "callingUid") ?: return
        val callingPackage = findField(rc, "callingPackage") ?: return
        findField(rc, "caller")?.set(request, null) ?: return
        callingUid.setInt(request, fromUid)
        callingPackage.set(request, fromPackage)
        findField(rc, "callingFeatureId")?.set(request, fromFeature)
        i(TAG, "bridge identity: launch as uid=$fromUid package=$fromPackage")
    }

    private fun hookActivityStarterExecute(cl: ClassLoader) {
        val targetClassName = if (Build.VERSION.SDK_INT >= 29)
            "com.android.server.wm.ActivityStarter" else "com.android.server.am.ActivityStarter"

        val targetClass = try { cl.loadClass(targetClassName) } catch (_: Exception) { return }

        if (Build.VERSION.SDK_INT >= 28) {
            runCatching {
                val method = targetClass.getDeclaredMethod("execute")
                hook(method).tryId("starter_execute").intercept(object : XposedInterface.Hooker {
                    override fun intercept(chain: XposedInterface.Chain): Any? {
                        try {
                            val thisObj = chain.thisObject ?: return chain.proceed()

                            val mRequestField = findField(thisObj.javaClass, "mRequest")
                                ?: throw NoSuchFieldException("mRequest field not found")

                            val requestObject = mRequestField.get(thisObj)
                                ?: throw NullPointerException("Request object is null")

                            val intentField = findField(requestObject.javaClass, "intent")
                                ?: throw NoSuchFieldException("intent field not found")

                            val intent = intentField.get(requestObject) as? Intent

                            handleIntentIfNeeded(intent, "ActivityStarter.execute") {
                                intent?.let { intentField.set(requestObject, it) }
                            }
                        } catch (e: Exception) {
                            e(TAG, "ActivityStarter.execute Hook error: ${e.message}", e)
                        }
                        return chain.proceed()
                    }
                })
            }
        } else {
            runCatching {
                val method = targetClass.declaredMethods.firstOrNull {
                    it.name == "startActivityMayWait"
                } ?: return
                hook(method).tryId("starter_may_wait").intercept { chain ->
                    try {
                        val args = chain.args
                        val intentIndex = args.indexOfFirst { it is Intent }
                        if (intentIndex != -1) {
                            val intent = args[intentIndex] as Intent
                            handleIntentIfNeeded(intent, "ActivityStarter.startActivityMayWait")
                        }
                    } catch (e: Exception) {
                        e(TAG, "ActivityStarter.startActivityMayWait Hook error: ${e.message}", e)
                    }
                    chain.proceed()
                }
            }
        }
    }

    @SuppressLint("PrivateApi")
    private fun hookPackageInstallerSession(cl: ClassLoader) {
        if (Build.VERSION.SDK_INT < 34) return

        val sessionClass = try {
            cl.loadClass("com.android.server.pm.PackageInstallerSession")
        } catch (_: Exception) {
            return
        }

        runCatching {
            val method = sessionClass.declaredMethods.firstOrNull {
                it.name == "generateInfoInternal"
            } ?: return

            hook(method).tryId("pm_generate_info").intercept(object : XposedInterface.Hooker {
                override fun intercept(chain: XposedInterface.Chain): Any? {
                    if (PrefsProvider.getBoolean("fix_permissions", false)) {
                        isFixingPermissions.set(true)
                    }

                    val result = chain.proceed()

                    if (isFixingPermissions.get() == true) {
                        isFixingPermissions.set(false)
                        try {
                            if (result != null) {
                                val infoClass = result.javaClass
                                val currentPath = runCatching {
                                    infoClass.getDeclaredField("resolvedBaseCodePath")
                                        .apply { isAccessible = true }
                                        .get(result) as? String
                                }.getOrNull().orEmpty()

                                if (currentPath.isEmpty()) {
                                    val thisObj = chain.thisObject
                                    val mResolvedBaseFile = if (thisObj != null) {
                                        runCatching {
                                            findField(thisObj.javaClass, "mResolvedBaseFile")?.let { f ->
                                                f.isAccessible = true
                                                f.get(thisObj) as? File
                                            }
                                        }.getOrNull()
                                    } else null

                                    if (mResolvedBaseFile != null) {
                                        runCatching {
                                            infoClass.getDeclaredField("resolvedBaseCodePath")
                                                .apply { isAccessible = true }
                                                .set(result, mResolvedBaseFile.absolutePath)
                                        }
                                        i(TAG, "Permission bypass may have failed, manually patched path: ${mResolvedBaseFile.absolutePath}")
                                    }
                                }
                            }
                        } catch (e: Exception) {
                            e(TAG, "generateInfoInternal Hook after fix failed: ${e.message}")
                        }
                    }
                    return result
                }
            })
        }

        val ctxImplClass = try {
            cl.loadClass("android.app.ContextImpl")
        } catch (_: Exception) {
            return
        }

        runCatching {
            val method = ctxImplClass.getDeclaredMethod(
                "checkCallingOrSelfPermission",
                String::class.java
            )
            hook(method).tryId("pm_check_permission").intercept(object : XposedInterface.Hooker {
                override fun intercept(chain: XposedInterface.Chain): Any? {
                    val result = chain.proceed()
                    try {
                        if (isFixingPermissions.get() == true &&
                            chain.getArg(0) as? String == "android.permission.READ_INSTALLED_SESSION_PATHS"
                        ) {
                            return 0
                        }
                    } catch (_: Exception) {
                    }
                    return result
                }
            })
        }
    }

    /**
     * An installer that sets no label or icon on its session (Files) leaves SessionInfo.appLabel and
     * appIcon empty. InstallerX shows them first and only parses the staged APK itself on some
     * authorizers, so its confirmation shows N/A for a new app. For the selected installer (or
     * root, shell, system on its behalf) and a session whose APK is already staged, fill both from
     * the staged base APK. Runs after PackageInstallerService.getSessionInfo has returned, outside its
     * locks; one parse per session and path.
     */
    private fun hookSessionLabel(cl: ClassLoader) {
        if (Build.VERSION.SDK_INT < 31) return
        val service = runCatching { cl.loadClass("com.android.server.pm.PackageInstallerService") }.getOrNull() ?: return
        val method = runCatching { service.getDeclaredMethod("getSessionInfo", Int::class.javaPrimitiveType) }.getOrNull() ?: return
        runCatching {
            hook(method).tryId("pm_session_label").intercept { chain ->
                val result = chain.proceed()
                try {
                    if (result != null) fillSessionLabel(chain.thisObject, chain.args[0] as Int, result, android.os.Binder.getCallingUid())
                } catch (t: Throwable) {
                    e(TAG, "session label: ${t.javaClass.simpleName}: ${t.message}")
                }
                result
            }
        }
    }

    private class Label(val label: CharSequence?, val icon: android.graphics.Bitmap?)
    private val labels = object : LinkedHashMap<String, Label>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Label>?) = size > 8
    }
    @Volatile private var installerUid: Pair<String, Int>? = null

    private fun selectedInstallerUid(context: android.content.Context): Int {
        val pkg = PrefsProvider.getString(PrefsProvider.KEY_SELECTED_INSTALLER_PACKAGE) ?: return -1
        installerUid?.let { if (it.first == pkg) return it.second }
        val uid = runCatching { context.packageManager.getApplicationInfo(pkg, 0).uid }.getOrDefault(-1)
        installerUid = pkg to uid
        return uid
    }

    private fun fillSessionLabel(service: Any?, sessionId: Int, info: Any, callingUid: Int) {
        val ic = info.javaClass
        val labelField = findField(ic, "appLabel") ?: return
        val iconField = findField(ic, "appIcon") ?: return
        if (labelField.get(info) != null && iconField.get(info) != null) return
        val context = runCatching {
            val at = Class.forName("android.app.ActivityThread")
            at.getMethod("getSystemContext").invoke(at.getMethod("currentActivityThread").invoke(null)) as android.content.Context
        }.getOrNull() ?: return
        val app = callingUid % 100000
        if (app != 0 && app != 1000 && app != 2000 && app != selectedInstallerUid(context) % 100000) return
        val path = stagedBase(service, sessionId) ?: return
        val key = "$sessionId:$path"
        val found = synchronized(labels) { labels[key] } ?: parseLabel(context, path).also { l ->
            synchronized(labels) { labels[key] = l }
            i(TAG, "session label: session=$sessionId label=${if (l.label != null) 1 else 0} icon=${if (l.icon != null) 1 else 0}")
        }
        if (labelField.get(info) == null && found.label != null) labelField.set(info, found.label)
        if (iconField.get(info) == null && found.icon != null) iconField.set(info, found.icon)
    }

    /** The session's validated base APK (mResolvedBaseFile), set once its APKs were checked. */
    private fun stagedBase(service: Any?, sessionId: Int): String? {
        val svc = service ?: return null
        val sessions = findField(svc.javaClass, "mSessions")?.get(svc) as? android.util.SparseArray<*> ?: return null
        val session = synchronized(sessions) { sessions.get(sessionId) } ?: return null
        val file = findField(session.javaClass, "mResolvedBaseFile")?.get(session) as? File ?: return null
        return file.absolutePath.takeIf { file.isFile }
    }

    private fun parseLabel(context: android.content.Context, path: String): Label {
        val pm = context.packageManager
        val ai = runCatching { pm.getPackageArchiveInfo(path, 0)?.applicationInfo }.getOrNull() ?: return Label(null, null)
        ai.sourceDir = path
        ai.publicSourceDir = path
        val label = runCatching { ai.loadLabel(pm) }.getOrNull()?.toString()?.takeIf { it.isNotBlank() }
        val icon = runCatching {
            val d = ai.loadIcon(pm)
            val size = 192
            val bmp = android.graphics.Bitmap.createBitmap(size, size, android.graphics.Bitmap.Config.ARGB_8888)
            val canvas = android.graphics.Canvas(bmp)
            d.setBounds(0, 0, size, size)
            d.draw(canvas)
            bmp
        }.getOrNull()
        return Label(label, icon)
    }

    @SuppressLint("PrivateApi")
    private fun hookColorOsAdbIntercept(cl: ClassLoader) {
        val targetClass = try {
            cl.loadClass("com.android.server.pm.OplusPackageInstallInterceptManager")
        } catch (_: Exception) {
            i(TAG, "OplusPackageInstallInterceptManager not found, skipping ColorOS ADB bypass hook")
            return
        }
        i(TAG, "OplusPackageInstallInterceptManager found, hooking for ColorOS ADB bypass")

        val methodsToHook = listOf(
            "handleForAdbSessionInstaller",
            "allowInterceptAdbInstallInInstallStage",
            "allowInterceptSilentInstallerInStallStage"
        )

        for (methodName in methodsToHook) {
            runCatching {
                val method = targetClass.declaredMethods.firstOrNull {
                    it.name == methodName &&
                    it.returnType == Boolean::class.javaPrimitiveType
                } ?: return@runCatching

                hook(method).tryId("coloros_bypass_$methodName").intercept(object : XposedInterface.Hooker {
                    override fun intercept(chain: XposedInterface.Chain): Any? {
                        if (PrefsProvider.getBoolean("bypass_coloros_adb_intercept", false)) {
                            i(TAG, "Bypassing ColorOS ADB intercept: $methodName")
                            return false
                        }
                        return chain.proceed()
                    }
                })
                i(TAG, "Hooked $methodName for ColorOS ADB bypass")
            }
        }
    }

    private fun hookAppProcess(cl: ClassLoader) {
        runCatching {
            val method = cl.loadClass("android.content.ContextWrapper")
                .getDeclaredMethod("startActivity", Intent::class.java)
            hook(method).tryId("cw_start_activity").intercept { chain ->
                try {
                    (chain.getArg(0) as? Intent)?.let { intent ->
                        handleIntentIfNeeded(intent, "ContextWrapper.startActivity")
                    }
                } catch (e: Exception) {
                    e(TAG, "Hook ContextWrapper.startActivity error: ${e.message}", e)
                }
                chain.proceed()
            }
        }

        runCatching {
            val method = cl.loadClass("android.app.Activity")
                .getDeclaredMethod("startActivity", Intent::class.java)
            hook(method).tryId("act_start_activity").intercept { chain ->
                try {
                    val intent = chain.getArg(0) as? Intent
                    if (intent != null) handleIntentIfNeeded(intent, "Activity.startActivity")
                } catch (e: Exception) {
                    e(TAG, "Hook Activity.startActivity error: ${e.message}", e)
                }
                chain.proceed()
            }
        }

        runCatching {
            val method = cl.loadClass("android.app.Activity")
                .getDeclaredMethod("startActivityForResult", Intent::class.java, Int::class.javaPrimitiveType!!)
            hook(method).tryId("act_start_for_result").intercept { chain ->
                try {
                    val intent = chain.getArg(0) as? Intent
                    if (intent != null) handleIntentIfNeeded(intent, "Activity.startActivityForResult")
                } catch (e: Exception) {
                    e(TAG, "Hook startActivityForResult error: ${e.message}", e)
                }
                chain.proceed()
            }
        }
    }

    private fun handleIntentIfNeeded(
        intent: Intent?,
        source: String,
        onRedirect: (() -> Unit)? = null
    ) {
        i(TAG, "$source: Processing intent ${intent?.let { ComponentResolver.describe(it) } ?: "null"}")

        intent?.let {
            when (val result = IntentAnalyzer.analyze(it)) {
                is IntentAnalyzer.Result.ShouldRedirect -> {
                    IntentRedirector.redirect(it, TAG, result.bridge)
                    onRedirect?.invoke()
                }

                is IntentAnalyzer.Result.ShouldNotRedirect -> {
                    i(TAG, "$source: Intent does not need redirect")
                }
            }
        }
    }

    private fun findField(clazz: Class<*>, name: String): Field? {
        var c: Class<*>? = clazz
        while (c != null) {
            try {
                val f = c.getDeclaredField(name)
                f.isAccessible = true
                return f
            } catch (_: NoSuchFieldException) {
                c = c.superclass
            }
        }
        return null
    }
}
