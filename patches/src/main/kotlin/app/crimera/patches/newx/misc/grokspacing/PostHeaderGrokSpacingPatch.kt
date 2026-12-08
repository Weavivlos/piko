package app.crimera.patches.newx.misc.grokspacing

import app.crimera.patches.common.requireExactlyOne
import app.crimera.patches.newx.utils.Constants.COMPATIBILITY_NEW_X
import app.crimera.patches.newx.utils.unsupportedOnMount
import app.morphe.patcher.Fingerprint
import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.extensions.InstructionExtensions.instructions
import app.morphe.patcher.literal
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.patch.bytecodePatch
import app.morphe.patcher.resource.ResourceType
import app.morphe.patcher.resource.resourceId
import app.morphe.patcher.util.getReference
import com.android.tools.smali.dexlib2.AccessFlags
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.Method
import com.android.tools.smali.dexlib2.iface.instruction.FiveRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.Instruction
import com.android.tools.smali.dexlib2.iface.instruction.NarrowLiteralInstruction
import com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.RegisterRangeInstruction
import com.android.tools.smali.dexlib2.iface.instruction.ThreeRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.TwoRegisterInstruction
import com.android.tools.smali.dexlib2.iface.reference.FieldReference
import com.android.tools.smali.dexlib2.iface.reference.MethodReference
import com.android.tools.smali.dexlib2.iface.reference.StringReference

private const val MODIFIER = "Landroidx/compose/ui/Modifier;"
private const val FUNCTION0 = "Lkotlin/jvm/functions/Function0;"
private const val COMPOSER = "Landroidx/compose/runtime/Composer;"
private const val GROK_ICON = "ic_vector_grok_icon"
// Only the post header's Grok button logs this impression name (the other Grok-icon composable
// with the same parameter tail is the profile "Imagine" button). fork-tools/build.py probe checks it.
private const val HEADER_MARKER = "timeline_post"
// Space after the button, so it no longer touches ⋮ (dp; RTL-aware "end").
private const val END_PADDING_DP = 16f

/**
 * Weavivlos fork: puts space between the post header's Grok button and ⋮, so a tap meant for
 * ⋮ does not open Grok (the two used to touch: Grok x=874..956, ⋮ x=956..1080 on a 1080px screen).
 *
 * The button composable reads the Grok icon and takes (…, onClick: Function0, modifier: Modifier,
 * Composer, Int). Right after it copies its Modifier parameter into a local, that local becomes
 * `padding(end = 16.dp)` of itself. The parameter itself stays untouched: the composable's restart
 * lambda passes it back on every recomposition, and padding it there would add 16dp each time.
 *
 * `padding(start, top, end, bottom)` is obfuscated; it is the static (F,F,F,F,Modifier)Modifier in
 * foundation.layout that builds the four-float element with rtlAware = true (absolutePadding has
 * the same shape with false).
 */
