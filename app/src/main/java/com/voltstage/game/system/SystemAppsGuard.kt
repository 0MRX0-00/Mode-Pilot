package com.voltstage.game.system

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import android.telecom.TelecomManager
import android.view.accessibility.AccessibilityManager
import android.view.inputmethod.InputMethodManager
import com.voltstage.game.model.DiscoveredGame
import com.voltstage.game.model.GameDiscoverySource

/**
 * Automatically discovers installed games and protects critical Android/OriginOS
 * components from suspension, force-stopping, or VPN blocking.
 */
object SystemAppsGuard {

    private val staticProtectedPackages = setOf(
        "android",
        "com.android.systemui",
        "com.android.settings",
        "com.android.phone",
        "com.android.server.telecom",
        "com.android.emergency",
        "com.android.incallui",
        "com.android.stk",
        "com.android.providers.telephony",
        "com.android.mms",
        "com.android.permissioncontroller",
        "com.google.android.permissioncontroller",
        "com.vivo.dialer",
        "com.vivo.daemonService",
        "com.bbk.launcher2",
        "com.vivo.launcher",
        "moe.shizuku.privileged.api",
        "com.google.android.gms",
        "com.google.android.gsf",
        "com.android.vending"
    )

    private val gameEngineMetaPrefixes = listOf(
        "unity.",
        "com.unity3d.",
        "com.epicgames.ue4.",
        "org.godotengine.",
        "org.cocos2dx.",
        "com.google.android.gms.games.APP_ID"
    )

    private val knownGameInstallers = setOf(
        "com.vivo.game",
        "com.epicgames.portal",
        "com.taptap",
        "com.taptap.global",
        "com.valvesoftware.android.steam.community"
    )

    private val knownGamePackagePrefixes = listOf(
        "com.supercell.",
        "com.riotgames.",
        "com.miHoYo.",
        "com.HoYoverse.",
        "com.activision.",
        "com.tencent.ig",
        "com.pubg.",
        "com.mobile.legends",
        "com.garena.",
        "com.ea.game.",
        "com.roblox.",
        "com.mojang.",
        "com.krafton.",
        "com.innersloth.",
        "com.miniclip.",
        "com.gameloft.",
        "com.rockstargames.",
        "com.nexon.",
        "com.netmarble.",
        "com.lilithgame.",
        "com.playrix.",
        "com.king.",
        "com.dts.freefire",
        "com.kurogame.",
        "com.proximabeta."
    )

    fun resolveProtectedPackages(context: Context): Map<String, String> {
        val protectedMap = linkedMapOf<String, String>()
        protectedMap[context.packageName] = "ModePilot"
        protectedMap["moe.shizuku.privileged.api"] = "Shizuku bridge"

        val pm = context.packageManager

        val homeIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        pm.queryIntentActivities(homeIntent, PackageManager.MATCH_DEFAULT_ONLY).forEach { info ->
            val pkg = info.activityInfo?.packageName
            if (!pkg.isNullOrBlank()) protectedMap.putIfAbsent(pkg, "Launcher")
        }

        val imm = context.getSystemService(InputMethodManager::class.java)
        imm?.inputMethodList?.forEach { imi ->
            val pkg = imi.packageName
            if (!pkg.isNullOrBlank()) protectedMap.putIfAbsent(pkg, "Keyboard")
        }

        val telecom = context.getSystemService(TelecomManager::class.java)
        telecom?.defaultDialerPackage?.let { pkg ->
            if (pkg.isNotBlank()) protectedMap.putIfAbsent(pkg, "Phone / Dialer")
        }

        val am = context.getSystemService(AccessibilityManager::class.java)
        am?.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
            ?.forEach { svc ->
                val pkg = svc.resolveInfo?.serviceInfo?.packageName
                if (!pkg.isNullOrBlank()) protectedMap.putIfAbsent(pkg, "Accessibility")
            }

        staticProtectedPackages.forEach { pkg ->
            protectedMap.putIfAbsent(pkg, "System critical")
        }

        return protectedMap
    }

