package com.wmods.wppenhacer.xposed.features.privacy

import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import com.highcapable.yukihookapi.extension.kavaref.hook
import com.wmods.wppenhacer.xposed.core.Feature
import com.wmods.wppenhacer.xposed.core.WppCore
import com.wmods.wppenhacer.xposed.core.devkit.Unobfuscator
import org.json.JSONObject
import java.lang.reflect.Method
import java.lang.reflect.Modifier

/**
 * "Always Typing" — keeps showing the "typing..." indicator to contacts the user
 * picked (per-contact toggle in Custom Privacy -> Always Typing).
 *
 * The composing presence is sent through the same WhatsApp method used by the
 * Ghost Mode hook (HandleMeComposing/sendComposing, type 0 = composing).
 * The manager instance is captured passively: from sendComposing calls and,
 * when it is an instance method, from the declaring class constructors.
 * A periodic task then re-sends composing (type 0) for every enabled contact.
 *
 * Note: this is an unofficial feature that repeatedly sends presence packets,
 * it carries a higher risk of account restrictions. See README.
 */
class AlwaysTyping(
    loader: ClassLoader,
    preferences: SharedPreferences
) : Feature(loader, preferences) {

    companion object {
        private const val PRIVACY_SUFFIX = "_privacy"
        private const val INTERVAL_MS = 25_000L
        private const val TYPE_COMPOSING = 0

        @Volatile
        private var composingInstance: Any? = null

        @Volatile
        private var composingMethod: Method? = null
    }

    @Throws(Throwable::class)
    override fun doHook() {
        val method: Method = Unobfuscator.loadGhostModeMethod(classLoader)
        composingMethod = method
        logDebug(Unobfuscator.getMethodDescriptor(method))

        // Capture the composing manager instance whenever WhatsApp sends presence
        method.hook {
            before {
                if (Modifier.isStatic(method.modifiers)) return@before
                if (composingInstance == null) composingInstance = instance
            }
        }

        if (!Modifier.isStatic(method.modifiers)) {
            try {
                for (ctor in method.declaringClass.declaredConstructors) {
                    ctor.hook {
                        after {
                            if (composingInstance == null) composingInstance = instance
                        }
                    }
                }
            } catch (e: Throwable) {
                logDebug("AlwaysTyping: constructor capture failed: $e")
            }
        }

        val handler = Handler(Looper.getMainLooper())
        val task = object : Runnable {
            override fun run() {
                try {
                    sendComposingToSelected()
                } catch (e: Throwable) {
                    logDebug("AlwaysTyping: tick failed: $e")
                }
                handler.postDelayed(this, INTERVAL_MS)
            }
        }
        handler.postDelayed(task, INTERVAL_MS)
    }

    private fun sendComposingToSelected() {
        val method = composingMethod ?: return
        val instance = if (Modifier.isStatic(method.modifiers)) null else composingInstance
        val types = method.parameterTypes
        val intIndex = types.indexOfFirst { it == Int::class.javaPrimitiveType }
        if (intIndex < 0) return

        val rawJids = selectedJids()
        for (raw in rawJids) {
            val jid = WppCore.createUserJid(raw) ?: continue
            try {
                if (instance == null) {
                    if (intIndex == 0) method.invoke(null, TYPE_COMPOSING, jid)
                    else method.invoke(null, jid, TYPE_COMPOSING)
                } else {
                    if (intIndex == 0) method.invoke(instance, TYPE_COMPOSING, jid)
                    else method.invoke(instance, jid, TYPE_COMPOSING)
                }
            } catch (e: Throwable) {
                logDebug("AlwaysTyping: send failed for $raw: $e")
            }
        }
    }

    private fun selectedJids(): List<String> {
        val prefs = WppCore.getPrivPrefs()
        val result = mutableListOf<String>()
        for ((key, value) in prefs.all) {
            if (!key.endsWith(PRIVACY_SUFFIX)) continue
            val json = runCatching { JSONObject(value?.toString() ?: "{}") }.getOrNull() ?: continue
            if (json.optBoolean("AlwaysTyping")) {
                val jid = key.removeSuffix(PRIVACY_SUFFIX)
                if (jid.isNotEmpty() && (jid.endsWith("@s.whatsapp.net") || jid.endsWith("@lid"))) {
                    result.add(jid)
                }
            }
        }
        return result
    }

    override fun getPluginName(): String {
        return "Always Typing"
    }
}
