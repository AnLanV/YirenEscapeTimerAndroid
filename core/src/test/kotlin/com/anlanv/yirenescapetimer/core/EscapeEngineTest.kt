package com.anlanv.yirenescapetimer.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.File
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.random.Random

class EscapeEngineTest {

    private fun resolveProjectRoot(): File {
        var dir: File? = File(".").absoluteFile
        repeat(5) {
            if (dir != null && File(dir, "settings.gradle.kts").exists()) return dir!!
            dir = dir?.parentFile
        }
        return File(".").absoluteFile
    }

    private data class LoadedFrame(val timestampMs: Double, val rgba: ByteBuffer)
    private data class LoadedVideo(val width: Int, val height: Int, val frames: List<LoadedFrame>)

    private fun loadFrames(file: File): LoadedVideo {
        DataInputStream(BufferedInputStream(FileInputStream(file))).use { raw ->
            val hdr = ByteArray(12)
            raw.readFully(hdr)
            val hbb = ByteBuffer.wrap(hdr).order(ByteOrder.LITTLE_ENDIAN)
            val count = hbb.getInt(0)
            val w = hbb.getInt(4)
            val h = hbb.getInt(8)
            val frameBytes = w * h * 4
            val tsBytes = ByteArray(8)
            val frames = ArrayList<LoadedFrame>(count)
            for (i in 0 until count) {
                raw.readFully(tsBytes)
                val ts = ByteBuffer.wrap(tsBytes).order(ByteOrder.LITTLE_ENDIAN).double
                val buf = ByteArray(frameBytes)
                raw.readFully(buf)
                frames.add(LoadedFrame(ts, ByteBuffer.wrap(buf)))
            }
            return LoadedVideo(w, h, frames)
        }
    }

    @Test
    fun verifyAudioTemplatesAndControls() {
        val root = resolveProjectRoot()
        val e1 = WavReader.read(File(root, "app/src/main/assets/audio/escape_1.wav").inputStream()).samples
        val e2 = WavReader.read(File(root, "app/src/main/assets/audio/escape_2.wav").inputStream()).samples
        val v1File = File(root, "test_fixtures/vid1.wav")
        val v2File = File(root, "test_fixtures/vid2.wav")

        val cfg = AudioConfig()
        val templates = EscapeAudioMatcher.buildTemplatesFromClips(listOf(e1, e2), cfg)
        println("Built ${templates.size} audio templates")
        val matcher = EscapeAudioMatcher(cfg, templates)

        val clips = mutableListOf("escape_1.wav" to e1, "escape_2.wav" to e2)
        if (v1File.exists()) clips.add("vid1.wav" to WavReader.read(v1File.inputStream()).samples)
        if (v2File.exists()) clips.add("vid2.wav" to WavReader.read(v2File.inputStream()).samples)

        for ((name, clip) in clips) {
            val ev = matcher.evaluateClip(clip)
            println("Audio $name: sim=${"%.4f".format(ev.peakSim)}, score=${"%.3f".format(ev.peakScore)}, t=${"%.0f".format(ev.peakTimeMs)}ms, avgInfer=${"%.3f".format(ev.avgInferMs)}ms")
            assertTrue("$name score should be >= 0.75, was ${ev.peakScore}", ev.peakScore >= 0.75f)
            assertTrue("$name avgInfer should be < 2.0ms, was ${ev.avgInferMs}", ev.avgInferMs < 2.0)
        }

        val silence = FloatArray(16000)
        val silEv = matcher.evaluateClip(silence)
        println("Audio silence: sim=${"%.4f".format(silEv.peakSim)}, score=${"%.3f".format(silEv.peakScore)}")
        assertTrue(silEv.peakScore < 0.30f)

        val rng = Random(42)
        val noise = FloatArray(16000) { (rng.nextFloat() * 0.25f - 0.125f) }
        val noiseEv = matcher.evaluateClip(noise)
        println("Audio white-noise: sim=${"%.4f".format(noiseEv.peakSim)}, score=${"%.3f".format(noiseEv.peakScore)}")
        assertTrue(noiseEv.peakScore < 0.30f)
    }

