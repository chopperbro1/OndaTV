package com.ondatv

import com.ondatv.data.remote.pairing.UnlockGuard
import com.ondatv.data.remote.pairing.UnlockGuard.Companion.LOCKOUT_MS
import com.ondatv.data.remote.pairing.UnlockGuard.Companion.MAX_CLIENTS
import com.ondatv.data.remote.pairing.UnlockGuard.Companion.MAX_FAILURES
import com.ondatv.data.remote.pairing.UnlockGuard.Verdict
import org.junit.Assert.assertEquals
import org.junit.Test

/** When guessing at the unlock code is cut off, and when it is allowed again. */
class UnlockGuardTest {

    private val guard = UnlockGuard()
    private val start = 1_000_000L

    private fun right(at: Long = start, from: String = A) =
        guard.attempt(key = from, codeMatches = true, nowMillis = at)

    private fun wrong(at: Long = start, from: String = A) =
        guard.attempt(key = from, codeMatches = false, nowMillis = at)

    /** Uses up a whole budget, checking that only its last failure locks. */
    private fun lockOut(at: Long = start, from: String = A) {
        repeat(MAX_FAILURES - 1) { assertEquals(Verdict.WRONG, wrong(at, from)) }
        assertEquals(Verdict.LOCKOUT_STARTED, wrong(at, from))
    }

    @Test
    fun `the budget is five failures and a minute`() {
        assertEquals(5, MAX_FAILURES)
        assertEquals(60_000L, LOCKOUT_MS)
    }

    @Test
    fun `failures below the threshold do not lock`() {
        repeat(MAX_FAILURES - 1) { assertEquals(Verdict.WRONG, wrong()) }
        assertEquals(Verdict.ACCEPTED, right())
    }

    @Test
    fun `the last failure locks, and then even the right code is refused`() {
        lockOut()
        assertEquals(Verdict.LOCKED_OUT, right())
        assertEquals(Verdict.LOCKED_OUT, wrong())
        assertEquals(Verdict.LOCKED_OUT, right(start + LOCKOUT_MS - 1))
    }

    @Test
    fun `attempts during the lockout neither extend it nor count`() {
        lockOut()
        repeat(MAX_FAILURES * 2) {
            assertEquals(Verdict.LOCKED_OUT, wrong(start + LOCKOUT_MS - 1))
        }
        // A whole budget is left, so none of those were counted.
        lockOut(start + LOCKOUT_MS)
    }

    @Test
    fun `the right code works once the lockout is over`() {
        lockOut()
        assertEquals(Verdict.ACCEPTED, right(start + LOCKOUT_MS))
    }

    @Test
    fun `a success resets the count`() {
        repeat(MAX_FAILURES - 1) { wrong() }
        assertEquals(Verdict.ACCEPTED, right())
        lockOut()
    }

    @Test
    fun `a clock set back does not prolong the lockout`() {
        lockOut()
        assertEquals(Verdict.ACCEPTED, right(start - 1))
    }

    @Test
    fun `one client locked out does not stop another`() {
        lockOut(from = A)
        assertEquals(Verdict.WRONG, wrong(from = B))
        assertEquals(Verdict.ACCEPTED, right(from = B))
        assertEquals(Verdict.LOCKED_OUT, right(from = A))
    }

    @Test
    fun `failures and successes of one client do not count for another`() {
        repeat(MAX_FAILURES - 1) { wrong(from = A) }
        repeat(MAX_FAILURES - 1) { assertEquals(Verdict.WRONG, wrong(from = B)) }
        assertEquals(Verdict.ACCEPTED, right(from = B))
        assertEquals(Verdict.LOCKOUT_STARTED, wrong(from = A))
    }

    @Test
    fun `lockouts of two clients end separately`() {
        lockOut(from = A)
        lockOut(at = start + 1_000, from = B)
        assertEquals(Verdict.ACCEPTED, right(start + LOCKOUT_MS, from = A))
        assertEquals(Verdict.LOCKED_OUT, right(start + LOCKOUT_MS, from = B))
    }

    @Test
    fun `clients with nothing to remember are forgotten`() {
        wrong(from = A)
        right(from = A)
        assertEquals(0, guard.trackedClients)

        lockOut(from = A)
        lockOut(at = start + LOCKOUT_MS, from = B)
        assertEquals(1, guard.trackedClients)
    }

    @Test
    fun `the number of clients remembered is bounded, the longest quiet going first`() {
        wrong(from = A)
        repeat(MAX_CLIENTS - 1) { wrong(from = "client $it") }
        repeat(MAX_FAILURES - 2) { wrong(from = A) }
        repeat(MAX_CLIENTS - 1) { wrong(from = "other $it") }
        assertEquals(MAX_CLIENTS, guard.trackedClients)
        // Seen more recently than the first lot, so its failures still count.
        assertEquals(Verdict.LOCKOUT_STARTED, wrong(from = A))
    }

    private companion object {
        const val A = "192.168.1.10"
        const val B = "192.168.1.11"
    }
}
