// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.voice

import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Voice diagnostic log tests (v1.0.47). Pure JVM — no Android runtime.
 *
 * The writer's contract: one line per step (`timestamp [version] step
 * params`), every line fsync'd and closed on write, 256 KB rotation to
 * `.1`, and never throws — so a native crash that kills the process still
 * leaves the last step on disk.
 */
class VoiceDiagnosticLogTest {

    private val versionTag = "[1.0.47/10047]"
    private val lineRegex =
        Regex("""^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}[+-]\d{2}:\d{2} \[1\.0\.47/10047\] [a-z0-9-]+( .*)?$""")

    private fun tempLog(): Pair<File, VoiceDiagnosticLog> {
        val dir = Files.createTempDirectory("voice-diag-test").toFile()
        val file = File(dir, VoiceDiagnosticLog.FILE_NAME)
        return file to VoiceDiagnosticLog(file, versionTag)
    }

    private fun stepsOf(file: File): List<String> =
        file.readLines().map { it.split(" ")[2] }

    @Test fun lineFormatIsTimestampVersionStepParams() {
        val (file, log) = tempLog()
        log.write("session-start", "model=builtin state=IDLE")
        log.write("committed", "chars=29")
        val lines = file.readLines()
        assertEquals(2, lines.size)
        assertTrue(lineRegex.matches(lines[0]), "bad line: ${lines[0]}")
        assertTrue(lineRegex.matches(lines[1]), "bad line: ${lines[1]}")
        assertTrue(lines[0].endsWith("session-start model=builtin state=IDLE"))
        assertTrue(lines[1].endsWith("committed chars=29"))
    }

    @Test fun rotationAt256kKeepsNewestLines() {
        val (file, log) = tempLog()
        val rotated = File(file.parentFile, VoiceDiagnosticLog.ROTATED_FILE_NAME)
        val pad = "x".repeat(1000)
        for (i in 1..300) {
            log.write("step-%04d".format(i), "pad=$pad")
        }
        assertTrue(rotated.exists(), "rotated .1 file must exist after 300 ~1 KB lines")
        assertTrue(
            file.length() <= VoiceDiagnosticLog.MAX_FILE_BYTES + 2048,
            "current file must stay near the 256 KB cap, was ${file.length()}",
        )
        val allLines = rotated.readLines() + file.readLines()
        assertEquals(300, allLines.size, "rotation must not lose lines on the first rotation")
        assertTrue(allLines.all { lineRegex.matches(it) }, "every rotated line keeps the format")
        assertTrue(file.readLines().last().contains("step-0300"), "newest line must be in the current file")
    }

    @Test fun writeNeverThrowsOnUnwritableTarget() {
        // a directory as the "file": every open fails, write() must swallow it
        val dir = Files.createTempDirectory("voice-diag-dir").toFile()
        VoiceDiagnosticLog(dir, versionTag).write("session-start", "model=builtin")
        // a file in a directory that does not exist: same, no throw
        val missing = File(dir, "no-such-dir/voice-diagnostic.log")
        VoiceDiagnosticLog(missing, versionTag).write("session-start", "model=builtin")
    }

    @Test fun twoThreadsWrite200LinesWithoutInterleavingOrLoss() {
        val (file, log) = tempLog()
        val t0 = Thread { repeat(100) { log.write("t0-%03d".format(it)) } }
        val t1 = Thread { repeat(100) { log.write("t1-%03d".format(it)) } }
        t0.start(); t1.start()
        t0.join(); t1.join()
        val lines = file.readLines()
        assertEquals(200, lines.size, "no line may be lost when two threads write at once")
        assertTrue(lines.all { lineRegex.matches(it) }, "no two lines may interleave mid-line")
        val steps = lines.map { it.split(" ")[2] }.toSet()
        val expected = (0 until 100).flatMap { listOf("t0-%03d".format(it), "t1-%03d".format(it)) }.toSet()
        assertEquals(expected, steps)
    }

    @Test fun linesSurviveDroppingTheWriterLikeADeadProcess() {
        // Each write closes (and fsyncs) on its own, so nothing is buffered
        // in the writer: drop the instance the way a native crash drops the
        // process, and a fresh instance still sees every line.
        val (file, log) = tempLog()
        log.write("session-start", "model=builtin")
        log.write("creating-engine", "model=builtin dir=voice-model")
        // No close/flush call exists to forget: each write already closed
        // (and fsync'd) on its own. A fresh read sees every line.
        val lines = file.readLines()
        assertEquals(
            listOf("session-start", "creating-engine"),
            stepsOf(file),
        )
        assertEquals(2, lines.size)
    }

    @Test fun lastLinesTakesNewestAcrossRotatedAndCurrent() {
        val (file, log) = tempLog()
        val rotated = File(file.parentFile, VoiceDiagnosticLog.ROTATED_FILE_NAME)
        rotated.writeText((1..50).joinToString("\n") { "2026-12-11T02:00:00+08:00 $versionTag old-%02d".format(it) } + "\n")
        for (i in 1..50) log.write("new-%02d".format(i))
        val last40 = VoiceDiagnosticLog.lastLines(file, rotated, 40)
        val lines = last40.lines()
        assertEquals(40, lines.size)
        assertEquals("new-50", lines.last().split(" ")[2])
        assertEquals("new-11", lines.first().split(" ")[2])
    }

    @Test fun exportTextPutsRotatedFirstWithDivider() {
        val (file, log) = tempLog()
        val rotated = File(file.parentFile, VoiceDiagnosticLog.ROTATED_FILE_NAME)
        rotated.writeText("2026-12-11T02:00:00+08:00 $versionTag old-01\n")
        log.write("new-01")
        val exported = VoiceDiagnosticLog.exportText(file, rotated)
        assertTrue(exported.contains("--- rotated ---"))
        assertTrue(exported.indexOf("old-01") < exported.indexOf("--- rotated ---"))
        assertTrue(exported.indexOf("--- rotated ---") < exported.indexOf("new-01"))
    }

    @Test fun exportTextWithNoRotatedFileIsJustCurrent() {
        val (file, log) = tempLog()
        log.write("only-01")
        assertEquals(file.readText(), VoiceDiagnosticLog.exportText(file, File(file.parentFile, VoiceDiagnosticLog.ROTATED_FILE_NAME)))
    }
}
