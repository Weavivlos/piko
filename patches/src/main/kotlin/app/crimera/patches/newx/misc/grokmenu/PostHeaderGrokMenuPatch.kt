package app.crimera.patches.newx.misc.grokmenu

import app.crimera.patches.common.requireExactlyOne
import app.crimera.patches.newx.misc.postoptions.newXPostOption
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
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.reference.FieldReference
import com.android.tools.smali.dexlib2.iface.reference.StringReference

private const val MODIFIER = "Landroidx/compose/ui/Modifier;"
private const val FUNCTION0 = "Lkotlin/jvm/functions/Function0;"
private const val COMPOSER = "Landroidx/compose/runtime/Composer;"
private const val GROK_ICON = "ic_vector_grok_icon"
// Only the post header's Grok button logs this impression name (the other Grok-icon composable
// with the same parameter tail is the profile "Imagine" button). fork-tools/build.py probe checks it.
private const val HEADER_MARKER = "timeline_post"
private const val GROK_OPTION = "Lapp/morphe/extension/newx/grok/GrokPostOption;"
// PostActionType carrier; must match GrokPostOption.CARRIER (fork-tools/build.py probe checks it).
private const val GROK_CARRIER = "SendToGrokBot"

/**
 * Weavivlos fork: the post header Grok button sat right beside ⋮ and caught taps meant for ⋮.
 * This hides it and offers the same thing as "Ask Grok" in the ⋮ menu.
 *
 * Hiding: the header button composable (reads the Grok icon field, logs `timeline_post`, takes
 * (…, onClick: Function0, modifier: Modifier, Composer, Int)) returns at its entry and draws
 * nothing — the same as a post the server gives no Grok button. No Modifier is touched: in X's
 * post header any Modifier change is taken off the whole post column's width (padding and offset
 * both shifted the column ~45px left and cut avatars; see FORK.md, the Grok section).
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

            // Draw nothing: a composable that never touches its Composer is like one not called.
            button.addInstructions(0, "return-void")
        }
    }
