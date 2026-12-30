package com.parsiptv.app.auth

import android.content.Context
import android.util.Base64
import androidx.appcompat.app.AppCompatDelegate
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

data class AuthSession(
    val username: String,
    val displayName: String,
    val isAdmin: Boolean
)

data class RegisteredUser(
    val email: String,
    val displayName: String
)

sealed class AuthResult {
    data class Success(val session: AuthSession) : AuthResult()
    data class Error(val message: String) : AuthResult()
}

object AuthManager {

    private const val PREFS_NAME = "pars_iptv_auth_prefs"
    private const val KEY_USERS_JSON = "users_json"
    private const val KEY_REM_USER = "remembered_user"
    private const val KEY_REM_NAME = "remembered_name"
    private const val KEY_REM_ADMIN = "remembered_admin"
    private const val KEY_LIGHT_THEME = "is_light_theme"

    private const val ADMIN_USERNAME = "admin"
    private const val ADMIN_SALT = "PARS_IPTV_ADMIN_SALT_V3_2026"
    // Salted SHA-256 hex digest of admin password (no plaintext password stored)
    private const val ADMIN_PASSWORD_HASH_HEX = "f37d0cde1210c3850438a24d85a2a085d88ee68c698f719f2b338148e2919055"

    private val gmailRegex = Regex("^[a-zA-Z0-9._%+\\-]+@gmail\\.com$", RegexOption.IGNORE_CASE)

    @Volatile
    var currentSession: AuthSession? = null
        private set

    fun isCurrentUserAdmin(): Boolean = currentSession?.isAdmin == true

    fun isLightTheme(context: Context): Boolean =
        prefs(context).getBoolean(KEY_LIGHT_THEME, false)

    fun setLightTheme(context: Context, isLight: Boolean) {
        prefs(context).edit().putBoolean(KEY_LIGHT_THEME, isLight).apply()
        applyThemeMode(isLight)
    }

    fun applySavedTheme(context: Context) {
        applyThemeMode(isLightTheme(context))
    }

    private fun applyThemeMode(isLight: Boolean) {
        AppCompatDelegate.setDefaultNightMode(
            if (isLight) AppCompatDelegate.MODE_NIGHT_NO else AppCompatDelegate.MODE_NIGHT_YES
        )
    }

    fun loginAdmin(context: Context, username: String, password: String, remember: Boolean): AuthResult {
        val cleanUser = username.trim()
        if (!cleanUser.equals(ADMIN_USERNAME, ignoreCase = true)) {
            return AuthResult.Error("نام کاربری مدیر اشتباه است.")
        }
        val candidate = sha256Hex("$ADMIN_SALT:$password")
        if (!constantTimeEquals(candidate, ADMIN_PASSWORD_HASH_HEX)) {
            return AuthResult.Error("رمز عبور مدیر نادرست است.")
        }
        val session = AuthSession(ADMIN_USERNAME, "مدیر سیستم", isAdmin = true)
        currentSession = session
        saveRemembered(context, if (remember) session else null)
        return AuthResult.Success(session)
    }

    fun registerGmailUser(
        context: Context,
        displayName: String,
        gmail: String,
        password: String,
        confirmPassword: String
    ): AuthResult {
        val cleanName = displayName.trim()
        val cleanEmail = gmail.trim().lowercase()

        if (cleanName.length < 2) {
            return AuthResult.Error("لطفاً نام و نام خانوادگی خود را (حداقل ۲ حرف) وارد کنید.")
        }
        if (!gmailRegex.matches(cleanEmail)) {
            return AuthResult.Error("لطفاً یک آدرس جیمیل معتبر وارد کنید (مثلاً name@gmail.com).")
        }
        if (password.length < 6) {
            return AuthResult.Error("رمز عبور باید حداقل ۶ کاراکتر باشد.")
        }
        if (password != confirmPassword) {
            return AuthResult.Error("رمز عبور و تکرار آن یکسان نیستند.")
        }

        val arr = loadUsersArray(context)
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            if (obj.optString("email").equals(cleanEmail, ignoreCase = true)) {
                return AuthResult.Error("این جیمیل قبلاً ثبت شده است. از بخش «ورود کاربر» وارد شوید.")
            }
        }

        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val hash = pbkdf2(password, salt)

