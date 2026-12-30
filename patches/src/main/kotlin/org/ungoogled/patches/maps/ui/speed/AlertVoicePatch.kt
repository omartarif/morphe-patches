package org.ungoogled.patches.maps.ui.speed

import app.morphe.patcher.patch.resourcePatch
import org.w3c.dom.Element

/** What a text-to-speech engine's service answers to. */
private const val TTS_SERVICE = "android.intent.action.TTS_SERVICE"

/**
 * The alerts can be said out loud (Alert sound; org.ungoogled.ui.Voice) by the phone's text-to-speech engine, which
 * Android 11+ shows only to apps that declare an interest in it. Added unless Maps already does, for its own directions.
 */
internal val alertVoicePatch = resourcePatch(description = "Lets the alerts find the phone's text-to-speech engine.") {
    execute {
        document("AndroidManifest.xml").use { manifest ->
            val root = manifest.documentElement
            val queries = (0 until manifest.getElementsByTagName("queries").length)
                .map { manifest.getElementsByTagName("queries").item(it) as Element }
                .firstOrNull { it.parentNode == root }
                ?: manifest.createElement("queries").also { root.insertBefore(it, root.firstChild) }
            val actions = queries.getElementsByTagName("action")
            val declared = (0 until actions.length)
                .any { (actions.item(it) as Element).getAttribute("android:name") == TTS_SERVICE }
            if (!declared) {
                val intent = manifest.createElement("intent")
                intent.appendChild(manifest.createElement("action").apply { setAttribute("android:name", TTS_SERVICE) })
                queries.appendChild(intent)
            }
        }
    }
}
