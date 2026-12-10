package app.crimera.patches.newx.misc.grokmenu

import app.crimera.patches.common.requireExactlyOne
import app.crimera.patches.newx.misc.postoptions.newXPostOption
import app.crimera.patches.newx.utils.Constants.COMPATIBILITY_NEW_X
import app.crimera.patches.newx.utils.unsupportedOnMount
import app.morphe.patcher.Fingerprint
import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.extensions.InstructionExtensions.instructions
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.patch.bytecodePatch
import app.morphe.patcher.string
import app.morphe.patcher.util.getReference
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.instruction.FiveRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.Instruction
import com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.RegisterRangeInstruction
import com.android.tools.smali.dexlib2.iface.instruction.TwoRegisterInstruction
import com.android.tools.smali.dexlib2.iface.reference.FieldReference
import com.android.tools.smali.dexlib2.iface.reference.StringReference

private const val GROK_ICON = "ic_vector_grok_icon"
// The post model's flag that makes X draw the header Grok button (GraphQL grok_analysis_button).
// fork-tools/build.py probe checks the label.
private const val GROK_FLAG_LABEL = ", isGrokAnalysisButtonEnabled="
private const val GROK_OPTION = "Lapp/morphe/extension/newx/grok/GrokPostOption;"
// PostActionType carrier; must match GrokPostOption.CARRIER (fork-tools/build.py probe checks it).
private const val GROK_CARRIER = "SendToGrokBot"

private object GrokFlagModelFingerprint : Fingerprint(
    definingClass = "Lcom/x/models/",
    name = "toString",
    returnType = "Ljava/lang/String;",
    parameters = emptyList(),
    filters = listOf(string(GROK_FLAG_LABEL)),
)

/**
 * The field printed after [GROK_FLAG_LABEL] in the model's toString. 12.43 passes label and value to
 * a helper together (`w(sb, Long, ", isGrokAnalysisButtonEnabled=", Boolean, ", isConversationMuted=")`),
 * so the value is the call argument right after the label's register, loaded by the last iget before
 * the call; when the label goes into its own append call, it is the next iget after that call.
 */
private fun grokFlagField(code: List<Instruction>): FieldReference {
    val labelIndex = code.indexOfFirst {
        it.opcode == Opcode.CONST_STRING && it.getReference<StringReference>()?.string == GROK_FLAG_LABEL
    }
    if (labelIndex < 0) throw PatchException("NewX Grok flag label not in toString")
    val labelRegister = (code[labelIndex] as OneRegisterInstruction).registerA
    val callIndex = (labelIndex + 1 until code.size).firstOrNull { labelRegister in argumentsOf(code[it]) }
        ?: throw PatchException("NewX Grok flag label is never passed on")
    val arguments = argumentsOf(code[callIndex])
    val valueRegister = arguments.getOrNull(arguments.indexOf(labelRegister) + 1)
    fun isRead(instruction: Instruction) =
        instruction.opcode == Opcode.IGET_OBJECT || instruction.opcode == Opcode.IGET_BOOLEAN
    val read = if (valueRegister != null) {
        code.subList(labelIndex, callIndex).lastOrNull {
            isRead(it) && (it as TwoRegisterInstruction).registerA == valueRegister
        }
    } else {
        code.drop(callIndex + 1).firstOrNull(::isRead)
    } ?: throw PatchException("NewX Grok flag value read not found after the label")
    return read.getReference<FieldReference>() ?: throw PatchException("NewX Grok flag read has no field")
}

private fun argumentsOf(instruction: Instruction): List<Int> = when (instruction) {
    is RegisterRangeInstruction ->
        (instruction.startRegister until instruction.startRegister + instruction.registerCount).toList()
    is FiveRegisterInstruction -> listOf(
        instruction.registerC, instruction.registerD, instruction.registerE, instruction.registerF, instruction.registerG,
    ).take(instruction.registerCount)
    else -> emptyList()
}

/**
 * Weavivlos fork: the post header Grok button sat right beside ⋮ and caught taps meant for ⋮.
 * This hides it and offers the same thing as "Ask Grok" in the ⋮ menu.
 *
 * Hiding: every read of the post model's isGrokAnalysisButtonEnabled flag yields false, so X draws
 * each post as it draws the posts the server gives no Grok button — its own layout, nothing moved.
 * Not the header composable: changing its Modifier shifted the whole post column (2026/12/9-10),
 * and returning at its entry left the timeline with no posts at all (12.43, 2026/12/10).
 */
@Suppress("unused")
val postHeaderGrokMenuPatch =
    bytecodePatch(
        name = "NewX: Move the post header Grok button to the post menu",
        description = "Hides the Grok button next to ⋮ on posts and adds \"Ask Grok\" to the ⋮ menu.",
    ) {
        unsupportedOnMount()
        compatibleWith(COMPATIBILITY_NEW_X)

        newXPostOption(
            handlerDescriptor = GROK_OPTION,
            actionName = GROK_CARRIER,
            iconResourceName = GROK_ICON,
            order = 260,
        )

        execute {
            val model = requireExactlyOne("NewX post Grok flag model", GrokFlagModelFingerprint.matchAll())
            val flag = grokFlagField(model.method.instructions.toList())
            // 12.41 had Z; 12.43 has a nullable java.lang.Boolean (null = the server sent nothing).
            val boxed = when (flag.type) {
                "Z" -> false
                "Ljava/lang/Boolean;" -> true
                else -> throw PatchException("NewX Grok flag is not a boolean: $flag")
            }
            val flagRef = flag.toString()
            val readOpcode = if (boxed) Opcode.IGET_OBJECT else Opcode.IGET_BOOLEAN

            fun readsFlag(instruction: Instruction) =
                instruction.opcode == readOpcode &&
                    instruction.getReference<FieldReference>()?.toString() == flagRef

            val readers = mutableListOf<String>()
            classDefForEach { classDef ->
                if (classDef.methods.any { m -> m.implementation?.instructions?.any(::readsFlag) == true }) {
                    readers += classDef.type
                }
            }
            if (readers.isEmpty()) throw PatchException("NewX Grok flag $flagRef is never read")

            var patched = 0
            for (type in readers) {
                for (method in mutableClassDefBy(type).methods) {
                    val indices = method.implementation?.instructions?.withIndex()
                        ?.filter { (_, instruction) -> readsFlag(instruction) }?.map { it.index } ?: continue
                    // Right after each read, the read register becomes false (iget's vA is <= v15).
                    for (index in indices.sortedDescending()) {
                        val register = (method.instructions[index] as TwoRegisterInstruction).registerA
                        method.addInstructions(
                            index + 1,
                            if (boxed) "sget-object v$register, Ljava/lang/Boolean;->FALSE:Ljava/lang/Boolean;"
                            else "const/4 v$register, 0x0",
                        )
                        patched++
                    }
                }
            }
            if (patched == 0) throw PatchException("NewX Grok flag reads were found but none patched")
        }
    }
