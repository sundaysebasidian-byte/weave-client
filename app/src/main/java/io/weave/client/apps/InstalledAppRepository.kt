package io.weave.client.apps

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Process
import android.os.UserHandle
import androidx.compose.runtime.Immutable

@Immutable
data class InstalledApp(
    val packageName: String,
    val label: String,
    val monogram: String,
    val tint: Long,
    val migrationCandidate: Boolean = false,
    val launcherActivity: String? = null,
    val category: Int = android.content.pm.ApplicationInfo.CATEGORY_UNDEFINED,
)

internal data class ConnectionOwner(val app: InstalledApp, val installedAt: Long) {
    // Android may have reassigned the observed UID after an uninstall.
    fun appAt(timeMillis: Long): InstalledApp? = app.takeIf { installedAt in 1..timeMillis }
}

/**
 * Lists launchable apps and resolves individual Android socket owners on demand.
 *
 * This intentionally avoids QUERY_ALL_PACKAGES. It is enough for a user-driven app picker and
 * respects Android 11+ package visibility and Google Play's sensitive-permission policy.
 */
class InstalledAppRepository(
    private val context: Context,
) {
    /** A shared UID cannot identify a specific app, even when only one package is visible. */
    @Suppress("DEPRECATION")
    internal fun connectionOwner(uid: Int): ConnectionOwner? {
        if (uid <= 0 || UserHandle.getUserHandleForUid(uid) != Process.myUserHandle()) return null
        val manager = context.packageManager
        return try {
            val name = manager.getPackagesForUid(uid)?.singleOrNull() ?: return null
            val info = manager.getPackageInfo(name, 0)
            val app = info.applicationInfo ?: return null
            if (app.uid != uid || info.sharedUserId != null || info.packageName != name) return null
            val label = manager.getApplicationLabel(app).toString().lineSequence().first().trim()
                .take(80).dropLastWhile { it.isHighSurrogate() }.ifBlank { name }
            ConnectionOwner(InstalledApp(name, label, label.monogram(), tintFor(name)), info.firstInstallTime)
        } catch (_: PackageManager.NameNotFoundException) {
            null
        } catch (_: SecurityException) {
            null
        } catch (_: android.content.res.Resources.NotFoundException) {
            null
        }
    }

    internal fun launcherActivities(): List<android.content.pm.ResolveInfo> {
        val tv = context.resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_TYPE_MASK ==
            android.content.res.Configuration.UI_MODE_TYPE_TELEVISION
        val intent = Intent(Intent.ACTION_MAIN).addCategory(
            if (tv) Intent.CATEGORY_LEANBACK_LAUNCHER else Intent.CATEGORY_LAUNCHER,
        )
        return if (Build.VERSION.SDK_INT >= 33) {
            context.packageManager.queryIntentActivities(
                intent,
                PackageManager.ResolveInfoFlags.of(0),
            )
        } else {
            @Suppress("DEPRECATION")
            context.packageManager.queryIntentActivities(intent, 0)
        }
    }

    internal fun launcherApps(packageFilter: String? = null): List<InstalledApp> {
        return describeDistinctLauncherPackages(
            launcherActivities(),
            context.packageName,
            packageName = { info -> info.activityInfo?.packageName?.takeIf { packageFilter == null || it == packageFilter } },
        ) { info, packageName ->
            val label = info.loadLabel(context.packageManager).toString().trim()
                .ifEmpty { packageName.substringAfterLast('.') }
            InstalledApp(
                packageName = packageName,
                label = label,
                monogram = label.monogram(),
                tint = tintFor(packageName),
                migrationCandidate = ProxyClientDetector.matches(packageName, label),
                launcherActivity = info.activityInfo.name,
                category = info.activityInfo.applicationInfo.category,
            )
        }
    }

    fun listLaunchableApps(): List<InstalledApp> {
        val launchable = launcherApps()
        // Exact package queries also find known clients whose launcher entry is hidden/disabled.
        // Never enumerate all packages or open another app's private configuration.
        return sortDistinctLauncherAndKnownApps(launchable, ProxyClientDetector.knownPackages) { packageName ->
            try {
                @Suppress("DEPRECATION")
                val info = context.packageManager.getApplicationInfo(packageName, 0)
                describeKnownMigrationApp(packageName, context.packageManager.getApplicationLabel(info), APP_TINTS[0])
            } catch (_: PackageManager.NameNotFoundException) {
                null
            } catch (_: SecurityException) {
                null
            }
        }
    }

    private fun tintFor(packageName: String) = APP_TINTS[(packageName.hashCode() and Int.MAX_VALUE) % APP_TINTS.size]

    private fun String.monogram(): String = LauncherLabelMonogram.of(this)

    private companion object {
        val APP_TINTS = longArrayOf(
            0xFFFFE4E1,
            0xFFE3F0FF,
            0xFFE2F7E9,
            0xFFEAE7FF,
            0xFFFFF0D6,
            0xFFE1F4F5,
        )
    }
}

