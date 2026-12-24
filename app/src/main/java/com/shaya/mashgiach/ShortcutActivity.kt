package com.shaya.mashgiach

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.widget.Toast

/** Home-screen button for one restaurant: no screen, just sends and closes. */
class ShortcutActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val id = intent.getStringExtra("id")
        val p = id?.let { Store.place(this, it) }
        val ok = checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        if (p == null || !ok) {
            startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } else {
            val forced = intent.getStringExtra("action")
            val action = if (forced == "entry" || forced == "exit") forced else p.nextAction()
            val farOk = intent.getBooleanExtra("far_ok", false)
            if (farOk && !p.isInside()) { finish(); return }
            ScanService.start(this, p.id, action, farOk)
            Toast.makeText(this, (if (action == "entry") "כניסה ל" else "יציאה מ") + p.name + "…", Toast.LENGTH_SHORT).show()
        }
        finish()
    }
}
