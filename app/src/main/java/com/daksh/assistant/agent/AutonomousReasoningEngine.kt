package com.daksh.assistant.agent

import android.content.Context
import com.daksh.assistant.automation.DakshAccessibilityService
import com.daksh.assistant.automation.ScreenHelper
import com.daksh.assistant.brain.GeminiBrainClient
import com.daksh.assistant.brain.SmartModelRouter
import com.daksh.assistant.data.UserPrefs
import org.json.JSONObject

data class AutonomousPlan(
    val thought: String,
    val chosenToolOrApp: String,
    val chosenType: String, // "native_api" | "installed_app" | "accessibility_step" | "direct_answer" | "ask_user"
    val targetPackage: String,
    val craftedPromptOrQuery: String,
    val steps: List<String>,
    val fallbackIfBlocked: String,
    val statusPillHi: String,
    val modelUsed: String,
) {
    fun formatForStepPrompt(): String = buildString {
        appendLine("AUTONOMOUS PLAN (from live capability inventory):")
        if (thought.isNotBlank()) appendLine("- thought: ${thought.take(180)}")
        if (chosenToolOrApp.isNotBlank()) appendLine("- chosen_tool_or_app: $chosenToolOrApp ($chosenType)")
        if (targetPackage.isNotBlank()) appendLine("- target_package: $targetPackage")
        if (craftedPromptOrQuery.isNotBlank()) appendLine("- crafted_prompt_or_query: ${craftedPromptOrQuery.take(220)}")
        if (steps.isNotEmpty()) appendLine("- steps: ${steps.take(6).joinToString(" -> ")}")
        if (fallbackIfBlocked.isNotBlank()) appendLine("- fallback_if_blocked: ${fallbackIfBlocked.take(140)}")
    }.trim()
}

data class StepVerificationDecision(
    val verdict: String, // "CONTINUE" | "DONE" | "FALLBACK_SWITCH" | "ASK_USER"
    val didLastActionWork: Boolean,
    val onRightScreen: Boolean,
    val diagnosis: String,
    val nextHint: String,
    val honestStatusHi: String,
    val modelUsed: String,
)

/**
 * Human-like autonomous ReAct planner (Observe -> Inventory -> Plan -> Act -> Verify -> Recover).
 * Dynamically chooses ONLY from real live APIs with remaining quota and apps installed on the device.
 * Zero hardcoded command scripts for photo, video, YouTube, or shopping.
 */
object AutonomousReasoningEngine {

    const val MAX_REASONING_STEPS = 12

    suspend fun planGoal(
        context: Context,
        brain: GeminiBrainClient,
        goal: String,
        inventory: LiveCapabilityInventory? = null,
        screenSnapshot: ScreenHelper.ScreenSnapshot? = null,
        strictHighQuota: Boolean = false,
        onModelUsed: ((String) -> Unit)? = null,
    ): AutonomousPlan? {
        val cleanedGoal = goal.trim()
        if (cleanedGoal.isEmpty() || !brain.hasApiKey()) return null

        val liveInventory = inventory ?: CapabilityInventory.collect(context)
        val liveScreen = screenSnapshot ?: runCatching {
            DakshAccessibilityService.instance?.extractStructuredSnapshot()
        }.getOrNull()
        val userTitle = UserPrefs.getUserTitle(context)

        val systemPrompt = """
You are DAKSH's Autonomous Human-Like Reasoning Planner (Observe -> Inventory -> Plan -> Act -> Verify -> Recover).
Your job is to understand what the user REALLY wants from casual Hindi, Hinglish, or English speech, inspect ONLY the real live APIs and installed apps provided below, and produce a strict JSON execution plan.

RULES:
1. Choose ONLY tools/APIs marked available=true / available_now=true, OR apps actually present in `installed_apps`.
2. If a native API can finish the goal and has quota/keys available right now -> choose `native_api`.
3. If the needed native API is OFF, missing keys, or rate-limited (429/cooling) -> dynamically pick the BEST installed app on the phone that can accomplish the goal, open it, navigate its real UI, type/paste the crafted prompt, and trigger the action.
4. Never fabricate success. Never suggest deleting user photos/videos/files or typing/submitting UPI PIN, OTP, or bank passwords.
5. Keep `status_pill_hi` concise (3-6 natural Hindi words, e.g., "Gemini ऐप उपलब्ध है").
6. Keep `thought` brief (1 concise sentence explaining why you chose this tool/app).
7. Output STRICT raw JSON only (no markdown fences):
{
  "thought": "brief reasoning",
  "chosen_tool_or_app": "exact API name or installed app name",
  "chosen_type": "native_api|installed_app|accessibility_step|direct_answer|ask_user",
  "target_package": "android package name if installed_app, else empty string",
  "crafted_prompt_or_query": "clean prompt/query/text ready to paste or search",
  "steps": ["step 1", "step 2", "step 3"],
  "fallback_if_blocked": "what to try next if current path fails or lacks a button",
  "status_pill_hi": "short live Hindi progress phrase addressed naturally (never hardcode Boss, user title is $userTitle)"
}
""".trimIndent()

        val userPrompt = buildString {
            appendLine("USER GOAL: $cleanedGoal")
            appendLine()
            appendLine("LIVE DEVICE & CAPABILITY INVENTORY (JSON):")
            appendLine(liveInventory.compactSummaryForPrompt())
            appendLine()
            if (liveScreen != null) {
                appendLine("CURRENT SCREEN:")
                appendLine("package=${liveScreen.packageName}")
                appendLine(liveScreen.structuredText.take(1200))
            } else {
                appendLine("CURRENT SCREEN: accessibility unavailable or no active window")
            }
        }

        var usedModel = ""
        val raw = awaitAskRawJson(
            brain = brain,
            systemPrompt = systemPrompt,
            userPrompt = userPrompt,
            strictHighQuota = strictHighQuota,
            onModelUsed = { model ->
                usedModel = model
                ThinkingStatusStore.recordModelUsed(model)
                onModelUsed?.invoke(model)
            },
        ) ?: return null

        val obj = parseJsonSafe(raw) ?: return null
        val chosenTool = obj.optString("chosen_tool_or_app", "").trim()
        val chosenType = obj.optString("chosen_type", "installed_app").trim().lowercase()
        val targetPkg = obj.optString("target_package", "").trim()
        val stepsArr = obj.optJSONArray("steps")
        val stepsList = buildList {
            if (stepsArr != null) {
                for (i in 0 until stepsArr.length().coerceAtMost(8)) {
                    val s = stepsArr.optString(i, "").trim()
                    if (s.isNotEmpty()) add(s)
                }
            }
        }
        val pillHi = obj.optString("status_pill_hi", "").trim().ifBlank {
            if (chosenTool.isNotBlank()) "$chosenTool उपलब्ध है" else "प्लान तैयार है"
        }
        return AutonomousPlan(
            thought = obj.optString("thought", "").trim(),
            chosenToolOrApp = chosenTool,
            chosenType = chosenType,
            targetPackage = targetPkg,
            craftedPromptOrQuery = obj.optString("crafted_prompt_or_query", "").trim(),
            steps = stepsList,
            fallbackIfBlocked = obj.optString("fallback_if_blocked", "").trim(),
            statusPillHi = pillHi,
            modelUsed = SmartModelRouter.displayModelName(usedModel),
        )
    }