@Suppress("unused")
val postHeaderGrokSpacingPatch =
    bytecodePatch(
        name = "NewX: Space the post header Grok button",
        description = "Adds space between the Grok button and the ⋮ menu button on posts, against mis-taps.",
    ) {
        unsupportedOnMount()
        compatibleWith(COMPATIBILITY_NEW_X)

        execute {
            val iconId = resourceId(ResourceType.DRAWABLE, GROK_ICON)
            val iconFields =
                Fingerprint(
                    name = "<clinit>",
                    returnType = "V",
                    parameters = emptyList(),
                    filters = listOf(literal(iconId)),
                ).matchAll().map { match ->
                    val literalIndex =
                        requireExactlyOne("NewX $GROK_ICON literal in ${match.originalMethod}", match.instructionMatches).index
                    val store =
                        requireExactlyOne(
                            "NewX $GROK_ICON field store in ${match.originalMethod}",
                            match.method.instructions.drop(literalIndex + 1).take(4)
                                .filter { it.opcode == Opcode.SPUT_OBJECT },
                        )
                    store.getReference<FieldReference>()?.toString()
                        ?: throw PatchException("NewX $GROK_ICON field store has no field: $store")
                }.distinct()
            val iconField = requireExactlyOne("NewX $GROK_ICON icon field", iconFields)

            val button =
                requireExactlyOne(
                    "NewX post header Grok button",
                    Fingerprint(
                        returnType = "V",
                        custom = { method, _ ->
                            method.parameterTypes.map { it.toString() }.takeLast(4) ==
                                listOf(FUNCTION0, MODIFIER, COMPOSER, "I") &&
                                method.implementation?.instructions?.let { code ->
                                    code.any { it.opcode == Opcode.SGET_OBJECT && it.getReference<FieldReference>()?.toString() == iconField } &&
                                        code.any { it.opcode == Opcode.CONST_STRING && it.getReference<StringReference>()?.string == HEADER_MARKER }
                                } == true
                        },
                    ).matchAll(),
                ).method

            val padding =
                requireExactlyOne(
                    "NewX Compose padding(start, top, end, bottom)",
                    Fingerprint(
                        returnType = MODIFIER,
                        parameters = listOf("F", "F", "F", "F", MODIFIER),
                        custom = { method, classDef ->
                            classDef.type.startsWith("Landroidx/compose/foundation/layout/") &&
                                AccessFlags.STATIC.isSet(method.accessFlags) &&
                                buildsRtlAwarePaddingElement(method)
                        },
                    ).matchAll(),
                ).originalMethod

            // Static composable: parameters start at registerCount - parameter words.
            val parameterTypes = button.parameterTypes.map { it.toString() }
            val registerCount = button.implementation!!.registerCount
            val parameterWords = parameterTypes.sumOf { if (it == "J" || it == "D") 2 else 1 }
            val firstParameter = registerCount - parameterWords
            val modifierParameter =
                firstParameter + parameterTypes.take(parameterTypes.size - 3).sumOf { if (it == "J" || it == "D") 2 else 1 }

            val code = button.instructions.toList()
            // The prologue copies parameters into locals; the Modifier copy is among its first moves.
            val copyIndex = code.indexOfFirst { instruction ->
                instruction.opcode in MOVE_OBJECT && (instruction as TwoRegisterInstruction).registerB == modifierParameter
            }
            if (copyIndex !in 0 until 12) {
                throw PatchException("NewX Grok button: no early copy of its Modifier parameter (index $copyIndex)")
            }
            val local = (code[copyIndex] as TwoRegisterInstruction).registerA
            if (local == modifierParameter) throw PatchException("NewX Grok button copies its Modifier onto itself")

            // Five consecutive scratch registers (<= v15 for const/4) untouched before the copy.
            val touched = code.subList(0, copyIndex + 1).flatMap(::registersOf).toSet() + local
            var scratch = -1
            for (base in 0..11) {
                if ((base until base + 5).none { it in touched || it >= firstParameter }) {
                    scratch = base
                    break
                }
            }
            if (scratch < 0) throw PatchException("NewX Grok button has no free scratch registers before its Modifier copy")
            val paddingReference =
                "${padding.definingClass}->${padding.name}(${padding.parameterTypes.joinToString("")})${padding.returnType}"

            button.addInstructions(
                copyIndex + 1,
                """
                    const/4 v$scratch, 0x0
                    const/4 v${scratch + 1}, 0x0
                    const/high16 v${scratch + 2}, ${"0x%08x".format(END_PADDING_DP.toRawBits())}
                    const/4 v${scratch + 3}, 0x0
                    move-object/from16 v${scratch + 4}, v$local
                    invoke-static/range {v$scratch .. v${scratch + 4}}, $paddingReference
                    move-result-object v$local
                """,
            )
        }
    }

private val MOVE_OBJECT = setOf(Opcode.MOVE_OBJECT, Opcode.MOVE_OBJECT_FROM16, Opcode.MOVE_OBJECT_16)

/** Body builds `Element(F, F, F, F, Z, Function1)` with Z = 1 (padding; absolutePadding passes 0). */
private fun buildsRtlAwarePaddingElement(method: Method): Boolean {
    val code = method.implementation?.instructions?.toList() ?: return false
    return code.withIndex().any { (index, instruction) ->
        if (instruction.opcode != Opcode.INVOKE_DIRECT_RANGE) return@any false
        val reference = instruction.getReference<MethodReference>() ?: return@any false
        if (reference.name != "<init>" ||
            reference.parameterTypes.map { it.toString() } != listOf("F", "F", "F", "F", "Z", "Lkotlin/jvm/functions/Function1;")
        ) return@any false
        val rtlRegister = (instruction as RegisterRangeInstruction).startRegister + 5
        // Walk back to the instruction that last wrote the rtlAware register.
        var cursor = index - 1
        while (cursor >= 0) {
            val previous = code[cursor]
            if (previous is OneRegisterInstruction && previous.registerA == rtlRegister) {
                return@any previous is NarrowLiteralInstruction && previous.narrowLiteral == 1
            }
            cursor--
        }
        false
    }
}

private fun registersOf(instruction: Instruction): List<Int> {
    val registers = mutableListOf<Int>()
    if (instruction is OneRegisterInstruction) registers += instruction.registerA
    if (instruction is TwoRegisterInstruction) registers += instruction.registerB
    if (instruction is ThreeRegisterInstruction) registers += instruction.registerC
    if (instruction is FiveRegisterInstruction) {
        registers += listOf(
            instruction.registerC, instruction.registerD, instruction.registerE, instruction.registerF, instruction.registerG,
        ).take(instruction.registerCount)
    }
    if (instruction is RegisterRangeInstruction) {
        registers += (instruction.startRegister until instruction.startRegister + instruction.registerCount)
    }
    return registers
}
