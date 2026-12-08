package app.crimera.patches.newx.timeline.postfilter

import app.crimera.bytecode.insertHook
import app.crimera.bytecode.methodReference
import app.crimera.patches.common.requireExactlyOne
import app.crimera.patches.common.scopedMatchAll
import app.crimera.patches.newx.misc.postoptions.newXPostOption
import app.crimera.patches.newx.misc.postoptions.resolvePostOptionsStateConstructor
import app.crimera.patches.newx.settings.Categories
import app.crimera.patches.newx.settings.newXSettings
import app.crimera.patches.newx.timeline.NewXTimelineSuccessFingerprint
import app.crimera.patches.newx.timeline.newXTimelineFilterPatch
import app.crimera.patches.newx.utils.Constants.COMPATIBILITY_NEW_X
import app.crimera.patches.newx.utils.unsupportedOnMount
import app.crimera.patches.settings.customScreen
import app.crimera.patches.settings.settingStrings
import app.morphe.patcher.patch.bytecodePatch
import app.morphe.patcher.extensions.InstructionExtensions.instructions
import app.crimera.patches.newx.models.fieldForToStringLabel
import app.morphe.patcher.util.numberOfParameterRegisters
import app.morphe.patcher.util.p0Register
import com.android.tools.smali.dexlib2.Opcode

private const val OBJECT_DESCRIPTOR = "Ljava/lang/Object;"
private const val ACCOUNT_KEYWORD_FILTER_DESCRIPTOR =
    "Lapp/morphe/extension/newx/postfilter/AccountKeywordTimelineFilter;->" +
        "filter($OBJECT_DESCRIPTOR$OBJECT_DESCRIPTOR)$OBJECT_DESCRIPTOR"
private const val TIMELINE_HIDE_OPTION = "Lapp/morphe/extension/newx/postfilter/AccountTimelineHideOption;"
// PostActionType carrier; must match AccountTimelineHideOption.CARRIER (fork-tools/build.py probe checks it).
private const val TIMELINE_HIDE_CARRIER = "ReactWithVideo"

/**
 * Weavivlos fork: hides posts by a given account that contain given keywords
 * (e.g. @A: "foo", "bar" / @B: "baz"), unlike "Filter posts by keyword" which matches a phrase
 * against every post or every username. A rule without words hides every post, repost and quote
 * of the account; its replies to other accounts stay visible.
 *
 * Hook point: the URT timeline `Success(timelineType=…, timelineItems=…)` constructor, found by
 * its toString() literals rather than obfuscated names (see [NewXTimelineSuccessFingerprint]).
 * Parameter 1 is X's timeline-type enum (used to tell home/list/search from notifications,
 * profiles and conversations); parameter 2 is the item list, replaced with the filtered list.
 */
@Suppress("unused")
val accountKeywordFilterPatch =
    bytecodePatch(
        name = "NewX: Filter posts by account keyword",
        description =
            "Hides posts and reposts from specific accounts: all of them except replies to others, " +
                "or only those that contain specific words or phrases.",
    ) {
        unsupportedOnMount()
        compatibleWith(COMPATIBILITY_NEW_X)
        // The text/author bridges in NewXTimelineFilter come from the text model adapter;
        // the shared timeline filter patch provides the item-tree traversal.
        dependsOn(newXTimelineTextModelAdapterPatch, newXTimelineFilterPatch)

        newXSettings {
            category(Categories.CONTENT) {
                customScreen(
                    id = "newx.content.account_keyword_filtering",
                    strings = settingStrings("piko_newx_account_keyword_filtering"),
                    order = 401,
                    fragmentClassDescriptor =
                        "Lapp/morphe/extension/newx/postfilter/AccountKeywordFilterFragment;",
                    iconResourceName = "ic_vector_filter",
                )
            }
        }

        // "Hide @name from timelines" in the post ⋮ menu (above Mute): toggles a rule without words.
        newXPostOption(
            handlerDescriptor = TIMELINE_HIDE_OPTION,
            actionName = TIMELINE_HIDE_CARRIER,
            iconResourceName = "ic_vector_eye_off",
            order = 250,
        )

        execute {
            // The menu's labels get no post, so record the open menu's postAuthor when its state is
            // built (PostOptionsState(showOptionsDialog=, postAuthor=, options=, ...)). The hook runs
            // at the constructor's entry with the two parameters: at its end R8 reuses the `this`
            // register (12.41.0 handed over the author there, so nothing was ever recorded).
            val stateMatch = resolvePostOptionsStateConstructor().match
            val state = stateMatch.method
            val toString =
                requireExactlyOne(
                    "NewX post-options state toString",
                    stateMatch.originalClassDef.methods.filter { it.name == "toString" && it.parameterTypes.isEmpty() },
                )
            val authorType = toString.fieldForToStringLabel(", postAuthor=").type
            val parameterTypes = state.parameterTypes.map { it.toString() }
            fun parameterRegister(index: Int) =
                state.implementation!!.registerCount - state.numberOfParameterRegisters + 1 +
                    parameterTypes.take(index).sumOf { if (it == "J" || it == "D") 2 else 1 }
            val openIndex =
                requireExactlyOne("NewX post-options showOptionsDialog parameter", parameterTypes.indices.filter { parameterTypes[it] == "Z" })
            val authorIndex =
                requireExactlyOne("NewX post-options postAuthor parameter", parameterTypes.indices.filter { parameterTypes[it] == authorType })
            state.insertHook(index = 0, relocateBranchTargets = false) {
                invokeStatic(
                    methodReference("$TIMELINE_HIDE_OPTION->onPostOptionsState(Z$OBJECT_DESCRIPTOR)V"),
                    parameterRegister(openIndex),
                    parameterRegister(authorIndex),
                )
            }

            val successConstructor =
                requireExactlyOne(
                    "NewX timeline success constructor (account keyword filter)",
                    NewXTimelineSuccessFingerprint.scopedMatchAll(),
                )
            val method = successConstructor.method
            val timelineTypeRegister = method.p0Register + 1
            val itemsRegister = method.p0Register + 2
            method.insertHook(
                index = 0,
                relocateBranchTargets = false,
            ) {
                invokeStatic(
                    methodReference(ACCOUNT_KEYWORD_FILTER_DESCRIPTOR),
                    timelineTypeRegister,
                    itemsRegister,
                )
                moveResult(itemsRegister, OBJECT_DESCRIPTOR)
            }
        }
    }