    suspend fun verifyAndRecoverStep(
        brain: GeminiBrainClient,
        goal: String,
        lastActionDescription: String,
        screenChanged: Boolean,
        beforeSnapshot: ScreenHelper.ScreenSnapshot?,
        afterSnapshot: ScreenHelper.ScreenSnapshot?,
        fallbackHint: String = "",
        strictHighQuota: Boolean = false,
        onModelUsed: ((String) -> Unit)? = null,
    ): StepVerificationDecision? {
        if (!brain.hasApiKey() || afterSnapshot == null) return null

        val systemPrompt = """
You are DAKSH's Live Screen Self-Correction Verifier.
After an Accessibility action ran, inspect the real current UI node tree and honestly decide:
1. Did my last tap/type actually work?
2. Am I on the right screen for the user's goal?
3. If blocked (wrong screen, popup, loading, error, missing button), explain why and suggest an immediate recovery step.
Never fake success! Output STRICT raw JSON only:
{
  "did_last_action_work": true|false,
  "on_right_screen": true|false,
  "verdict": "CONTINUE|DONE|FALLBACK_SWITCH|ASK_USER",
  "diagnosis": "short reason in English",
  "next_hint": "exact next button/field label or recovery action",
  "honest_status_hi": "short honest Hindi update for user (3-10 words)"
}
""".trimIndent()

        val userPrompt = buildString {
            appendLine("GOAL: $goal")
            appendLine("LAST ACTION: $lastActionDescription")
            appendLine("SCREEN CHANGED: $screenChanged")
            if (fallbackHint.isNotBlank()) appendLine("FALLBACK HINT: $fallbackHint")
            if (beforeSnapshot != null) appendLine("BEFORE PKG: ${beforeSnapshot.packageName}")
            appendLine("AFTER PKG: ${afterSnapshot.packageName}")
            appendLine("VISIBLE AFTER UI:")
            append(afterSnapshot.structuredText.take(1100))
        }

        var usedModel = ""
        val raw = awaitAskRawJson(
            brain = brain,
            systemPrompt = systemPrompt,
            userPrompt = userPrompt,
            strictHighQuota = strictHighQuota,
            onModelUsed = { model ->
                usedModel = model
                ThinkingStatusStore.recordModelUsed(model)
                onModelUsed?.invoke(model)
            },
        ) ?: return null

        val obj = parseJsonSafe(raw) ?: return null
        return StepVerificationDecision(
            verdict = obj.optString("verdict", "CONTINUE").trim().uppercase(),
            didLastActionWork = obj.optBoolean("did_last_action_work", screenChanged),
            onRightScreen = obj.optBoolean("on_right_screen", true),
            diagnosis = obj.optString("diagnosis", "").trim(),
            nextHint = obj.optString("next_hint", "").trim(),
            honestStatusHi = obj.optString("honest_status_hi", "").trim(),
            modelUsed = SmartModelRouter.displayModelName(usedModel),
        )
    }

    private suspend fun awaitAskRawJson(
        brain: GeminiBrainClient,
        systemPrompt: String,
        userPrompt: String,
        strictHighQuota: Boolean,
        onModelUsed: (String) -> Unit,
    ): String? {
        var result: String? = null
        brain.askRawJson(
            systemInstructionText = systemPrompt,
            userText = userPrompt,
            escalationLevel = 0,
            strictHighQuota = strictHighQuota,
            jpegBytes = null,
            onModelUsed = onModelUsed,
            onStatus = {},
            onResult = { result = it },
        )
        return result
    }

    private fun parseJsonSafe(raw: String): JSONObject? {
        val cleaned = raw.trim()
            .removePrefix("```json")
            .removePrefix("```")
            .removeSuffix("```")
            .trim()
        val start = cleaned.indexOf('{')
        val end = cleaned.lastIndexOf('}')
        if (start < 0 || end <= start) return null
        return runCatching { JSONObject(cleaned.substring(start, end + 1)) }.getOrNull()
    }
}
