package com.parsiptv.app

import android.content.Intent
import android.net.Uri
import android.content.res.ColorStateList
import android.os.Bundle
import android.view.View
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import com.google.android.material.button.MaterialButton
import com.parsiptv.app.auth.AuthManager
import com.parsiptv.app.auth.AuthResult
import com.parsiptv.app.databinding.ActivityLoginBinding

class LoginActivity : AppCompatActivity() {

    private lateinit var binding: ActivityLoginBinding
    private var pendingDeepLink: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        AuthManager.applySavedTheme(this)
        super.onCreate(savedInstanceState)

        extractSupportedDeepLink(intent?.data)?.let { pendingDeepLink = it }

        // If user previously chose "Remember me", skip lock screen directly
        if (AuthManager.tryRestoreSession(this) != null) {
            openMain()
            return
        }

        window.decorView.layoutDirection = View.LAYOUT_DIRECTION_RTL
        binding = ActivityLoginBinding.inflate(layoutInflater)
        setContentView(binding.root)

        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            view.updatePadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }

        binding.tabUserLogin.setOnClickListener { switchTab(0) }
        binding.tabUserRegister.setOnClickListener { switchTab(1) }
        binding.tabAdminLogin.setOnClickListener { switchTab(2) }

        binding.btnUserLogin.setOnClickListener {
            val res = AuthManager.loginGmailUser(
                this,
                binding.etLoginEmail.text?.toString().orEmpty(),
                binding.etLoginPassword.text?.toString().orEmpty(),
                binding.chkRememberUser.isChecked
            )
            handleAuthResult(res)
        }

        binding.btnUserRegister.setOnClickListener {
            val res = AuthManager.registerGmailUser(
                this,
                binding.etRegName.text?.toString().orEmpty(),
                binding.etRegEmail.text?.toString().orEmpty(),
                binding.etRegPassword.text?.toString().orEmpty(),
                binding.etRegConfirm.text?.toString().orEmpty()
            )
            handleAuthResult(res)
        }

        binding.btnAdminLogin.setOnClickListener {
            val res = AuthManager.loginAdmin(
                this,
                binding.etAdminUser.text?.toString().orEmpty(),
                binding.etAdminPassword.text?.toString().orEmpty(),
                binding.chkRememberAdmin.isChecked
            )
            handleAuthResult(res)
        }

        switchTab(0)
    }

    private fun switchTab(tab: Int) {
        binding.tvLoginError.visibility = View.GONE
        binding.panelUserLogin.visibility = if (tab == 0) View.VISIBLE else View.GONE
        binding.panelUserRegister.visibility = if (tab == 1) View.VISIBLE else View.GONE
        binding.panelAdminLogin.visibility = if (tab == 2) View.VISIBLE else View.GONE

        styleTab(binding.tabUserLogin, tab == 0)
        styleTab(binding.tabUserRegister, tab == 1)
        styleTab(binding.tabAdminLogin, tab == 2)
    }

    private fun styleTab(btn: MaterialButton, active: Boolean) {
        val activeBg = ContextCompat.getColor(this, R.color.accent_primary)
        val activeTxt = ContextCompat.getColor(this, R.color.on_accent)
        val idleBg = ContextCompat.getColor(this, R.color.surface_elevated)
        val idleTxt = ContextCompat.getColor(this, R.color.text_primary)
        val idleStroke = ContextCompat.getColor(this, R.color.divider_subtle)

        btn.backgroundTintList = ColorStateList.valueOf(if (active) activeBg else idleBg)
        btn.setTextColor(if (active) activeTxt else idleTxt)
        btn.strokeColor = ColorStateList.valueOf(if (active) activeBg else idleStroke)
    }

    private fun handleAuthResult(res: AuthResult) {
        when (res) {
            is AuthResult.Success -> openMain()
            is AuthResult.Error -> {
                binding.tvLoginError.text = res.message
                binding.tvLoginError.visibility = View.VISIBLE
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        extractSupportedDeepLink(intent.data)?.let { link ->
            pendingDeepLink = link
            if (AuthManager.currentSession != null || AuthManager.tryRestoreSession(this) != null) {
                openMain()
            }
        }
    }

    private fun extractSupportedDeepLink(uri: Uri?): String? {
        if (uri == null) return null
        val scheme = uri.scheme?.lowercase() ?: return null
        if (scheme == "parsiptv") return uri.toString()
        if ((scheme == "https" || scheme == "http") &&
            uri.host.equals("younesh-dev.github.io", ignoreCase = true) &&
            (uri.path?.startsWith("/PARS-IPTV/open", ignoreCase = true) == true)
        ) {
            return uri.toString()
        }
        return null
    }

    private fun openMain() {
        val next = Intent(this, MainActivity::class.java)
        if (!pendingDeepLink.isNullOrBlank()) {
            next.putExtra(MainActivity.EXTRA_DEEP_LINK, pendingDeepLink)
        }
        startActivity(next)
        finish()
    }
}
