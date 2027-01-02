package app.morphe.patches.mapsautomotive

import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.Method
import com.android.tools.smali.dexlib2.iface.instruction.FiveRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.Instruction
import com.android.tools.smali.dexlib2.iface.instruction.NarrowLiteralInstruction
import com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.instruction.RegisterRangeInstruction
import com.android.tools.smali.dexlib2.iface.instruction.ThreeRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.TwoRegisterInstruction
import com.android.tools.smali.dexlib2.iface.reference.FieldReference
import com.android.tools.smali.dexlib2.iface.reference.MethodReference
import com.android.tools.smali.dexlib2.iface.reference.StringReference
import com.android.tools.smali.dexlib2.iface.reference.TypeReference

// Fork: how Maps' protobuf classes describe their fields, read by "Traffic delay and trip bar" (from upstream's
// PhoneBatteryHooks.kt, whose own patch is left out here).

private fun Instruction.text() = ((this as? ReferenceInstruction)?.reference as? StringReference)?.string

private fun Instruction.invoked() = (this as? ReferenceInstruction)?.reference as? MethodReference

private fun Instruction.fieldOf() = (this as? ReferenceInstruction)?.reference as? FieldReference

private fun FieldReference.signature() = "$definingClass->$name:$type"

private fun Instruction.argumentRegisters(): List<Int> = when (this) {
    is FiveRegisterInstruction -> listOf(registerC, registerD, registerE, registerF, registerG).take(registerCount)
    is RegisterRangeInstruction -> (startRegister until startRegister + registerCount).toList()
    else -> emptyList()
}

private fun Instruction.typeOf() = ((this as? ReferenceInstruction)?.reference as? TypeReference)?.type

private val BRANCHES = setOf(
    Opcode.GOTO, Opcode.GOTO_16, Opcode.GOTO_32, Opcode.IF_EQ, Opcode.IF_NE, Opcode.IF_LT, Opcode.IF_GE, Opcode.IF_GT,
    Opcode.IF_LE, Opcode.IF_EQZ, Opcode.IF_NEZ, Opcode.IF_LTZ, Opcode.IF_GEZ, Opcode.IF_GTZ, Opcode.IF_LEZ,
    Opcode.PACKED_SWITCH, Opcode.SPARSE_SWITCH, Opcode.RETURN, Opcode.RETURN_VOID, Opcode.RETURN_WIDE,
    Opcode.RETURN_OBJECT, Opcode.THROW,
)
private val CONSTANTS = setOf(Opcode.CONST_4, Opcode.CONST_16, Opcode.CONST, Opcode.CONST_HIGH16)

private val FILLED_ARRAYS = setOf(Opcode.FILLED_NEW_ARRAY, Opcode.FILLED_NEW_ARRAY_RANGE)

private object ArrayValue

// The info string and objects in [method], if it builds a message info: straight-line code from a new Object[], filled
// by one instruction or element by element (its indices constants set there or before the method's first branch), to
// the constructor call.
internal fun messageInfo(method: Method): Pair<String, List<Any?>>? {
    val code = method.implementation?.instructions?.toList() ?: return null
    val build = code.indexOfFirst { instruction ->
        instruction.opcode == Opcode.INVOKE_DIRECT && instruction.invoked()?.let {
            it.name == "<init>" && it.parameterTypes.map { type -> type.toString() }.let { types ->
                types.size == 3 && types[1] == "Ljava/lang/String;" && types[2] == "[Ljava/lang/Object;"
            }
        } == true
    }
    if (build < 0) return null
    val newArray = (build - 1 downTo 0).firstOrNull {
        (code[it].opcode == Opcode.NEW_ARRAY || code[it].opcode in FILLED_ARRAYS) && code[it].typeOf() == "[Ljava/lang/Object;"
    } ?: return null
    val blockStart = (newArray - 1 downTo 0).firstOrNull { code[it].opcode in BRANCHES }?.plus(1) ?: 0
    val registers = HashMap<Int, Any?>()
    for (instruction in code) {
        if (instruction.opcode in BRANCHES) break
        if (instruction.opcode in CONSTANTS) {
            registers[(instruction as OneRegisterInstruction).registerA] = (instruction as NarrowLiteralInstruction).narrowLiteral
        }
    }
    val array = HashMap<Int, Any?>()
    var size = -1
    for (index in blockStart until build) {
        val instruction = code[index]
        when (instruction.opcode) {
            in CONSTANTS -> registers[(instruction as OneRegisterInstruction).registerA] = (instruction as NarrowLiteralInstruction).narrowLiteral
            Opcode.CONST_STRING, Opcode.CONST_STRING_JUMBO -> registers[(instruction as OneRegisterInstruction).registerA] = instruction.text()
            Opcode.NEW_ARRAY -> {
                if (index != newArray) return null
                size = registers[(instruction as TwoRegisterInstruction).registerB] as? Int ?: return null
                registers[instruction.registerA] = ArrayValue
            }
            in FILLED_ARRAYS -> {
                if (index != newArray) return null
                val elements = instruction.argumentRegisters()
                size = elements.size
                elements.forEachIndexed { position, register -> array[position] = registers[register] ?: return null }
            }
            Opcode.APUT_OBJECT -> {
                val aput = instruction as ThreeRegisterInstruction
                if (registers[aput.registerB] !== ArrayValue) return null
                val position = registers[aput.registerC] as? Int ?: return null
                array[position] = registers[aput.registerA] ?: return null
            }
            else -> if (instruction.opcode.setsRegister()) {
                val register = (instruction as OneRegisterInstruction).registerA
                registers[register] = when (instruction.opcode) {
                    Opcode.CONST_CLASS -> "class " + instruction.typeOf()
                    Opcode.SGET_OBJECT -> "field " + instruction.fieldOf()?.signature()
                    Opcode.MOVE_RESULT_OBJECT -> if (index == newArray + 1) ArrayValue else null
                    else -> null
                }
                if (instruction.opcode.setsWideRegister()) registers[register + 1] = null
            }
        }
    }
    val arguments = code[build].argumentRegisters()
    if (arguments.size != 4) return null
    val info = registers[arguments[2]] as? String ?: return null
    if (size < 0 || registers[arguments[3]] !== ArrayValue || array.keys != (0 until size).toSet()) return null
    return info to (0 until size).map { array[it] }
}
