package space.opsio.kidszone

import android.app.Activity
import android.app.ActivityManager
import android.app.KeyguardManager
import android.app.admin.DeviceAdminReceiver
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.media.AudioManager
import android.os.UserManager
import android.provider.MediaStore
import android.telecom.TelecomManager
import java.time.ZonedDateTime

private const val DIAL_EMERGENCY = "android.intent.action.DIAL_EMERGENCY"

class Owner : DeviceAdminReceiver()

data class Installed(val pkg: String, val label: String, val stamp: Long, val icon: Drawable)

class Device(private val app: Zone) {
    private val admin = ComponentName(app, Owner::class.java)
    private val policy = app.getSystemService(DevicePolicyManager::class.java)
    private val pm = app.packageManager
    var emergencyActive = false
        private set
    val dedicated get() = policy.isDeviceOwnerApp(app.packageName)
    val pinned get() = app.getSystemService(ActivityManager::class.java).lockTaskModeState ==
        ActivityManager.LOCK_TASK_MODE_PINNED
    val locked get() = app.getSystemService(ActivityManager::class.java).lockTaskModeState ==
        ActivityManager.LOCK_TASK_MODE_LOCKED

    @Suppress("DEPRECATION")
    fun stamp(pkg: String): Long? = try {
        pm.getPackageInfo(pkg, 0).firstInstallTime
    } catch (_: PackageManager.NameNotFoundException) {
        null
    }

    @Suppress("DEPRECATION")
    private fun launchable() = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
        .distinctBy { it.activityInfo.packageName }.filter { it.activityInfo.packageName != app.packageName }

    fun installed(): List<Installed> = launchable().mapNotNull {
        val pkg = it.activityInfo.packageName
        Installed(pkg, it.loadLabel(pm).toString(), stamp(pkg) ?: return@mapNotNull null, it.loadIcon(pm))
    }.sortedBy { it.label.lowercase() }

    /** The same apps for the family server, without loading icons. */
    fun names(): List<AppName> = launchable().mapNotNull {
        val pkg = it.activityInfo.packageName
        AppName(pkg, it.loadLabel(pm).toString().ifBlank { pkg }.take(200), stamp(pkg) ?: return@mapNotNull null)
    }

    fun label(pkg: String) = try {
        pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
    } catch (_: PackageManager.NameNotFoundException) {
        pkg
    }

    fun camera() = Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA).resolveActivity(pm)?.packageName

    fun restrict(profile: Profile?) {
        if (!dedicated) return
        val allowed = profile?.open(ZonedDateTime.now(), app.spentBy(profile)).orEmpty()
            .filter { stamp(it) == profile?.apps?.get(it) }
        policy.setLockTaskPackages(admin, (allowed + app.packageName).toTypedArray())
    }

    /** Applies a rule change during a session. An emergency call keeps its access until the child returns Home. */
    fun followRules(profile: Profile) {
        if (!emergencyOpen(profile)) restrict(profile)
    }

    /** Also recognises an emergency from the allowlist, because [emergencyActive] is lost when the process restarts. */
    fun emergencyOpen(profile: Profile?): Boolean {
        if (emergencyActive || !dedicated) return emergencyActive
        val phone = phonePackages() - profile?.apps?.keys.orEmpty()
        return policy.getLockTaskPackages(admin).any { it in phone }
    }

    fun stillAllowed(packages: Set<String>) =
        if (dedicated) policy.getLockTaskPackages(admin).filterTo(mutableSetOf()) { it in packages } else emptySet()

    private val homeComponent = ComponentName(app.packageName, app.packageName + ".Home")

    fun enableHome(enabled: Boolean) {
        val status = if (enabled) PackageManager.COMPONENT_ENABLED_STATE_ENABLED
            else PackageManager.COMPONENT_ENABLED_STATE_DISABLED
        if (pm.getComponentEnabledSetting(homeComponent) != status) {
            pm.setComponentEnabledSetting(homeComponent, status, PackageManager.DONT_KILL_APP)
        }
    }

    fun enter(activity: Activity, profile: Profile?) {
        prepare(profile)
        if (!locked) activity.startLockTask()
    }

    /** Everything a locked device needs except the lock itself. */
    fun prepare(profile: Profile?) {
        check(dedicated)
        emergencyActive = false
        restrict(profile)
        policy.setLockTaskFeatures(admin, DevicePolicyManager.LOCK_TASK_FEATURE_HOME or
            DevicePolicyManager.LOCK_TASK_FEATURE_BLOCK_ACTIVITY_START_IN_TASK)
        val home = IntentFilter(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_HOME)
            addCategory(Intent.CATEGORY_DEFAULT)
        }
        enableHome(true)
        policy.addPersistentPreferredActivity(admin, home, homeComponent)
        // Weekly times follow the clock. Automatic time stays as the parent left it, because Kids Zone trusts the
        // date once it is on, and turning it on here could make a clock that is already wrong look right.
        policy.addUserRestriction(admin, UserManager.DISALLOW_CONFIG_DATE_TIME)
        // Safe mode starts without Kids Zone. Only sessions block it, so a parent can still use it to rescue the device.
        policy.addUserRestriction(admin, UserManager.DISALLOW_SAFE_BOOT)
    }

    fun release() {
        if (!dedicated) return
        policy.clearPackagePersistentPreferredActivities(admin, app.packageName)
        enableHome(false)
        policy.setLockTaskPackages(admin, emptyArray())
        policy.setLockTaskFeatures(admin, DevicePolicyManager.LOCK_TASK_FEATURE_NONE)
        policy.clearUserRestriction(admin, UserManager.DISALLOW_CONFIG_DATE_TIME)
        policy.clearUserRestriction(admin, UserManager.DISALLOW_SAFE_BOOT)
    }

    @Suppress("DEPRECATION")
    private fun emergencyDialer(intent: Intent) = pm.queryIntentActivities(intent, PackageManager.MATCH_SYSTEM_ONLY)
        .firstOrNull { it.activityInfo.exported }?.activityInfo

    /** The emergency dialer and the phone app. The call screen usually belongs to the phone app. */
    fun phonePackages(): Set<String> {
        val telecom = app.getSystemService(TelecomManager::class.java)
        return setOfNotNull(emergencyDialer(Intent(DIAL_EMERGENCY))?.packageName,
            telecom?.defaultDialerPackage, telecom?.systemDialerPackage)
    }

    /**
     * Android's own lock screen is showing. Locking the device then hides it, but the Home key stops working until
     * the device is unlocked, so a child could not leave an app.
     */
    val screenLocked get() = app.getSystemService(KeyguardManager::class.java).isKeyguardLocked

    /** Any phone call. Locking the device would hide its call screen. */
    val inCall get() = app.getSystemService(AudioManager::class.java).mode == AudioManager.MODE_IN_CALL

    fun returnedHome() {
        if (!dedicated) emergencyActive = false
    }

    fun emergency(activity: Activity) {
        val intent = Intent(DIAL_EMERGENCY)
        val dialer = emergencyDialer(intent) ?: throw android.content.ActivityNotFoundException()
        intent.setClassName(dialer.packageName, dialer.name)
        val previous = if (dedicated && locked) policy.getLockTaskPackages(admin) else null
        if (previous != null) {
            policy.setLockTaskPackages(admin, (phonePackages() + app.packageName).toTypedArray())
        }
        try {
            activity.startActivity(intent)
            emergencyActive = true
        } catch (e: RuntimeException) {
            if (previous != null) policy.setLockTaskPackages(admin, previous)
            throw e
        }
    }
}
