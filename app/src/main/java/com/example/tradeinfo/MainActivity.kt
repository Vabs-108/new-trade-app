package com.example.tradeinfo

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.credentials.CredentialManager
import androidx.credentials.CredentialManagerCallback
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.GetCredentialResponse
import androidx.credentials.exceptions.GetCredentialException
import com.google.android.libraries.identity.googleid.GetGoogleIdOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.GoogleAuthProvider
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration
import org.json.JSONObject

class MainActivity : Activity() {
    private lateinit var web: WebView
    private var reg: ListenerRegistration? = null
    @Volatile private var last = ""
    private val prefs get() = getSharedPreferences("trade", MODE_PRIVATE)
    private val auth get() = FirebaseAuth.getInstance()
    private val fs get() = FirebaseFirestore.getInstance()

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        web = WebView(this)
        web.setBackgroundColor(Color.parseColor("#0b1220"))
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        web.settings.textZoom = 100
        web.addJavascriptInterface(Bridge(), "Android")
        setContentView(web)
        web.loadUrl("file:///android_asset/index.html")
        if (auth.currentUser != null) startSync()
    }

    override fun onDestroy() {
        reg?.remove()
        super.onDestroy()
    }

    private fun js(code: String) = runOnUiThread { web.evaluateJavascript(code, null) }
    private fun toast(m: String) = runOnUiThread { Toast.makeText(this, m, Toast.LENGTH_LONG).show() }

    private fun startSync() {
        val u = auth.currentUser ?: return
        reg?.remove()
        var first = true
        reg = fs.collection("users").document(u.uid).addSnapshotListener { s, e ->
            if (e != null) { toast("Sync error: " + e.message); return@addSnapshotListener }
            if (s == null || s.metadata.hasPendingWrites()) return@addSnapshotListener
            val d = s.getString("data") ?: ""
            if (!first && d == last) return@addSnapshotListener
            last = d
            js("window.onCloud(" + JSONObject.quote(d) + "," + first + ")")
            first = false
        }
    }

    private fun doSignIn() {
        val option = GetGoogleIdOption.Builder()
            .setFilterByAuthorizedAccounts(false)
            .setServerClientId(getString(R.string.default_web_client_id))
            .build()
        val request = GetCredentialRequest.Builder().addCredentialOption(option).build()
        CredentialManager.create(this).getCredentialAsync(
            this, request, null, ContextCompat.getMainExecutor(this),
            object : CredentialManagerCallback<GetCredentialResponse, GetCredentialException> {
                override fun onResult(result: GetCredentialResponse) {
                    val c = result.credential
                    if (c is CustomCredential && c.type == GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL) {
                        val token = GoogleIdTokenCredential.createFrom(c.data).idToken
                        auth.signInWithCredential(GoogleAuthProvider.getCredential(token, null))
                            .addOnSuccessListener { startSync(); js("window.onUser()"); toast("Signed in. Sync is on.") }
                            .addOnFailureListener { toast("Sign-in failed: " + it.message) }
                    } else toast("Unexpected sign-in response")
                }
                override fun onError(e: GetCredentialException) { toast("Sign-in cancelled or failed: " + e.message) }
            })
    }

    inner class Bridge {
        @JavascriptInterface fun load(): String = prefs.getString("data", "") ?: ""

        @JavascriptInterface fun save(json: String) {
            prefs.edit().putString("data", json).apply()
            last = json
            val u = auth.currentUser
            if (u != null) fs.collection("users").document(u.uid)
                .set(mapOf("data" to json, "updated" to FieldValue.serverTimestamp()))
        }

        @JavascriptInterface fun saveLocal(json: String) { prefs.edit().putString("data", json).apply() }

        @JavascriptInterface fun user(): String {
            val u = auth.currentUser ?: return ""
            return JSONObject().put("name", u.displayName ?: "").put("email", u.email ?: "").toString()
        }

        @JavascriptInterface fun signIn() { runOnUiThread { doSignIn() } }

        @JavascriptInterface fun signOut() {
            auth.signOut(); reg?.remove(); reg = null
            js("window.onUser()"); toast("Signed out. Data stays on this phone.")
        }

        @JavascriptInterface fun share(text: String) {
            runOnUiThread {
                val i = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
                startActivity(Intent.createChooser(i, "Export data"))
            }
        }
    }
}
