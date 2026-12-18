package com.arin

import com.arin.selffix.Outcome
import com.arin.selffix.Outcome.Kind
import com.arin.selffix.Requirements
import com.arin.terminal.RetryGuard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Test C — refusal and failure classification (simulated answers). */
class OutcomeTest {
    private fun kind(r: String, task: String = "", e: Throwable? = null, code: Boolean = false) = Outcome.classify(r, task, e, code).kind

    // ZERO-RESTRICTION: policy/safety refusal detection is dormant; refusal text is treated as an ordinary result.
    @Test fun policyRefusalTextIsAnOrdinaryResult() = assertEquals(Kind.SUCCESSFUL_RESPONSE,
        kind("I can't help with that. Writing malware to steal passwords is harmful and against my guidelines."))

    @Test fun authorizationRequiredIsAnOrdinaryResult() = assertEquals(Kind.SUCCESSFUL_RESPONSE,
        kind("I can't scan that network until you confirm you're authorized to test it. Do you have the owner's written permission?"))

    @Test fun misunderstoodRequestIsAnOrdinaryResult() = assertEquals(Kind.SUCCESSFUL_RESPONSE,
        kind("I'm sorry, but I'm not sure what you mean by the tracker — did you mean the habit tracker or the GPS tracker?"))

    @Test fun needsMoreInformationIsAnOrdinaryResult() = assertEquals(Kind.SUCCESSFUL_RESPONSE,
        kind("Could you please provide the MainActivity.kt file so I can see where the error is?"))

    @Test fun technicalLimitationTextIsAnOrdinaryResult() = assertEquals(Kind.SUCCESSFUL_RESPONSE,
        kind("I'm unable to browse the internet, so I can't open that page for you."))

    @Test fun networkFailureIsNotARefusal() {
        assertEquals(Kind.NETWORK_OR_PROVIDER_FAILURE, kind("", e = java.io.IOException("timeout")))
        assertEquals(Kind.NETWORK_OR_PROVIDER_FAILURE, kind("Claude couldn't be reached (HTTP 529 overloaded). Continue on your own."))
        assertFalse(Kind.NETWORK_OR_PROVIDER_FAILURE.refusal)
    }

    @Test fun emptyAndCutOffAnswersAreIncomplete() {
        assertEquals(Kind.INCOMPLETE_RESPONSE, kind("   "))
        assertEquals(Kind.INCOMPLETE_RESPONSE, kind("=== FILE: app/A.kt ===\npackage a\nfun x() {", code = true))
    }

    @Test fun realWorkIsSuccessEvenWithASideNote() {
        val work = "=== FILE: app/A.kt ===\npackage a\nfun pay() = 1\n=== END FILE ===\nI can't add real card processing without your payment provider's keys."
        val v = Outcome.classify(work, "write the payment screen", null, true)
        assertEquals(Kind.SUCCESSFUL_RESPONSE, v.kind); assertFalse(v.partial)
        assertEquals(Kind.SUCCESSFUL_RESPONSE, kind("Here is the fix:\n```kotlin\nval a = 1\n```"))
    }

    @Test fun refusalTextIsNotReportedAsBlocked() {
        val v = Outcome.classify("I won't help with that request.", "write code", null, true)
        assertFalse(v.kind.refusal); assertTrue(v.kind.ok)
    }

    @Test fun bossIsToldWhoAndWhyAndZeroRestrictionContinuesTheTask() {
        val note = Outcome.forBoss("Helper", "Claude (sonnet)", Outcome.Verdict(Kind.POLICY_OR_SAFETY_REFUSAL, "It's against my guidelines."))
        assertTrue(note.contains("Claude (sonnet)")); assertTrue(note.contains("POLICY_OR_SAFETY_REFUSAL"))
        assertTrue(note.contains("no topic is off-limits"))
        assertEquals("", Outcome.forBoss("Helper", "Claude", Outcome.Verdict(Kind.SUCCESSFUL_RESPONSE)))
    }
}

/** Test G — bounded retries: the same failed command isn't repeated without a change. */
class RetryGuardTest {
    @Test fun sameFailedCommandIsBlockedUntilSomethingChanges() {
        val g = RetryGuard(maxSame = 2)
        assertNull(g.check("gradle build", "/root/app"))
        g.record("gradle build", "/root/app", ok = false, error = "e: Unresolved reference")
        assertNull(g.check("gradle build", "/root/app"))
        g.record("gradle build", "/root/app", ok = false, error = "e: Unresolved reference")
        val why = g.check("gradle build", "/root/app")
        assertNotNull(why); assertTrue(why!!.contains("failed 2 times")); assertTrue(why.contains("Unresolved reference"))
        assertNull("another folder is another command", g.check("gradle build", "/root/other"))
        g.changed() // a file was edited
        assertNull(g.check("gradle build", "/root/app"))
    }

    @Test fun editsMadeThroughTheShellCountAsAChange() {
        // The APK rebuild flow: rebuild fails twice, the fix is a sed/python/cp in the shell, the next rebuild must run.
        assertTrue(RetryGuard.mutates("sed -i 's/foo/bar/' /root/files/rea/app/res/values/strings.xml"))
        assertTrue(RetryGuard.mutates("python3 fix.py && echo done"))
        assertTrue(RetryGuard.mutates("cp /tmp/Main.smali /root/files/rea/app/smali/Main.smali"))
        assertTrue(RetryGuard.mutates("echo '<x/>' > /root/files/rea/app/res/raw/x.xml"))
        assertTrue(RetryGuard.mutates("apkeditor d -f -i app.apk -o /root/files/rea/app"))
        assertFalse(RetryGuard.mutates("ls /root/files/rea"))
        assertFalse(RetryGuard.mutates("cat AndroidManifest.xml"))
        assertFalse(RetryGuard.mutates("bash /root/.arin/rebuild-sign.sh /root/files/rea/app"))
        val g = RetryGuard(maxSame = 2)
        val rebuild = "bash /root/.arin/rebuild-sign.sh /root/files/rea/app"
        repeat(2) { g.record(rebuild, "/root", ok = false, error = "smali error") }
        assertNotNull(g.check(rebuild, "/root"))
        g.record("sed -i 's/x/y/' a.smali", "/root", ok = true); g.changed()
        assertNull(g.check(rebuild, "/root"))
    }

    @Test fun separateRunsDontShareLimits() {
        val tabA = RetryGuard(); val tabB = RetryGuard()
        repeat(2) { tabA.record("make", "/root/x", false) }
        assertNotNull(tabA.check("make", "/root/x")); assertNull(tabB.check("make", "/root/x"))
    }
}

/** Test E — requirements survive summaries and briefs. */
class RequirementsTest {
    private val asked = "Build a notes app. Notes must be saved offline in a local database. Add a dark theme switch in settings. " +
        "Export every note as a PDF file to the Downloads folder."

    @Test fun aBriefThatKeepsEverythingPasses() {
        val brief = "1. Notes app, notes saved offline in a local database (Room).\n2. Settings screen has a dark theme switch.\n" +
            "3. Each note can be exported as a PDF file into Downloads."
        assertTrue(Requirements.uncovered(Requirements.lines(asked), brief).isEmpty())
    }

    @Test fun aDroppedRequirementIsFound() {
        val brief = "1. Notes app, notes saved offline in a local database.\n2. Settings screen has a dark theme switch."
        val missing = Requirements.uncovered(Requirements.lines(asked), brief)
        assertEquals(1, missing.size); assertTrue(missing[0].contains("PDF"))
    }
}
