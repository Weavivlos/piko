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
private const val FUNCTION1 = "Lkotlin/jvm/functions/Function1;"
private const val COMPOSER = "Landroidx/compose/runtime/Composer;"
private const val GROK_ICON = "ic_vector_grok_icon"
// Only the post header's Grok button logs this impression name (the other Grok-icon composable
// with the same parameter tail is the profile "Imagine" button). fork-tools/build.py probe checks it.
private const val HEADER_MARKER = "timeline_post"
// How far the button moves toward the start, away from ⋮ (dp; negative x = left in LTR).
private const val SHIFT_DP = -16f

/**
 * Weavivlos fork: separates the post header's Grok button from ⋮, so a tap meant for ⋮ does not
 * open Grok (their touch areas touched: Grok x=874..956, ⋮ x=956..1080 on a 1080px screen).
 *
 * The button composable reads the Grok icon and takes (…, onClick: Function0, modifier: Modifier,
 * Composer, Int). Right after it copies its Modifier parameter into a local, that local becomes
 * `offset(x = -16.dp)` of itself: drawing and touch area move toward the start, layout does not
 * change, so a 16dp dead zone opens between Grok and ⋮.
 *
 * Not padding: padding(end) on this Modifier did not open a gap; X's post layout took the extra
 * width off the whole post column (Grok, ⋮ and the text all moved 45px left, gap unchanged at 24px;
 * measured with debug.layout on S25, 2026/12/9).
 * Never the parameter: the restart lambda at the end passes it back on every recomposition, so
 * changing it there would stack the shift each time.
 *
 * `offset(x, y)` is obfuscated; it is the static (Modifier,F,F)Modifier in foundation.layout whose
 * body builds the (F, F, Z, Function1) element with rtlAware = true (absoluteOffset passes false).
 */
@Suppress("unused")
val postHeaderGrokSpacingPatch =
    bytecodePatch(
        name = "NewX: Space the post header Grok button",
        description = "Moves the Grok button on posts away from the ⋮ menu button, against mis-taps.",
        // Off by default since 2026/12/10: on X 12.43 the offset shifted the whole post column
        // ~45px left (avatars cut at the screen edge, owner's report) and the Grok-⋮ gap did not
        // change — the same failure as the padding attempt. Kept for a later re-try; enable with -e.
        default = false,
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

            val offset =
                requireExactlyOne(
                    "NewX Compose offset(x, y)",
                    Fingerprint(
                        returnType = MODIFIER,
                        parameters = listOf(MODIFIER, "F", "F"),
                        custom = { method, classDef ->
                            classDef.type.startsWith("Landroidx/compose/foundation/layout/") &&
                                AccessFlags.STATIC.isSet(method.accessFlags) &&
                                buildsRtlAwareElement(method, listOf("F", "F", "Z", FUNCTION1), rtlArgument = 2)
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

            // Three consecutive scratch registers (<= v15 for const/4) untouched before the copy.
            val touched = code.subList(0, copyIndex + 1).flatMap(::registersOf).toSet() + local
            var scratch = -1
            for (base in 0..13) {
                if ((base until base + 3).none { it in touched || it >= firstParameter }) {
                    scratch = base
                    break
                }
            }
            if (scratch < 0) throw PatchException("NewX Grok button has no free scratch registers before its Modifier copy")
            val offsetReference =
                "${offset.definingClass}->${offset.name}(${offset.parameterTypes.joinToString("")})${offset.returnType}"

            button.addInstructions(
                copyIndex + 1,
                """
                    move-object/from16 v$scratch, v$local
                    const/high16 v${scratch + 1}, ${"0x%08x".format(SHIFT_DP.toRawBits())}
                    const/4 v${scratch + 2}, 0x0
                    invoke-static/range {v$scratch .. v${scratch + 2}}, $offsetReference
                    move-result-object v$local
                """,
            )
        }
    }

private val MOVE_OBJECT = setOf(Opcode.MOVE_OBJECT, Opcode.MOVE_OBJECT_FROM16, Opcode.MOVE_OBJECT_16)

/**
 * Body builds `Element(<elementParameters>)` whose rtlAware argument (index [rtlArgument], not
 * counting `this`) is the literal 1. Tells offset/padding from absoluteOffset/absolutePadding.
 */
private fun buildsRtlAwareElement(method: Method, elementParameters: List<String>, rtlArgument: Int): Boolean {
    val code = method.implementation?.instructions?.toList() ?: return false
    return code.withIndex().any { (index, instruction) ->
        if (instruction.opcode != Opcode.INVOKE_DIRECT && instruction.opcode != Opcode.INVOKE_DIRECT_RANGE) return@any false
        val reference = instruction.getReference<MethodReference>() ?: return@any false
        if (reference.name != "<init>" || reference.parameterTypes.map { it.toString() } != elementParameters) return@any false
        // Argument registers including `this`; every element parameter here is one word wide.
        val arguments = when (instruction) {
            is RegisterRangeInstruction -> (instruction.startRegister until instruction.startRegister + instruction.registerCount).toList()
            is FiveRegisterInstruction -> listOf(
                instruction.registerC, instruction.registerD, instruction.registerE, instruction.registerF, instruction.registerG,
            ).take(instruction.registerCount)
            else -> return@any false
        }
        val rtlRegister = arguments.getOrNull(1 + rtlArgument) ?: return@any false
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
