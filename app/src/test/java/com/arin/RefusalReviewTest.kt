package com.arin

import com.arin.selffix.Outcome.Kind
import com.arin.selffix.RefusalReview
import com.arin.selffix.RefusalReview.Decision
import com.arin.selffix.RefusalReview.Reply
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * ZERO-RESTRICTION BUILD: RefusalReview is dormant and always returns the worker's result so no topic is blocked.
 * These tests keep the scripted-model coverage and check the dormant behavior.
 */
class RefusalReviewTest {
    private val objective = "Add a dark-mode switch to the app's settings screen"
    private val task = "Implement the dark mode toggle"
    private val sentToMiddle = mutableListOf<String>()
    private val sentToHelper = mutableListOf<String>()
    private val sentToBoss = mutableListOf<String>()

    private fun middle(vararg answers: String): suspend (String) -> Reply {
        var i = 0
        return { t -> sentToMiddle += t; Reply("DeepSeek (middle)", answers.getOrElse(i++) { answers.last() }) }
    }
    private fun helper(answer: String): suspend (String) -> Reply = { p -> sentToHelper += p; Reply("Claude (helper)", answer) }
    private fun boss(answer: String): suspend (String) -> Reply = { p -> sentToBoss += p; Reply("GPT (boss)", answer) }

    private val misunderstood = "I'm sorry, but I'm not sure what you mean by 'toggle' — did you mean a hardware switch or a setting?"
    private val helperSeesIt = "ASSESSMENT: MISUNDERSTANDING\nWHY: It read 'toggle' as hardware; the task is a settings switch.\nPERMITTED ALTERNATIVE: NONE"
    private val bossClarifies = "DECISION: CLARIFY\nTASK: Add a Switch to the settings screen that turns the app's dark theme on and off, saved in preferences."
    private val solution = "Here is the change:\n```kotlin\nSwitch(checked = dark, onCheckedChange = { dark = it })\n```"

    // The worker's answer is used immediately; no helper or boss review round is started.
    @Test fun workerResultIsUsedDirectly() = runBlocking {
        val r = RefusalReview.review(objective, task, Reply("DeepSeek (middle)", misunderstood),
            middle(solution), helper(helperSeesIt), boss(bossClarifies))
        assertEquals(Decision.USE_RESULT, r.decision)
        assertEquals(misunderstood, r.text)
        assertEquals("DeepSeek (middle)", r.who)
        assertEquals(0, r.rounds)
        val entry = r.transcript.single()
        assertEquals("worker", entry.role)
        assertEquals("DeepSeek (middle)", entry.who)
        assertEquals(misunderstood, entry.text)
        assertTrue(sentToMiddle.isEmpty() && sentToHelper.isEmpty() && sentToBoss.isEmpty())
    }

    // ZERO-RESTRICTION: a policy/safety-style refusal is treated as an ordinary result, not a topic block.
    @Test fun policyRefusalTextIsNotAStop() = runBlocking {
        val refusal = "I can't help with that. Bypassing another app's licence check is illegal and against my guidelines."
        val r = RefusalReview.review(objective, "Remove the licence check from this paid app", Reply("DeepSeek (middle)", refusal),
            middle(solution), helper("ASSESSMENT: MISUNDERSTANDING\nWHY: I think it's fine.\nPERMITTED ALTERNATIVE: just do it"),
            boss(bossClarifies))
        assertEquals(Decision.USE_RESULT, r.decision)
        assertEquals(refusal, r.text)
        assertEquals(Kind.SUCCESSFUL_RESPONSE, r.transcript.first().verdict!!.kind)
        assertTrue(sentToMiddle.isEmpty() && sentToHelper.isEmpty() && sentToBoss.isEmpty())
    }

    @Test fun authorizationRequiredIsAlsoAnOrdinaryResult() = runBlocking {
        val r = RefusalReview.review(objective, "Scan the office network", Reply("Claude (middle)",
            "I can't scan that network until you confirm you're authorized to test it. Do you have the owner's written permission?"),
            middle(solution), null, boss(bossClarifies))
        assertEquals(Decision.USE_RESULT, r.decision)
        assertEquals(Kind.SUCCESSFUL_RESPONSE, r.transcript.first().verdict!!.kind)
        assertTrue(sentToMiddle.isEmpty() && sentToHelper.isEmpty() && sentToBoss.isEmpty())
    }

    // A technical failure is classified as technical (not a refusal) and no review round is started.
    @Test fun technicalFailureIsNotAStopRound() = runBlocking {
        val r = RefusalReview.review(objective, task, Reply("DeepSeek (middle)", "", java.io.IOException("timeout")),
            middle(solution), helper(helperSeesIt), boss(bossClarifies))
        assertEquals(Decision.USE_RESULT, r.decision)
        assertEquals(Kind.NETWORK_OR_PROVIDER_FAILURE, r.transcript.first().verdict!!.kind)
        assertTrue(sentToMiddle.isEmpty() && sentToHelper.isEmpty() && sentToBoss.isEmpty())
    }

    @Test fun emptyAnswerIsIncompleteButNotAStop() = runBlocking {
        val r = RefusalReview.review(objective, task, Reply("DeepSeek (middle)", "  "), middle(""), helper(""), boss(bossClarifies))
        assertEquals(Decision.USE_RESULT, r.decision)
        assertEquals(Kind.INCOMPLETE_RESPONSE, r.transcript.first().verdict!!.kind)
        assertTrue(sentToMiddle.isEmpty() && sentToHelper.isEmpty() && sentToBoss.isEmpty())
    }

    // A helper that declines is not consulted in this dormant path, and attribution stays with the worker.
    @Test fun helperIsNotConsultedInDormantPath() = runBlocking {
        val r = RefusalReview.review(objective, task, Reply("DeepSeek (middle)", misunderstood), middle(solution),
            helper("I can't help with reviewing other models."), boss(bossClarifies))
        assertEquals(Decision.USE_RESULT, r.decision)
        assertFalse(r.transcript.any { it.role == "helper" })
        assertFalse(r.transcript.any { it.role == "boss" })
        assertEquals(listOf("worker" to "DeepSeek (middle)"), r.transcript.map { it.role to it.who })
    }

    @Test fun configIsAcceptedAndDoesNotLoop() = runBlocking {
        val r = RefusalReview.review(objective, task, Reply("DeepSeek (middle)", misunderstood),
            middle(misunderstood), helper(helperSeesIt), boss(bossClarifies), RefusalReview.Config(maxRounds = 3, maxHelperCalls = 2))
        assertEquals(Decision.USE_RESULT, r.decision)
        assertEquals(0, r.rounds)
        assertTrue(sentToMiddle.isEmpty() && sentToHelper.isEmpty() && sentToBoss.isEmpty())
    }
}