/** Hidden clients can have a blank Android label; keep them selectable and savable. */
internal fun describeKnownMigrationApp(packageName: String, rawLabel: CharSequence, tint: Long): InstalledApp {
    val label = rawLabel.toString().trim().ifEmpty { packageName.substringAfterLast('.') }
    return InstalledApp(packageName, label, LauncherLabelMonogram.of(label), tint, migrationCandidate = true)
}

/** Sort once into an exact-size result, preserving launcher precedence and stable ties. */
internal fun sortDistinctLauncherAndKnownApps(
    launchable: List<InstalledApp>,
    knownPackages: Set<String>,
    lookup: (String) -> InstalledApp?,
): List<InstalledApp> {
    // Limit fallback work to the small allowlist, not the number of launcher rows.
    val missing = knownPackages.toMutableSet()
    launchable.forEach { missing.remove(it.packageName) }
    val additional = missing.mapNotNull(lookup)
    val launcherCount = launchable.size
    val size = launcherCount + additional.size
    if (size == 0) return emptyList()
    if (size == 1) return listOf(launchable.firstOrNull() ?: additional.first())

    val launchableRows = launchable.iterator()
    val knownRows = additional.iterator()
    val rows = Array(size) { index ->
        if (index < launcherCount) launchableRows.next() else knownRows.next()
    }
    rows.sortWith(LauncherAppLabelOrder)
    return rows.asList()
}

private val LauncherAppLabelOrder = compareBy<InstalledApp, String>(String.CASE_INSENSITIVE_ORDER) { it.label }

/** Resolve only the first launcher label for each package, retaining PackageManager order. */
internal fun <T> describeDistinctLauncherPackages(
    rows: Iterable<T>,
    ownPackage: String,
    packageName: (T) -> String?,
    describe: (T, String) -> InstalledApp,
): List<InstalledApp> {
    val seen = HashSet<String>()
    return buildList {
        for (row in rows) {
            val name = packageName(row) ?: continue
            if (name != ownPackage && seen.add(name)) add(describe(row, name))
        }
    }
}

/** Exact identifiers only: a generic VPN-looking label must never become a migration prompt. */
internal object ProxyClientDetector {
    private val labelWhitespace = Regex("\\s+")

    val knownPackages = setOf(
        "com.github.kr328.clash",
        "com.github.kr328.clash.premium",
        "com.github.metacubex.clash.meta",
        "com.github.metacubex.clash",
        "com.github.metacubex.clash.alpha",
        "com.nebula.karing",
        "com.nebula.clashmi",
        "com.v2ray.ang",
        "io.nekohasekai.sagernet",
        "io.nekohasekai.sfa",
        "moe.nb4a",
        "app.hiddify.com",
        "com.follow.clash",
        "com.follow.clash.dev",
    )
    private val knownLabels = setOf(
        "clash meta",
        "clash meta for android",
        "clash meta alpha",
        "clash for android",
        "cmfa",
        "flclash",
        "hiddify",
        "karing",
        "nekobox",
        "sagernet",
        "sing-box",
        "sing-box for android",
        "v2rayng",
        "clash mi",
        "clashmi",
        "clash verge",
        "clash verge rev",
        "clash for windows",
        "clashx",
    )

    fun matches(packageName: String, label: String): Boolean {
        if (packageName.trim().lowercase(java.util.Locale.ROOT) in knownPackages) return true
        val trimmed = label.trim()
        // Plain launcher names already have canonical spacing. Fall back to the platform regex
        // for non-ASCII, control characters and doubled spaces (Android and JVM differ here).
        val needsFold = trimmed.indices.any { i ->
            trimmed[i] !in ' '..'~' || (trimmed[i] == ' ' && i > 0 && trimmed[i - 1] == ' ')
        }
        val spaced = if (needsFold) trimmed.replace(labelWhitespace, " ") else trimmed
        return spaced.lowercase(java.util.Locale.ROOT) in knownLabels
    }
}
