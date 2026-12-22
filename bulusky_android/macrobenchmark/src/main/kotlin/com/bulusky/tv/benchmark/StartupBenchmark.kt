package com.bulusky.tv.benchmark

import androidx.benchmark.macro.CompilationMode
import androidx.benchmark.macro.StartupMode
import androidx.benchmark.macro.StartupTimingMetric
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class StartupBenchmark {
    @get:Rule
    val benchmarkRule = MacrobenchmarkRule()

    @Test
    fun startupColdTv() = benchmark(StartupMode.COLD, "com.bulusky.tv.tv")

    @Test
    fun startupWarmTv() = benchmark(StartupMode.WARM, "com.bulusky.tv.tv")

    @Test
    fun startupHotTv() = benchmark(StartupMode.HOT, "com.bulusky.tv.tv")

    private fun benchmark(mode: StartupMode, pkg: String) {
        benchmarkRule.measureRepeated(
            packageName = pkg,
            metrics = listOf(StartupTimingMetric()),
            compilationMode = CompilationMode.Partial(),
            iterations = 5,
            startupMode = mode
        ) {
            pressHome()
            startActivityAndWait()
        }
    }
}
