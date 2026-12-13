package com.github.gezimos.inkos.helper

import android.annotation.SuppressLint
import android.content.Context
import android.os.IBinder
import android.os.Parcel
import android.util.Log
import org.json.JSONObject
import java.io.File

/**
 * Android Auto profile switcher for Bigme phones: `default` (Bigme's per-app e-ink values) or a
 * car (its head unit's density plus the car-screen fixes).
 *
 * The profiles come from device/hibreak.toml; `device/phone apply` copies them to
 * files/android_auto_profiles.json. Each profile is a list of raw calls to Bigme's display policy
 * service: [package, transaction, value]. Nothing is remembered here: the current profile is
 * worked out from every app's live policy, the same way `device/phone check` does it.
 */
object AndroidAutoProfiles {

    class Profile(val name: String, val dpi: Int?, val set: List<Triple<String, Int, Int>>) {
        val label: String get() = if (dpi != null) "$name ($dpi)" else name
    }

    private const val TAG = "AAProfiles"
    const val DEFAULT = "default"
    private const val SERVICE = "xrz_display_policy_service"
    private const val DESCRIPTOR = "xrz.framework.manager.IDisplayPolicyManager"
    private const val TX_GET_POLICY = 1
    private const val PROFILES_FILE = "android_auto_profiles.json"

    /** The profiles, or null when device/phone hasn't installed any (or this isn't a Bigme). */
    fun load(context: Context): List<Profile>? = try {
        if (service() == null) null else {
            val arr = JSONObject(File(context.filesDir, PROFILES_FILE).readText()).getJSONArray("profiles")
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                val set = o.getJSONArray("set")
                Profile(
                    o.getString("name"),
                    if (o.isNull("dpi")) null else o.getInt("dpi"),
                    (0 until set.length()).map { j ->
                        val c = set.getJSONArray(j)
                        Triple(c.getString(0), c.getInt(1), c.getInt(2))
                    },
                )
            }.takeIf { it.isNotEmpty() }
        }
    } catch (e: Exception) {
        null
    }

    /** (profile every value matches, or the closest one; exact match). Blocking binder calls. */
    fun detect(profiles: List<Profile>): Pair<Profile, Boolean> {
        val policies = HashMap<String, Map<Int, Int>?>()
        fun current(pkg: String, tx: Int): Int? =
            policies.getOrPut(pkg) { readPolicy(pkg) }.let { it?.get(tx) ?: noPolicyValue(tx) }
        val (best, misses) = profiles.map { p ->
            p to p.set.count { (pkg, tx, value) -> current(pkg, tx) != value }
        }.sortedWith(compareBy({ it.second }, { it.first.name != DEFAULT })).first()
        return best to (misses == 0)
    }

    /** Switch to `profile`. Blocking binder calls. */
    fun apply(profile: Profile) {
        for ((pkg, tx, value) in profile.set) setValue(pkg, tx, value)
        Log.i(TAG, "Android Auto profile -> ${profile.name}")
    }

    // ---- Bigme's xrz_display_policy_service (no permission check; plain binder calls) ----------

    private fun setValue(pkg: String, tx: Int, value: Int) {
        val binder = service() ?: return
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        try {
            data.writeInterfaceToken(DESCRIPTOR)
            data.writeString(pkg)
            data.writeInt(value)
            binder.transact(tx, data, reply, 0)
            reply.readException()
        } catch (e: Exception) {
            Log.e(TAG, "set $pkg tx=$tx value=$value failed", e)
        } finally {
            data.recycle(); reply.recycle()
        }
    }

    /** getPolicyByPackage: {setter transaction -> current value}, or null if the app has no policy. */
    private fun readPolicy(pkg: String): Map<Int, Int>? {
        val binder = service() ?: return null
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            data.writeInterfaceToken(DESCRIPTOR)
            data.writeString(pkg)
            binder.transact(TX_GET_POLICY, data, reply, 0)
            reply.readException()
            if (reply.readInt() == 0) return null
            // Field order of xrz.framework.manager.DisplayPolicy.writeToParcel (firmware 3.1.6).
            reply.readString()                       // packageName
            reply.readInt()                          // immutable
            val dpi = reply.readInt()
            reply.readFloat()                        // appDpiScale
            // isDpiSetting, isRefreshSetting, refreshMode, refreshFrequency, isContrastSetting,
            // appContrast, appAnimFilter, appBleachMode, appBleachTextPlus, appBleachIconColor,
            // appBleachCoverColor, appBleachBgColor, appDarkLevel, appColorEnhance,
            // appBrightnessLevel, appAutoClean, appAntiFlicker, appColorMode, appAntiAlias,
            // appTextEnhance, appScrollFlip
            val f = IntArray(21) { reply.readInt() }
            // keyed by the setter transaction device/phone uses for each field
            mapOf(6 to dpi, 9 to f[2], 14 to f[7], 15 to f[8], 31 to f[15], 32 to f[16], 33 to f[17], 34 to f[19])
        } catch (e: Exception) {
            Log.e(TAG, "read $pkg failed", e)
            null
        } finally {
            data.recycle(); reply.recycle()
        }
    }

    /** What an app without a Bigme policy effectively has (same rule as device/phone). */
    private fun noPolicyValue(tx: Int): Int? = when (tx) {
        6 -> sysprop("ro.sf.lcd_density")
        34 -> sysprop("ro.vendor.xrz.default_text_enhance")
        else -> null
    }

    @SuppressLint("PrivateApi")
    private fun service(): IBinder? = try {
        Class.forName("android.os.ServiceManager")
            .getMethod("getService", String::class.java)
            .invoke(null, SERVICE) as? IBinder
    } catch (e: Exception) {
        null
    }

    @SuppressLint("PrivateApi")
    private fun sysprop(key: String): Int? = try {
        (Class.forName("android.os.SystemProperties")
            .getMethod("get", String::class.java)
            .invoke(null, key) as String).toIntOrNull()
    } catch (e: Exception) {
        null
    }
}
