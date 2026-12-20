package app.morphe.patches.mapsautomotive

import app.morphe.patcher.extensions.InstructionExtensions.replaceInstruction
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.patch.bytecodePatch
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.builder.BuilderInstruction
import com.android.tools.smali.dexlib2.builder.instruction.BuilderInstruction35c
import com.android.tools.smali.dexlib2.builder.instruction.BuilderInstruction3rc
import com.android.tools.smali.dexlib2.iface.Method
import com.android.tools.smali.dexlib2.iface.instruction.FiveRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.Instruction
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.instruction.RegisterRangeInstruction
import com.android.tools.smali.dexlib2.iface.reference.MethodReference
import com.android.tools.smali.dexlib2.immutable.reference.ImmutableMethodReference
import java.util.logging.Logger

// Fork addition for the Chery Omoda (3 GB head unit). With Maps, music, the voice engine and the factory services
// open, the head unit runs out of memory and starts dropping app code and re-reading it from storage (the stutter).
// Maps sizes its caches (map tiles, images) from what Android reports about the device. This patch passes Maps'
// calls of ActivityManager.isLowRamDevice / getMemoryClass / getLargeMemoryClass through LowMemory.java, which
// reports a low-memory device and a smaller memory class while the feature is on, so Maps keeps smaller caches.
// Every call site in Maps' own code is replaced one for one (invoke-virtual -> invoke-static with the same
// registers: the ActivityManager becomes the first argument). Native code (the map renderer) is not affected.
// Experimental: off by default. It can be switched off in Report Maps, and safe mode switches it off after crashes.
// Required: at least one isLowRamDevice call, else the patch would do nothing and fails.

private const val LOW_MEMORY_CLASS = "Lapp/morphe/extension/mapsautomotive/patches/LowMemory;"
private const val ACTIVITY_MANAGER = "Landroid/app/ActivityManager;"
private const val EXTENSION_PREFIX = "Lapp/morphe/extension/"
private val lowMemoryLogger = Logger.getLogger("app.morphe.patches.mapsautomotive.LowMemoryPatch")

// ActivityManager method -> its return type (each has no parameters).
private val REDIRECTED = mapOf(
    "isLowRamDevice" to "Z",
    "getMemoryClass" to "I",
    "getLargeMemoryClass" to "I",
)

@Suppress("unused")
val lowMemoryPatch = bytecodePatch(
    name = "Low memory mode",
    description = "Experimental. Tells Maps the head unit is a low-memory device, so Maps keeps smaller caches " +
        "and leaves more memory for music and the system. Can be switched off in Report Maps.",
    default = false,
) {
    compatibleWith(compatibility)
    dependsOn(automotiveMicroGPatch)

    execute {
        for ((name, returnType) in REDIRECTED) {
            requireExtensionMethod(LOW_MEMORY_CLASS, name, listOf(ACTIVITY_MANAGER), returnType)
        }

        // Collect first, change afterwards (a class is made mutable only when it has a call to change).
        val sites = mutableListOf<Pair<Method, Int>>()
        classDefForEach { classDef ->
            if (classDef.type.startsWith(EXTENSION_PREFIX)) return@classDefForEach
            classDef.methods.forEach { method ->
                method.implementation?.instructions?.forEachIndexed { index, instruction ->
                    if (instruction.redirectedCall() != null) sites += method to index
                }
            }
        }
        val counts = sites.groupingBy { (method, index) ->
            method.implementation!!.instructions.elementAt(index).redirectedCall()!!.name
        }.eachCount()
        if ((counts["isLowRamDevice"] ?: 0) == 0) {
            throw PatchException("No ActivityManager.isLowRamDevice call in Maps: the patch would do nothing")
        }

        sites.groupBy({ it.first }, { it.second }).forEach { (original, indices) ->
            val method = mutableMethodOf(original)
            indices.forEach { index ->
                val call = method.implementation!!.instructions[index]
                val target = call.redirectedCall()!!
                method.replaceInstruction(index, staticCall(call, extensionReference(target.name, target.returnType)))
            }
        }
        lowMemoryLogger.info("Low memory mode: replaced ${sites.size} calls $counts")
        IncludedFeatures.features += "low_memory"
    }
}

/** The ActivityManager method an instruction calls, when it is one of [REDIRECTED] (a plain virtual call). */
private fun Instruction.redirectedCall(): MethodReference? {
    if (opcode != Opcode.INVOKE_VIRTUAL && opcode != Opcode.INVOKE_VIRTUAL_RANGE) return null
    val reference = (this as? ReferenceInstruction)?.reference as? MethodReference ?: return null
    if (reference.definingClass != ACTIVITY_MANAGER || reference.parameterTypes.isNotEmpty()) return null
    return reference.takeIf { REDIRECTED[it.name] == it.returnType }
}

private fun extensionReference(name: String, returnType: String) =
    ImmutableMethodReference(LOW_MEMORY_CLASS, name, listOf(ACTIVITY_MANAGER), returnType)

// The same registers, as a static call: the ActivityManager (the receiver) becomes the first argument.
private fun staticCall(call: Instruction, reference: MethodReference): BuilderInstruction = when (call) {
    is FiveRegisterInstruction -> BuilderInstruction35c(
        Opcode.INVOKE_STATIC, call.registerCount, call.registerC, call.registerD,
        call.registerE, call.registerF, call.registerG, reference,
    )
    is RegisterRangeInstruction -> BuilderInstruction3rc(
        Opcode.INVOKE_STATIC_RANGE, call.startRegister, call.registerCount, reference,
    )
    else -> throw PatchException("Unexpected call instruction ${call.opcode}")
}
