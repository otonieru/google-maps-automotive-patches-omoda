package app.morphe.patches.mapsautomotive

import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.patch.BytecodePatchContext
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.patch.bytecodePatch
import app.morphe.patcher.patch.resourcePatch
import com.android.tools.smali.dexlib2.AccessFlags
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.Method
import com.android.tools.smali.dexlib2.iface.instruction.FiveRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.Instruction
import com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.instruction.RegisterRangeInstruction
import com.android.tools.smali.dexlib2.iface.reference.MethodReference
import com.android.tools.smali.dexlib2.iface.reference.StringReference
import java.util.logging.Logger

// Send to car, part 2: open a sent trip while Maps is in the background.
//
// Maps' Send to car push handler opens the trip at once only when Maps is in front or holds
// START_ACTIVITIES_FROM_BACKGROUND. That permission is system-only, so a re-signed Maps never has it, and
// Maps then only posts a notification. On head units whose launcher covers the notifications (Chery and
// others) the trip never shows. Android 10 also lets an app that may draw over other apps start a screen
// from the background, so:
//  - the manifest declares SYSTEM_ALERT_WINDOW (so "Display over other apps" can be allowed for Maps), and
//  - the handler's one permission check passes its boolean through SendToCarBackground.canStartFromBackground,
//    which also says yes when Maps may draw over other apps.
// Required: one handler, one literal in it, one (String)Z check on that literal; anything else fails the patch.

private const val SEND_TO_CAR_BACKGROUND_CLASS = "Lapp/morphe/extension/mapsautomotive/patches/SendToCarBackground;"
private const val BACKGROUND_START_PERMISSION = "android.permission.START_ACTIVITIES_FROM_BACKGROUND"
private const val OVERLAY_PERMISSION = "android.permission.SYSTEM_ALERT_WINDOW"
private const val BACKGROUND_EXTENSION_PREFIX = "Lapp/morphe/extension/"
private val sendToCarBackgroundLogger = Logger.getLogger("app.morphe.patches.mapsautomotive.SendToCarBackgroundPatch")

private val overlayPermissionPatch = resourcePatch {
    dependsOn(manifestPatch)
    execute {
        document("AndroidManifest.xml").use { document ->
            val manifest = document.documentElement
            if (manifest.directChildren("uses-permission").none { it.getAttribute("android:name") == OVERLAY_PERMISSION }) {
                val permission = document.createElement("uses-permission")
                permission.setAttribute("android:name", OVERLAY_PERMISSION)
                manifest.insertBefore(permission, manifest.directChildren("application").single())
                sendToCarBackgroundLogger.info("Declared $OVERLAY_PERMISSION so a sent trip can open from the background")
            }
        }
    }
}

@Suppress("unused")
val sendToCarBackgroundPatch = bytecodePatch(
    name = "Send to car in the background",
    description = "Opens a trip sent from the phone right away even when Maps is in the background, if Maps may " +
        "\"Display over other apps\" (Android 10+). Without it such a trip only posts a notification, which some " +
        "head units never show. Needs Send to car.",
    default = true,
) {
    compatibleWith(compatibility)
    dependsOn(sendToCarPatch, overlayPermissionPatch)

    execute {
        openSentTripsFromBackground()
    }
}

private fun Instruction.literal() = ((this as? ReferenceInstruction)?.reference as? StringReference)?.string

private fun Instruction.registers(): List<Int> = when (this) {
    is FiveRegisterInstruction -> listOf(registerC, registerD, registerE, registerF, registerG).take(registerCount)
    is RegisterRangeInstruction -> (startRegister until startRegister + registerCount).toList()
    else -> emptyList()
}

private fun Method.id() = "$definingClass->$name${parameterTypes.joinToString("", "(", ")")}$returnType"

private fun BytecodePatchContext.openSentTripsFromBackground() {
    requireExtensionMethod(SEND_TO_CAR_BACKGROUND_CLASS, "canStartFromBackground", listOf("Z"), "Z")

    // The Send to car push handler (the same one the Send to car patch logs): an instance (?, ?, Object)V
    // method of Maps' own code that checks START_ACTIVITIES_FROM_BACKGROUND.
    val handlers = mutableListOf<Method>()
    classDefForEach { classDef ->
        if (classDef.type.startsWith(BACKGROUND_EXTENSION_PREFIX)) return@classDefForEach
        classDef.methods.forEach { method ->
            val code = method.implementation?.instructions ?: return@forEach
            if (method.returnType == "V" && method.parameterTypes.size == 3 &&
                method.parameterTypes.last().toString() == "Ljava/lang/Object;" &&
                !AccessFlags.STATIC.isSet(method.accessFlags) &&
                code.any { it.literal() == BACKGROUND_START_PERMISSION }
            ) handlers += method
        }
    }
    val handler = handlers.singleOrNull()
        ?: throw PatchException("Expected one Send to car push handler, found ${handlers.map { it.id() }}")

    val mutable = mutableMethodOf(handler)
    val code = mutable.implementation!!.instructions
    val literals = code.indices.filter { code[it].literal() == BACKGROUND_START_PERMISSION }
    val literal = literals.singleOrNull()
        ?: throw PatchException("Expected one $BACKGROUND_START_PERMISSION in ${handler.id()}, found ${literals.size}")
    val literalRegister = (code[literal] as OneRegisterInstruction).registerA

    // The check: the first call after the literal that takes it and returns a boolean.
    val call = (literal + 1 until minOf(literal + 4, code.size)).firstOrNull { index ->
        val reference = (code[index] as? ReferenceInstruction)?.reference as? MethodReference ?: return@firstOrNull false
        reference.returnType == "Z" && reference.parameterTypes.map { it.toString() } == listOf("Ljava/lang/String;") &&
            literalRegister in code[index].registers()
    } ?: throw PatchException("No (String)Z permission check after $BACKGROUND_START_PERMISSION in ${handler.id()}")
    val result = code.getOrNull(call + 1)
    if (result?.opcode != Opcode.MOVE_RESULT) throw PatchException("Unexpected permission check result in ${handler.id()} at $call")
    val register = (result as OneRegisterInstruction).registerA
    // Inserted code before a branch target would be skipped by that branch.
    if (code.getOrNull(call + 2)?.location?.labels?.isNotEmpty() == true) {
        throw PatchException("The instruction after the permission check in ${handler.id()} is a branch target")
    }

    mutable.addInstructions(
        call + 2,
        """
            invoke-static/range { v$register .. v$register }, $SEND_TO_CAR_BACKGROUND_CLASS->canStartFromBackground(Z)Z
            move-result v$register
        """.trimIndent(),
    )
    sendToCarBackgroundLogger.info(
        "Send to car in the background: ${handler.id()} checks ${memberKey(code[call])} at $call; " +
            "v$register passes through SendToCarBackground.canStartFromBackground",
    )
}
