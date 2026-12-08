package com.boss.photobooth

import android.app.Application
import android.content.Context
import android.content.res.Configuration
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import java.util.Locale

/** เริ่มแอป: ตั้งภาษา (ค่าเริ่มต้นภาษาลาว) เปิดเว็บเซิร์ฟเวอร์ในมือถือ และตัวตรวจสัญญาณเน็ต */
class BoothApp : Application() {
    override fun onCreate() {
        super.onCreate()
        App.init(this)
        if (Prefs.lang(this).isEmpty()) App.setLanguage(this, "lo")
        else if (AppCompatDelegate.getApplicationLocales().isEmpty) App.applyLocale(Prefs.lang(this))
        LocalServer.ensure(this)
        NetMonitor.start(this)
        FaceIndex.init(this)
    }
}

object App {
    lateinit var ctx: Context
        private set

    fun init(c: Context) { ctx = c.applicationContext }

    fun setLanguage(c: Context, tag: String) {
        Prefs.setLang(c, tag)
        applyLocale(tag)
    }

    fun applyLocale(tag: String) =
        AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags(tag))

    /** ข้อความตามภาษาที่เลือกในแอป ใช้ได้จากทุก thread (บริการเบื้องหลัง, บันทึก, หน้าเว็บ) */
    fun s(id: Int, vararg args: Any): String {
        val res = localized().resources
        return if (args.isEmpty()) res.getString(id) else res.getString(id, *args)
    }

    @Volatile private var cached: Pair<String, Context>? = null

    private fun localized(): Context {
        val tag = Prefs.lang(ctx).ifEmpty { "lo" }
        cached?.let { if (it.first == tag) return it.second }
        val conf = Configuration(ctx.resources.configuration)
        conf.setLocale(Locale.forLanguageTag(tag))
        val c = ctx.createConfigurationContext(conf)
        cached = tag to c
        return c
    }
}
