package app.morphe.patches.mapsautomotive

import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.extensions.InstructionExtensions.replaceInstruction
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.patch.bytecodePatch
import com.android.tools.smali.dexlib2.AccessFlags
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.ClassDef
import com.android.tools.smali.dexlib2.iface.Method
import com.android.tools.smali.dexlib2.iface.instruction.Instruction
import com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.reference.MethodReference
import com.android.tools.smali.dexlib2.iface.reference.StringReference
import java.util.logging.Logger

// Fork addition: offline maps that stay at 0%. Google refuses the request for an area's files when it names no country
// (HTTP 400, INVALID_ARGUMENT), and a head unit without a SIM, with a language without a region, gives Maps none. Where
// Maps finds none, the country of the car's time zone goes in (OfflineCountry.java). Found with 26.03.020003.E on the Omoda.
// One class of Maps (by "Failed to persist LegalInformation.") answers which country applies: a static method for the stored
// one, or the language's region without one, and one without parameters that waits for it a moment.

private const val OFFLINE_COUNTRY_CLASS = "Lapp/morphe/extension/mapsautomotive/patches/OfflineCountry;"
private const val LEGAL_COUNTRY = "Failed to persist LegalInformation."
private const val TEXT = "Ljava/lang/String;"
private const val LOCALE = "Ljava/util/Locale;"
private val offlineCountryLogger = Logger.getLogger("app.morphe.patches.mapsautomotive.OfflineCountryPatch")

@Suppress("unused")
val offlineCountryPatch = bytecodePatch(
    name = "Offline map downloads",
    description = "For offline maps that stay at 0%. When Maps finds no country (no SIM, a language without a region), " +
        "it gets the one of the car's time zone, which Google needs for offline maps.",
    default = true,
) {
    compatibleWith(compatibility)
    dependsOn(automotiveMicroGPatch)

    execute {
        requireExtensionMethod(OFFLINE_COUNTRY_CLASS, "country", listOf(TEXT), TEXT)
        val owners = mutableListOf<ClassDef>()
        classDefForEach { classDef -> if (classDef.methods.any { method -> method.code().any { it.text() == LEGAL_COUNTRY } }) owners += classDef }
        val owner = owners.singleOrNull() ?: throw PatchException("Expected one class with \"$LEGAL_COUNTRY\", found ${owners.map { it.type }}")
        val stored = owner.methods.filter { method ->
            AccessFlags.STATIC.isSet(method.accessFlags) && method.returnType == TEXT && method.parameterTypes.size == 1 &&
                method.code().any { it.call()?.let { call -> call.definingClass == LOCALE && call.name == "getCountry" } == true }
        }.singleOrNull() ?: throw PatchException("The stored country is not clear in ${owner.type}")
        val waited = owner.methods.filter {
            !AccessFlags.STATIC.isSet(it.accessFlags) && it.returnType == TEXT && it.parameterTypes.isEmpty() && it.implementation != null
        }.singleOrNull() ?: throw PatchException("The country is not clear in ${owner.type}")
        listOf(stored, waited).forEach { answer ->
            if (answer.code().count { it.opcode == Opcode.RETURN_OBJECT } != 1) throw PatchException("Unexpected $answer")
        }
        listOf(stored, waited).forEach { answer ->
            val method = mutableMethodOf(answer)
            val at = method.code().indexOfFirst { it.opcode == Opcode.RETURN_OBJECT }
            val register = (method.code()[at] as OneRegisterInstruction).registerA
            // In place of the return, which jumps may lead to, so they lead to the call.
            method.replaceInstruction(at, "invoke-static/range { v$register .. v$register }, $OFFLINE_COUNTRY_CLASS->country($TEXT)$TEXT")
            method.addInstructions(
                at + 1,
                """
                    move-result-object v$register
                    return-object v$register
                """.trimIndent(),
            )
        }
        offlineCountryLogger.info("Offline downloads: country ${stored.definingClass}->${stored.name}, ${waited.name}")
    }
}

private fun Method.code(): List<Instruction> = implementation?.instructions?.toList() ?: emptyList()
private fun Instruction.text() = ((this as? ReferenceInstruction)?.reference as? StringReference)?.string
private fun Instruction.call() = (this as? ReferenceInstruction)?.reference as? MethodReference
