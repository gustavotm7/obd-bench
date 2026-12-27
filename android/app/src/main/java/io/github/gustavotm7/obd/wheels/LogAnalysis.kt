package io.github.gustavotm7.obd.wheels

import io.github.gustavotm7.obd.log.RecordedDrive
import io.github.gustavotm7.obd.log.RecordedFrame
import io.github.gustavotm7.obd.vehicles.WheelConfig

/** Result of analysing a recorded log: the report plus every event. */
class LogAnalysisResult(val report: DriveReport, val events: List<WheelEvent>)

/**
 * Runs recorded frames through the same calculator, fault detector and report as the live
 * monitor, with the log's own timestamps. Codes clears are not in a wheel log, so a resume is
 * reported as "by itself" unless [clearTimesMs] lists them.
 */
object LogAnalysis {
    fun analyse(d: RecordedDrive, cfg: WheelConfig, circumferenceM: Double) = analyse(d.frames, cfg, circumferenceM, d.clears)

    fun analyse(
        frames: List<RecordedFrame>,
        cfg: WheelConfig,
        circumferenceM: Double,
        clearTimesMs: List<Long> = emptyList(),
    ): LogAnalysisResult {
        val calc = PulseSpeedCalculator(cfg, circumferenceM)
        val det = FaultDetector()
        val report = DriveReportBuilder(frames.firstOrNull()?.tMs ?: 0, calc)
        val events = ArrayList<WheelEvent>()
        val check = FrameCheck(cfg)
        val clears = clearTimesMs.sorted()
        var ci = 0
        for (f in frames) {
            val counts = check.counts(f.data) ?: continue
            while (ci < clears.size && clears[ci] <= f.tMs) det.lastClearMs = clears[ci++]
            if (f.startsWindow) calc.windowStarts()
            val step = calc.onFrame(f.tMs, counts)
            val e = det.onStep(step, f.tMs, f.raw)
            report.onStep(step, e, det)
            events += e
        }
        return LogAnalysisResult(report.build(), events)
    }
}
