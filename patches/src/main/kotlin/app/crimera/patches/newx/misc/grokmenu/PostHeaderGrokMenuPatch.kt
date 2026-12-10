package app.crimera.patches.newx.misc.grokmenu

import app.crimera.patches.common.requireExactlyOne
import app.crimera.patches.newx.misc.postoptions.newXPostOption
import app.crimera.patches.newx.models.fieldForBooleanToStringLabel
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
import com.android.tools.smali.dexlib2.iface.instruction.TwoRegisterInstruction
import com.android.tools.smali.dexlib2.iface.reference.FieldReference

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
            val flag = requireExactlyOne("NewX post Grok flag model", GrokFlagModelFingerprint.matchAll())
                .fieldForBooleanToStringLabel(GROK_FLAG_LABEL)
            if (flag.type != "Z") throw PatchException("NewX Grok flag is not a boolean: $flag")
            val flagRef = flag.toString()

            fun readsFlag(instruction: com.android.tools.smali.dexlib2.iface.instruction.Instruction) =
                instruction.opcode == Opcode.IGET_BOOLEAN &&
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
                    // Right after each read, the read register becomes false (iget-boolean's vA is <= v15).
                    for (index in indices.sortedDescending()) {
                        val register = (method.instructions[index] as TwoRegisterInstruction).registerA
                        method.addInstructions(index + 1, "const/4 v$register, 0x0")
                        patched++
                    }
                }
            }
            if (patched == 0) throw PatchException("NewX Grok flag reads were found but none patched")
        }
    }