        val item = JSONObject().apply {
            put("email", cleanEmail)
            put("displayName", cleanName)
            put("salt", Base64.encodeToString(salt, Base64.NO_WRAP))
            put("hash", Base64.encodeToString(hash, Base64.NO_WRAP))
        }
        arr.put(item)
        prefs(context).edit().putString(KEY_USERS_JSON, arr.toString()).apply()

        val session = AuthSession(cleanEmail, cleanName, isAdmin = false)
        currentSession = session
        saveRemembered(context, null)
        return AuthResult.Success(session)
    }

    fun loginGmailUser(context: Context, gmail: String, password: String, remember: Boolean): AuthResult {
        val cleanEmail = gmail.trim().lowercase()
        if (!gmailRegex.matches(cleanEmail)) {
            return AuthResult.Error("لطفاً یک آدرس جیمیل معتبر (@gmail.com) وارد کنید.")
        }

        val arr = loadUsersArray(context)
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            if (obj.optString("email").equals(cleanEmail, ignoreCase = true)) {
                val salt = Base64.decode(obj.optString("salt"), Base64.NO_WRAP)
                val expected = Base64.decode(obj.optString("hash"), Base64.NO_WRAP)
                val candidate = pbkdf2(password, salt)
                if (!MessageDigest.isEqual(candidate, expected)) {
                    return AuthResult.Error("رمز عبور نادرست است.")
                }
                val session = AuthSession(cleanEmail, obj.optString("displayName", cleanEmail), isAdmin = false)
                currentSession = session
                saveRemembered(context, if (remember) session else null)
                return AuthResult.Success(session)
            }
        }
        return AuthResult.Error("حساب کاربری با این جیمیل یافت نشد. ابتدا از بخش «ساخت حساب جیمیل» ثبت‌نام کنید.")
    }

    fun tryRestoreSession(context: Context): AuthSession? {
        currentSession?.let { return it }
        val p = prefs(context)
        val user = p.getString(KEY_REM_USER, null) ?: return null
        val isAdmin = p.getBoolean(KEY_REM_ADMIN, false)
        if (isAdmin && user.equals(ADMIN_USERNAME, ignoreCase = true)) {
            return AuthSession(ADMIN_USERNAME, "مدیر سیستم", isAdmin = true).also { currentSession = it }
        }
        val arr = loadUsersArray(context)
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            if (obj.optString("email").equals(user, ignoreCase = true)) {
                val name = obj.optString("displayName", p.getString(KEY_REM_NAME, user) ?: user)
                return AuthSession(user, name, isAdmin = false).also { currentSession = it }
            }
        }
        return null
    }

    fun lockAndClearSession(context: Context) {
        currentSession = null
        saveRemembered(context, null)
    }

    fun getRegisteredUsers(context: Context): List<RegisteredUser> {
        val list = mutableListOf<RegisteredUser>()
        val arr = loadUsersArray(context)
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            list.add(RegisteredUser(obj.optString("email"), obj.optString("displayName")))
        }
        return list
    }

    fun deleteUser(context: Context, email: String) {
        val arr = loadUsersArray(context)
        val updated = JSONArray()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            if (!obj.optString("email").equals(email, ignoreCase = true)) {
                updated.put(obj)
            }
        }
        prefs(context).edit().putString(KEY_USERS_JSON, updated.toString()).apply()
    }

    private fun saveRemembered(context: Context, session: AuthSession?) {
        val ed = prefs(context).edit()
        if (session == null) {
            ed.remove(KEY_REM_USER).remove(KEY_REM_NAME).remove(KEY_REM_ADMIN)
        } else {
            ed.putString(KEY_REM_USER, session.username)
                .putString(KEY_REM_NAME, session.displayName)
                .putBoolean(KEY_REM_ADMIN, session.isAdmin)
        }
        ed.apply()
    }

    private fun loadUsersArray(context: Context): JSONArray {
        val raw = prefs(context).getString(KEY_USERS_JSON, null) ?: return JSONArray()
        return try { JSONArray(raw) } catch (_: Exception) { JSONArray() }
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private fun pbkdf2(password: String, salt: ByteArray): ByteArray {
        val spec = PBEKeySpec(password.toCharArray(), salt, 100_000, 256)
        return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
    }

    private fun sha256Hex(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    private fun constantTimeEquals(a: String, b: String): Boolean {
        if (a.length != b.length) return false
        var diff = 0
        for (i in a.indices) diff = diff or (a[i].code xor b[i].code)
        return diff == 0
    }
}
