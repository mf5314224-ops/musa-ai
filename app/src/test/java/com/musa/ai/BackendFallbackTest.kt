package com.musa.ai

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/**
 * TEST_PLAN §3-د / §2-د — backend switching: fallback order
 * GPU → NPU → CPU.
 *
 * The order itself lives INLINE in [LlmEngineRepository.loadModel]
 * (LlmEngineRepository.kt): a `when` on [BackendChoice] builds the
 * attempt list — AUTO_GPU tries AUTO_GPU → NPU → CPU_ONLY, NPU tries
 * NPU → CPU_ONLY, CPU_ONLY tries CPU_ONLY. There is no extractable
 * pure function returning that list (the repository builds it inside
 * loadModel, and the engine is a private field, so no fake engine can
 * be injected to record the attempts). The order therefore cannot be
 * asserted by a unit test as written — it is pinned here only by the
 * failure contract around it, and must be verified by code inspection
 * of that `when` until the list is extracted into a testable function.
 *
 * What IS tested here, against the real [LlmEngineRepository]:
 *  - every choice fails cleanly (no crash, no half-loaded engine)
 *    when the model file is missing — the loop runs through all its
 *    attempts and ends in ERROR with no active backend (the P0 fix:
 *    a native Error from one backend must not abort the retry loop);
 *  - unload() resets the repository to NOT_LOADED with no backend;
 *  - the three [BackendChoice] values the order is built from, and
 *    the default choice (AUTO_GPU) a fresh [ChatUiState] carries.
 *
 * Runs under Robolectric (like ModelManagerResumeTest) for the
 * Context the repository needs; the model file is absent in the test
 * files dir, so [LlmEngine.load] fails fast on the file check before
 * touching any native code — no model, no network, no real keys.
 */
@RunWith(RobolectricTestRunner::class)
class BackendFallbackTest {

    private fun repository(): LlmEngineRepository =
        LlmEngineRepository(RuntimeEnvironment.getApplication())

    @Test
    fun autoGpu_missingModel_failsCleanlyWithNoActiveBackend() = runBlocking {
        val repo = repository()
        val result = repo.loadModel(ModelCatalog.DEFAULT, BackendChoice.AUTO_GPU)
        assertTrue(result.isFailure)
        assertEquals(EngineState.ERROR, repo.loadState.value)
        assertNull(repo.activeBackend)
        assertFalse(repo.isLoaded(ModelCatalog.DEFAULT.id))
    }

    @Test
    fun npu_missingModel_failsCleanlyWithNoActiveBackend() = runBlocking {
        val repo = repository()
        val result = repo.loadModel(ModelCatalog.DEFAULT, BackendChoice.NPU)
        assertTrue(result.isFailure)
        assertEquals(EngineState.ERROR, repo.loadState.value)
        assertNull(repo.activeBackend)
        assertFalse(repo.isLoaded(ModelCatalog.DEFAULT.id))
    }

    @Test
    fun cpuOnly_missingModel_failsCleanlyWithNoActiveBackend() = runBlocking {
        val repo = repository()
        val result = repo.loadModel(ModelCatalog.DEFAULT, BackendChoice.CPU_ONLY)
        assertTrue(result.isFailure)
        assertEquals(EngineState.ERROR, repo.loadState.value)
        assertNull(repo.activeBackend)
        assertFalse(repo.isLoaded(ModelCatalog.DEFAULT.id))
    }

    @Test
    fun loadFailure_isRepeatableAfterUnload() = runBlocking {
        // A failed load must leave the repository reusable: unload
        // resets the state, and a second load fails the same clean way
        // instead of crashing or reporting a stale backend.
        val repo = repository()
        assertTrue(repo.loadModel(ModelCatalog.DEFAULT, BackendChoice.AUTO_GPU).isFailure)
        repo.unload()
        assertEquals(EngineState.NOT_LOADED, repo.loadState.value)
        assertNull(repo.activeBackend)
        assertTrue(repo.loadModel(ModelCatalog.DEFAULT, BackendChoice.CPU_ONLY).isFailure)
        assertEquals(EngineState.ERROR, repo.loadState.value)
        assertNull(repo.activeBackend)
    }

    @Test
    fun unload_withoutLoad_resetsToNotLoaded() = runBlocking {
        val repo = repository()
        assertEquals(EngineState.NOT_LOADED, repo.loadState.value)
        repo.unload()
        assertEquals(EngineState.NOT_LOADED, repo.loadState.value)
        assertNull(repo.activeBackend)
    }

    @Test
    fun backendChoices_areExactlyAutoGpuNpuCpuOnly() {
        // The three values the fallback `when` in loadModel is built
        // from: AUTO_GPU (GPU → NPU → CPU), NPU (NPU → CPU), CPU_ONLY.
        val choices = BackendChoice.values().toList()
        assertEquals(3, choices.size)
        assertTrue(choices.contains(BackendChoice.AUTO_GPU))
        assertTrue(choices.contains(BackendChoice.NPU))
        assertTrue(choices.contains(BackendChoice.CPU_ONLY))
    }

    @Test
    fun defaultUiState_usesAutoGpuBackend() {
        // A fresh install starts on AUTO_GPU — the choice whose
        // fallback chain is GPU → NPU → CPU.
        assertEquals(BackendChoice.AUTO_GPU, ChatUiState().backend)
    }
}
