package app.morphe.patches.mapsautomotive

import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.patch.BytecodePatchContext
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.patch.bytecodePatch
import com.android.tools.smali.dexlib2.AccessFlags
import com.android.tools.smali.dexlib2.iface.Method
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.reference.MethodReference
import java.util.logging.Logger

private const val HOLD_BEARING_CLASS = "Lapp/morphe/extension/mapsautomotive/patches/HoldBearingPatch;"
private const val LOCATION = "Landroid/location/Location;"
private val holdHeadingLogger = Logger.getLogger("app.morphe.patches.mapsautomotive.HoldHeadingPatch")

// android.location.Location getters that Maps' live-fix -> internal-location converter calls. In
// 26.03.020003.E that converter is the obfuscated static method nmw.b(Location); it is the only
// static method taking a single Location and reading this whole cluster, so this fingerprints it
// without relying on the obfuscated name (robust across rebuilds).
private val CONVERTER_CALLS = setOf(
    "getElapsedRealtimeNanos", "getProvider", "hasAccuracy",
    "hasBearing", "getBearing", "hasSpeed", "getSpeed",
)

@Suppress("unused")
val holdHeadingPatch = bytecodePatch(
    name = "Hold heading when stopped",
    description = "Keeps the map heading steady when the car is stationary by re-using the last GPS " +
        "course, for head units with no compass. Only affects speeds below ~5 km/h; normal driving is unchanged. " +
        "Uses the car's own speed when Maps may read it (asked once), so the map stops turning the moment the car stops.",
    default = true,
) {
    compatibleWith(compatibility)
    dependsOn(automotiveMicroGPatch)

    execute {
        val extension = classDefByOrNull(HOLD_BEARING_CLASS)
            ?: throw PatchException("Missing extension class $HOLD_BEARING_CLASS")
        if (extension.methods.none {
                it.name == "fix" && it.returnType == LOCATION &&
                    it.parameterTypes.map { type -> type.toString() } == listOf(LOCATION) &&
                    AccessFlags.STATIC.isSet(it.accessFlags) && AccessFlags.PUBLIC.isSet(it.accessFlags)
            }
        ) {
            throw PatchException("HoldBearingPatch lacks fix(Location)Location")
        }

        val converter = findLocationConverter()
        val method = mutableMethodOf(converter)
        // p0 is the single Location parameter; fix() mutates it in place (and returns it).
        method.addInstructions(
            0,
            """
                invoke-static { p0 }, $HOLD_BEARING_CLASS->fix($LOCATION)$LOCATION
                move-result-object p0
            """.trimIndent(),
        )
        holdHeadingLogger.info("Hold heading: hooked ${converter.definingClass}->${converter.name}")
    }
}

/** The one static method that turns an android.location.Location into Maps' internal location. */
private fun BytecodePatchContext.findLocationConverter(): Method {
    val found = mutableListOf<Method>()
    classDefForEach { classDef ->
        if (classDef.type.startsWith("Lapp/morphe/extension/")) return@classDefForEach
        classDef.methods.forEach { method ->
            if (!AccessFlags.STATIC.isSet(method.accessFlags)) return@forEach
            val implementation = method.implementation ?: return@forEach
            if (method.parameterTypes.map { it.toString() } != listOf(LOCATION)) return@forEach
            if (!method.returnType.startsWith("L")) return@forEach   // returns Maps' location object
            val locationCalls = implementation.instructions.mapNotNull { instruction ->
                val reference = (instruction as? ReferenceInstruction)?.reference as? MethodReference
                if (reference != null && reference.definingClass == LOCATION) reference.name else null
            }.toSet()
            if (locationCalls.containsAll(CONVERTER_CALLS)) found += method
        }
    }
    return found.singleOrNull()
        ?: throw PatchException(
            "Expected one location converter, found ${found.size}: " +
                found.joinToString { it.definingClass + "->" + it.name },
        )
}