    @Test
    fun verifyReal720pVideoMultimodalFusion() {
        val root = resolveProjectRoot()
        assumeTrue(
            "Skipping 720p video fixture test: local test_fixtures not present.",
            File(root, "test_fixtures/vid1.frames").exists() &&
                File(root, "test_fixtures/vid2.frames").exists() &&
                File(root, "test_fixtures/vid1.wav").exists() &&
                File(root, "test_fixtures/vid2.wav").exists()
        )
        val e1 = WavReader.read(File(root, "app/src/main/assets/audio/escape_1.wav").inputStream()).samples
        val e2 = WavReader.read(File(root, "app/src/main/assets/audio/escape_2.wav").inputStream()).samples
        val audioCfg = AudioConfig()
        val templates = EscapeAudioMatcher.buildTemplatesFromClips(listOf(e1, e2), audioCfg)

        val pairs = listOf(
            "vid1" to ("test_fixtures/vid1.frames" to "test_fixtures/vid1.wav"),
            "vid2" to ("test_fixtures/vid2.frames" to "test_fixtures/vid2.wav")
        )

        for ((label, paths) in pairs) {
            val video = loadFrames(File(root, paths.first))
            val pcm = WavReader.read(File(root, paths.second).inputStream()).samples

            val stam = StaminaColumnCounter(StaminaConfig())
            val color = EscapeColorDetector(ColorConfig())
            val matcher = EscapeAudioMatcher(audioCfg, templates)
            val fusion = EscapeFusionEngine(FusionConfig())

            var sawFive = false
            var sawTwoAfterFive = false
            var firstDropMs: Double? = null
            var triggerMs: Double? = null
            var triggerScore = 0f
            var peakColor = 0f
            var peakAudio = 0f
            var sumVisionNs = 0L

            fusion.onEscapeTriggered = { ts, sc ->
                if (triggerMs == null) {
                    triggerMs = ts
                    triggerScore = sc
                }
            }

            println("\n--- $label (${video.width}x${video.height}, ${video.frames.size} frames) ---")
            var audioPos = 0
            val samplesPerMs = audioCfg.sampleRate / 1000

            for ((idx, f) in video.frames.withIndex()) {
                val targetAudio = minOf(pcm.size, (f.timestampMs * samplesPerMs).toInt())
                if (targetAudio > audioPos) {
                    val ares = matcher.processChunk(pcm, audioPos, targetAudio - audioPos)
                    audioPos = targetAudio
                    if (ares.matchScore > peakAudio) peakAudio = ares.matchScore
                    if (ares.matchScore > 0f) {
                        fusion.updateAudio(f.timestampMs, ares.rawSimilarity, ares.matchScore, ares.rms, ares.inferenceMs)
                    }
                }

                val t0 = System.nanoTime()
                val sr = stam.analyzeRgba(f.rgba, video.width, video.height, video.width * 4, 4, f.timestampMs)
                val cr = color.analyzeRgba(f.rgba, video.width, video.height, video.width * 4, 4)
                sumVisionNs += (System.nanoTime() - t0)

                if (sr.litCount == 5) sawFive = true
                if (sawFive && sr.litCount == 2) sawTwoAfterFive = true
                if (sr.dropScore > 0f && firstDropMs == null) firstDropMs = f.timestampMs
                if (cr.burstScore > peakColor) peakColor = cr.burstScore

                if (idx <= 15 || sr.dropAmount != 0 || cr.burstScore >= 0.4f) {
                    println("  f=${"%2d".format(idx)} t=${"%4.0f".format(f.timestampMs)}ms lit=${sr.litCount} drop=${sr.dropAmount} peakCol=${"%.1f".format(sr.peakColumnCount)} colScore=${"%.2f".format(cr.burstScore)} delta=${"%.4f".format(cr.deltaRatio)}")
                }

                fusion.updateVision(f.timestampMs, sr.dropScore, cr.burstScore, sr.litCount, 0.5)
            }

            if (audioPos < pcm.size) {
                val ares = matcher.processChunk(pcm, audioPos, pcm.size - audioPos)
                if (ares.matchScore > peakAudio) peakAudio = ares.matchScore
                if (ares.matchScore > 0f) {
                    fusion.updateAudio(video.frames.last().timestampMs + 10.0, ares.rawSimilarity, ares.matchScore, ares.rms, ares.inferenceMs)
                }
            }

            val avgVisionMs = (sumVisionNs / 1_000_000.0) / video.frames.size
            val deltaMs = if (triggerMs != null && firstDropMs != null) triggerMs!! - firstDropMs!! else Double.NaN
            println("SUMMARY $label: 5->2=${sawFive && sawTwoAfterFive}, peakColor=${"%.3f".format(peakColor)}, peakAudio=${"%.3f".format(peakAudio)}, dropAt=$firstDropMs, triggerAt=$triggerMs (Δ=${"%.0f".format(deltaMs)}ms, score=${"%.3f".format(triggerScore)}), avgVision=${"%.3f".format(avgVisionMs)}ms")

            assertTrue("$label should detect 5 -> 2 via column projection", sawFive && sawTwoAfterFive)
            assertNotNull("$label should trigger cooldown", triggerMs)
            assertTrue("$label trigger latency Δ=$deltaMs should be <= 100ms", deltaMs <= 100.0)

            val mid = fusion.getSnapshot(triggerMs!! + 5000.0, isMovable = true, showDebugDots = false, isPaused = false)
            assertEquals(EscapeTimerPhase.COOLDOWN, mid.phase)
            assertTrue("Expected ~7.0s remaining, got ${mid.remainingSeconds}", mid.remainingSeconds in 6.5..7.5)

            val end = fusion.getSnapshot(triggerMs!! + 12050.0, isMovable = true, showDebugDots = false, isPaused = false)
            assertEquals(EscapeTimerPhase.READY, end.phase)
        }
    }

    @Test
    fun verifyNegativeGuards() {
        val fusion = EscapeFusionEngine(FusionConfig())
        assertFalse(fusion.updateAudio(100.0, 1.0f, 1.0f, 0.2f, 0.1))
        assertFalse(fusion.updateVision(100.0, 0.0f, 1.0f, 5, 0.2))
        assertEquals(EscapeTimerPhase.READY, fusion.currentPhase)

        // Simulate -1 dash and -2 force cancel (dropScore must stay 0)
        val stam = StaminaColumnCounter(StaminaConfig())
        val w = 100
        val h = 20
        val buf = ByteBuffer.allocate(w * h * 4)
        assertEquals(0, stam.analyzeRgba(buf, w, h, w * 4, 4, 0.0).litCount)
        assertEquals(0f, stam.analyzeRgba(buf, w, h, w * 4, 4, 50.0).dropScore, 0.001f)
    }
}