    /**
     * Automatically discovers installed launchable games using Android's CATEGORY_GAME
     * plus safe fallbacks (legacy FLAG_IS_GAME, engine metadata, and known game patterns).
     * Never classifies system or protected packages as games.
     */
    fun discoverInstalledGames(context: Context): List<DiscoveredGame> {
        val pm = context.packageManager
        val protectedMap = resolveProtectedPackages(context)

        val launchIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val launchableSet = pm.queryIntentActivities(launchIntent, 0)
            .mapNotNull { it.activityInfo?.packageName }
            .toSet()

        return pm.getInstalledApplications(PackageManager.GET_META_DATA)
            .asSequence()
            .filter { launchableSet.contains(it.packageName) }
            .filter { !isSystemApp(it) && !protectedMap.containsKey(it.packageName) }
            .mapNotNull { info ->
                val source = classifyGameSource(pm, info) ?: return@mapNotNull null
                DiscoveredGame(
                    packageName = info.packageName,
                    label = pm.getApplicationLabel(info).toString().ifBlank { info.packageName },
                    source = source
                )
            }
            .sortedWith(compareBy<DiscoveredGame> { it.label.lowercase() }.thenBy { it.packageName })
            .toList()
    }

    @Suppress("DEPRECATION")
    private fun classifyGameSource(pm: PackageManager, info: ApplicationInfo): GameDiscoverySource? {
        if (info.category == ApplicationInfo.CATEGORY_GAME ||
            (info.flags and ApplicationInfo.FLAG_IS_GAME) != 0
        ) {
            return GameDiscoverySource.CATEGORY_GAME
        }

        val metaKeys = info.metaData?.keySet().orEmpty()
        if (metaKeys.any { key -> gameEngineMetaPrefixes.any { prefix -> key.startsWith(prefix) } }) {
            return GameDiscoverySource.ENGINE_METADATA
        }

        if (knownGamePackagePrefixes.any { info.packageName.startsWith(it) }) {
            return GameDiscoverySource.KNOWN_GAME_PATTERN
        }

        val installer = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            runCatching { pm.getInstallSourceInfo(info.packageName).installingPackageName }.getOrNull()
        } else {
            runCatching { pm.getInstallerPackageName(info.packageName) }.getOrNull()
        }
        if (installer != null && knownGameInstallers.contains(installer)) {
            return GameDiscoverySource.KNOWN_GAME_PATTERN
        }

        return null
    }

    /**
     * Returns all non-system user-installed packages eligible for automatic suspension/force-stop,
     * excluding the active game, every discovered library game, and all protected components.
     */
    fun getEligibleNonGameUserPackages(
        context: Context,
        activeGamePackage: String,
        libraryGamePackages: Set<String>
    ): List<String> {
        val pm = context.packageManager
        val protectedMap = resolveProtectedPackages(context)
        return pm.getInstalledApplications(0)
            .asSequence()
            .filter { !isSystemApp(it) }
            .map { it.packageName }
            .filter { pkg ->
                pkg != activeGamePackage &&
                    !libraryGamePackages.contains(pkg) &&
                    pkg != context.packageName &&
                    !protectedMap.containsKey(pkg)
            }
            .sorted()
            .toList()
    }

    fun getVpnUserBlockedPackages(
        context: Context,
        activeGamePackage: String
    ): List<String> {
        val pm = context.packageManager
        val protectedMap = resolveProtectedPackages(context)
        return pm.getInstalledApplications(0)
            .asSequence()
            .filter { !isSystemApp(it) }
            .map { it.packageName }
            .filter { pkg ->
                pkg != activeGamePackage &&
                    pkg != context.packageName &&
                    !protectedMap.containsKey(pkg)
            }
            .sorted()
            .toList()
    }

    fun resolveAppLabel(context: Context, packageName: String): String {
        return runCatching {
            val pm = context.packageManager
            val info = pm.getApplicationInfo(packageName, 0)
            pm.getApplicationLabel(info).toString().ifBlank { packageName }
        }.getOrDefault(packageName)
    }

    fun isSystemApp(info: ApplicationInfo): Boolean =
        (info.flags and ApplicationInfo.FLAG_SYSTEM) != 0
}
