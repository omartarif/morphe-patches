package voicealerts.patches

import app.morphe.patcher.extensions.InstructionExtensions.addInstruction
import app.morphe.patcher.extensions.InstructionExtensions.addInstructionsWithLabels
import app.morphe.patcher.extensions.InstructionExtensions.getInstruction
import app.morphe.patcher.patch.ApkFileType
import app.morphe.patcher.patch.AppTarget
import app.morphe.patcher.patch.Compatibility
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.patch.bytecodePatch
import app.morphe.patcher.patch.resourcePatch
import app.morphe.patcher.util.smali.ExternalLabel
import com.android.tools.smali.dexlib2.AccessFlags
import org.w3c.dom.Element
import java.util.function.Supplier

/** bearinmind's Maps extension: the chimes, and the screen with the Waze & external data source page. */
private const val CHIME = "Lorg/ungoogled/ui/Chime;"
private const val SCREEN = "Lorg/ungoogled/ui/CustomizationActivity;"

private const val EXTENSION = "extensions/voicealerts.mpe"
private val EXTENSION_LOADER get() = object {}.javaClass.classLoader

/** What a text-to-speech engine's service answers to. */
private const val TTS_SERVICE = "android.intent.action.TTS_SERVICE"

/** Android 11+ shows the text-to-speech engine only to apps that declare an interest in it. */
private val speechEnginePatch = resourcePatch(description = "Lets Maps find the phone's text-to-speech engine.") {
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

/**
 * An add-on to bearinmind's Google Maps patches, applied together with them in one run from a source of its own, so
 * his updates arrive as they are. It names no Maps version: it touches only his extension's classes, never Maps'.
 */
@Suppress("unused")
val voiceAlertsPatch = bytecodePatch(
    name = "Voice alerts",
    description = "Says the camera or Waze alert ahead out loud, in English or Greek, after bearinmind's chime or " +
        "instead of it: \"Speed camera in 300 metres, limit 50\". An add-on: needs bearinmind's Google Maps patches " +
        "(Speed cameras, Waze alerts) selected in the same run. Set under Waze & external data source in Maps.",
    default = true,
) {
    compatibleWith(
        Compatibility(
            name = "Google Maps",
            packageName = "com.google.android.apps.maps",
            apkFileType = ApkFileType.APKM,
            targets = listOf(AppTarget(version = null)),
        ),
    )
    dependsOn(speechEnginePatch)
    // Not extendWith(String): that one is inline and built for Java 11, which dx does not take.
    extendWith(Supplier {
        EXTENSION_LOADER.getResourceAsStream(EXTENSION) ?: throw PatchException("$EXTENSION is not in the bundle")
    })

    // In finalize, after every patch of the run has executed: his extension is part of Maps by then, whichever of the
    // two sources went first.
    finalize {
        val chimes = mutableClassDefByOrNull(CHIME) ?: throw PatchException(
            "bearinmind's Google Maps patches are not in this run. Select them too, with Speed cameras or Waze alerts.",
        )
        listOf("camera", "alert").forEach { name ->
            val chime = chimes.methods.singleOrNull {
                it.name == name && it.parameterTypes.isEmpty() && it.returnType == "V" &&
                    AccessFlags.STATIC.isSet(it.accessFlags) && (it.implementation?.registerCount ?: 0) > 0
            } ?: throw PatchException("bearinmind's $name chime has changed: Voice alerts needs an update.")
            chime.addInstructionsWithLabels(
                0,
                """
                    invoke-static { }, Lvoicealerts/Voice;->$name()Z
                    move-result v0
                    if-eqz v0, :chime
                    return-void
                """,
                ExternalLabel("chime", chime.getInstruction(0)),
            )
        }
        // Without the page the alerts are still said, as they are set to begin with.
        mutableClassDefByOrNull(SCREEN)?.methods?.singleOrNull {
            it.name == "buildWazePage" && it.returnType == "V" && !AccessFlags.STATIC.isSet(it.accessFlags) &&
                it.parameterTypes.map(CharSequence::toString) == listOf("Landroid/widget/LinearLayout;")
        }?.addInstruction(
            0,
            "invoke-static/range { p0 .. p1 }, Lvoicealerts/Settings;->rows(Landroid/app/Activity;Landroid/widget/LinearLayout;)V",
        )
    }
}
