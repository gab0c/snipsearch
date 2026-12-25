package com.snipsearch.extraction.ocr

import android.content.res.AssetFileDescriptor
import android.os.ParcelFileDescriptor
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.ConscryptMode
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.IntBuffer
import java.util.Collections
import java.util.concurrent.AbstractExecutorService
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
class PaddleOcrEngineLifecycleTest {
    @Test
    fun readModelSourceFallsBackToBytesOnSingleOpenStreamWhenMapThrows() {
        val prefix = ByteArray(17) { (it + 1).toByte() }
        val payload = ByteArray(64) { (0x40 + it).toByte() }
        val suffix = ByteArray(13) { (0x90 + it).toByte() }
        val temp = File.createTempFile("snip-model-source-", ".bin")
        try {
            temp.writeBytes(prefix + payload + suffix)

            // 1. Mapped fast path uses one open stream and slices [startOffset, startOffset + length).
            val mappedOpens = AtomicInteger()
            ParcelFileDescriptor.open(temp, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                val afd = SingleOpenAssetFileDescriptor(pfd, prefix.size.toLong(), payload.size.toLong(), mappedOpens)
                val source = PaddleOcrEngine.readModelSource(afd)
                try {
                    assertEquals(1, mappedOpens.get())
                    assertTrue(source is PaddleOcrEngine.ModelSource.Mapped)
                    val buf = (source as PaddleOcrEngine.ModelSource.Mapped).buffer.duplicate()
                    val actual = ByteArray(payload.size)
                    buf.get(actual)
                    assertArrayEquals(payload, actual)
                } finally {
                    source.close()
                }
            }

            // 2. When FileChannel.map throws, fallback reads from the SAME open stream without reopening FD.
            val fallbackOpens = AtomicInteger()
            ParcelFileDescriptor.open(temp, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                val afd = SingleOpenAssetFileDescriptor(pfd, prefix.size.toLong(), payload.size.toLong(), fallbackOpens)
                val source = PaddleOcrEngine.readModelSource(
                    afd = afd,
                    mapChannel = { _, _, _ -> throw IOException("mmap unsupported") },
                )
                assertEquals(1, fallbackOpens.get())
                assertTrue(source is PaddleOcrEngine.ModelSource.Bytes)
                val bytesSource = source as PaddleOcrEngine.ModelSource.Bytes
                assertArrayEquals(payload, bytesSource.data)
                bytesSource.close()
                assertTrue(bytesSource.data.all { it == 0.toByte() })
            }

            // 3. Short read throws and still only opens once.
            val shortOpens = AtomicInteger()
            ParcelFileDescriptor.open(temp, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                val afd = SingleOpenAssetFileDescriptor(
                    pfd = pfd,
                    startOffset = prefix.size.toLong(),
                    length = (payload.size + suffix.size + 16).toLong(),
                    openCount = shortOpens,
                )
                var threw = false
                try {
                    PaddleOcrEngine.readModelSource(
                        afd = afd,
                        mapChannel = { _, _, _ -> throw IOException("mmap unsupported") },
                    )
                } catch (_: IllegalArgumentException) {
                    threw = true
                }
                assertTrue(threw)
                assertEquals(1, shortOpens.get())
            }
        } finally {
            temp.delete()
        }
    }

    @Test
    fun executeAndAwaitAllJoinsSubmittedWorkersBeforeThrowingOnPartialSubmissionFailure() {
        val backing = Executors.newFixedThreadPool(2)
        val started = CountDownLatch(2)
        val release = CountDownLatch(1)
        val finished = AtomicInteger()
        val aborted = AtomicBoolean(false)
        val failingExecutor = RejectAfterNExecutor(backing, limit = 2)
        val thrown = AtomicReference<Throwable?>()
        val callerDone = CountDownLatch(1)
        try {
            val caller = Thread {
                try {
                    PaddleOcrEngine.executeAndAwaitAll(
                        executor = failingExecutor,
                        taskCount = 4,
                        onAbort = { aborted.set(true) },
                    ) {
                        started.countDown()
                        assertTrue(release.await(5, TimeUnit.SECONDS))
                        finished.incrementAndGet()
                    }
                } catch (t: Throwable) {
                    thrown.set(t)
                } finally {
                    callerDone.countDown()
                }
            }
            caller.start()
            assertTrue(started.await(5, TimeUnit.SECONDS))
            // Submission #3 threw, so onAbort must have fired, yet caller must stay blocked until workers finish.
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2)
            while (!aborted.get() && System.nanoTime() < deadline) Thread.sleep(5)
            assertTrue(aborted.get())
            assertFalse(callerDone.await(50, TimeUnit.MILLISECONDS))

            release.countDown()
            assertTrue(callerDone.await(5, TimeUnit.SECONDS))
            assertEquals(2, finished.get())
            assertTrue(thrown.get() is RejectedExecutionException)
        } finally {
            release.countDown()
            PaddleOcrEngine.shutdownAndAwaitUninterruptibly(backing)
        }
    }

    @Test
    fun executeAndAwaitAllJoinsRunningWorkersAndRestoresInterruptFlagOnInterruptedAwait() {
        val backing = Executors.newFixedThreadPool(2)
        val started = CountDownLatch(2)
        val release = CountDownLatch(1)
        val finished = AtomicInteger()
        val aborted = AtomicBoolean(false)
        val thrown = AtomicReference<Throwable?>()
        val interruptPreserved = AtomicBoolean(false)
        val callerDone = CountDownLatch(1)
        try {
            val caller = Thread {
                try {
                    PaddleOcrEngine.executeAndAwaitAll(
                        executor = backing,
                        taskCount = 2,
                        onAbort = { aborted.set(true) },
                    ) {
                        started.countDown()
                        assertTrue(release.await(5, TimeUnit.SECONDS))
                        finished.incrementAndGet()
                    }
                } catch (t: Throwable) {
                    thrown.set(t)
                    interruptPreserved.set(Thread.currentThread().isInterrupted)
                } finally {
                    Thread.interrupted()
                    callerDone.countDown()
                }
            }
            caller.start()
            assertTrue(started.await(5, TimeUnit.SECONDS))
            caller.interrupt()

            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2)
            while (!aborted.get() && System.nanoTime() < deadline) Thread.sleep(5)
            assertTrue(aborted.get())
            // Caller must NOT unwind while workers are still running.
            assertFalse(callerDone.await(50, TimeUnit.MILLISECONDS))

            release.countDown()
            assertTrue(callerDone.await(5, TimeUnit.SECONDS))
            assertEquals(2, finished.get())
            assertTrue(thrown.get() is InterruptedException)
            assertTrue(interruptPreserved.get())
        } finally {
            release.countDown()
            PaddleOcrEngine.shutdownAndAwaitUninterruptibly(backing)
        }
    }

    @Test
    fun fillDetectorInputDrainsSubmittedSlicesOnPartialSubmissionFailure() {
        val backing = Executors.newFixedThreadPool(2)
        val failingExecutor = RejectAfterNExecutor(backing, limit = 2)
        val width = 128
        val height = 128
        val detWidth = 64
        val detHeight = 64
        val argb = IntBuffer.wrap(IntArray(width * height) { 0xff336699.toInt() })
        val scratch = DirectFloatScratch()
        val input = ByteBuffer.allocateDirect(3 * detWidth * detHeight * Float.SIZE_BYTES)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
        try {
            var threw = false
            try {
                PaddleOcrEngine.fillDetectorInput(
                    argb = argb,
                    width = width,
                    height = height,
                    stride = width,
                    detWidth = detWidth,
                    detHeight = detHeight,
                    scaleX = 2.0,
                    scaleY = 2.0,
                    input = input,
                    scratch = scratch,
                    isRgba = false,
                    executor = failingExecutor,
                    maxThreads = 4,
                )
            } catch (_: RejectedExecutionException) {
                threw = true
            }
            assertTrue(threw)
            // After fillDetectorInput unwinds, all submitted slices have completed so scrubbing is race-free.
            scratch.scrub(3 * detWidth * detHeight, usedRowWidth = detWidth)
            assertTrue(scratch.planarArray(3 * detWidth * detHeight).all { it == 0f })
        } finally {
            scratch.scrub()
            PaddleOcrEngine.zeroFloatBuffer(input)
            PaddleOcrEngine.shutdownAndAwaitUninterruptibly(backing)
        }
    }

    @Test
    fun openEngineResourcesCleansUpPartiallyOpenedResourcesOnEveryFailurePoint() {
        // 1. Failure in loadRecSource closes detSource.
        run {
            val detData = byteArrayOf(1, 2, 3, 4)
            val detSource = PaddleOcrEngine.ModelSource.Bytes(detData)
            assertThrows<IllegalStateException> {
                PaddleOcrEngine.openEngineResources<FakeCloseable, Unit>(
                    loadDetSource = { detSource },
                    loadRecSource = { error("rec load failed") },
                    loadDictBytes = { error("should not run") },
                    createRecExecutor = { error("should not run") },
                    openDetectorSession = { error("should not run") },
                    openRecognizerSession = { error("should not run") },
                    buildEngine = { error("should not run") },
                )
            }
            assertTrue(detData.all { it == 0.toByte() })
        }

        // 2. Failure in loadDictBytes closes detSource and recSource.
        run {
            val detData = byteArrayOf(1, 2, 3)
            val recData = byteArrayOf(4, 5, 6)
            assertThrows<IllegalStateException> {
                PaddleOcrEngine.openEngineResources<FakeCloseable, Unit>(
                    loadDetSource = { PaddleOcrEngine.ModelSource.Bytes(detData) },
                    loadRecSource = { PaddleOcrEngine.ModelSource.Bytes(recData) },
                    loadDictBytes = { error("dict load failed") },
                    createRecExecutor = { error("should not run") },
                    openDetectorSession = { error("should not run") },
                    openRecognizerSession = { error("should not run") },
                    buildEngine = { error("should not run") },
                )
            }
            assertTrue(detData.all { it == 0.toByte() })
            assertTrue(recData.all { it == 0.toByte() })
        }

        // 3. Failure in openDetectorSession cleans up detSource, recSource, dictBytes, and recExecutor.
        run {
            val detData = byteArrayOf(1, 2)
            val recData = byteArrayOf(3, 4)
            val dictData = "a\nb\n".toByteArray()
            lateinit var executor: ExecutorService
            assertThrows<IllegalStateException> {
                PaddleOcrEngine.openEngineResources<FakeCloseable, Unit>(
                    loadDetSource = { PaddleOcrEngine.ModelSource.Bytes(detData) },
                    loadRecSource = { PaddleOcrEngine.ModelSource.Bytes(recData) },
                    loadDictBytes = { dictData },
                    createRecExecutor = { Executors.newSingleThreadExecutor().also { executor = it } },
                    openDetectorSession = { error("det session failed") },
                    openRecognizerSession = { error("should not run") },
                    buildEngine = { error("should not run") },
                )
            }
            assertTrue(detData.all { it == 0.toByte() })
            assertTrue(recData.all { it == 0.toByte() })
            assertTrue(dictData.all { it == 0.toByte() })
            assertTrue(executor.isTerminated)
        }

        // 4. Failure in buildEngine while recInitThread is actively reading recSource joins recInitThread
        //    before cleanup and closes any opened recognizer session + detector session + executor.
        run {
            val detData = byteArrayOf(9, 8)
            val recData = byteArrayOf(7, 6)
            val dictData = "a\nb\n".toByteArray()
            val detSession = FakeCloseable()
            val recSession = FakeCloseable()
            lateinit var executor: ExecutorService
            val recEntered = CountDownLatch(1)
            val recRelease = CountDownLatch(1)
            val recSawNonZeroBytes = AtomicBoolean(false)
            val recExited = AtomicBoolean(false)

            val releaser = Thread {
                assertTrue(recEntered.await(5, TimeUnit.SECONDS))
                Thread.sleep(30)
                recRelease.countDown()
            }
            releaser.start()
            try {
                assertThrows<IllegalStateException> {
                    PaddleOcrEngine.openEngineResources<FakeCloseable, Unit>(
                        loadDetSource = { PaddleOcrEngine.ModelSource.Bytes(detData) },
                        loadRecSource = { PaddleOcrEngine.ModelSource.Bytes(recData) },
                        loadDictBytes = { dictData },
                        createRecExecutor = { Executors.newSingleThreadExecutor().also { executor = it } },
                        openDetectorSession = { detSession to false },
                        openRecognizerSession = { source ->
                            recEntered.countDown()
                            assertTrue(recRelease.await(5, TimeUnit.SECONDS))
                            // Must still see un-scrubbed bytes while recInitThread is active.
                            val bytes = (source as PaddleOcrEngine.ModelSource.Bytes).data
                            recSawNonZeroBytes.set(bytes[0] == 7.toByte() && bytes[1] == 6.toByte())
                            recExited.set(true)
                            recSession
                        },
                        buildEngine = {
                            assertTrue(recEntered.await(5, TimeUnit.SECONDS))
                            error("scratch allocation failed after recInitThread started")
                        },
                    )
                }
            } finally {
                recRelease.countDown()
                releaser.join(5_000)
            }
            assertTrue(recSawNonZeroBytes.get())
            assertTrue(recExited.get())
            assertTrue(detData.all { it == 0.toByte() })
            assertTrue(recData.all { it == 0.toByte() })
            assertTrue(dictData.all { it == 0.toByte() })
            assertEquals(1, detSession.closes.get())
            assertEquals(1, recSession.closes.get())
            assertTrue(executor.isTerminated)
        }

        // 5. Failure in buildEngine AFTER recInitThread already completed recBundleFuture closes recSession too.
        run {
            val detSession = FakeCloseable()
            val recSession = FakeCloseable()
            lateinit var executor: ExecutorService
            assertThrows<IllegalStateException> {
                PaddleOcrEngine.openEngineResources<FakeCloseable, Unit>(
                    loadDetSource = { PaddleOcrEngine.ModelSource.Bytes(byteArrayOf(1)) },
                    loadRecSource = { PaddleOcrEngine.ModelSource.Bytes(byteArrayOf(2)) },
                    loadDictBytes = { "a\nb\n".toByteArray() },
                    createRecExecutor = { Executors.newSingleThreadExecutor().also { executor = it } },
                    openDetectorSession = { detSession to false },
                    openRecognizerSession = { recSession },
                    buildEngine = { resources ->
                        resources.recBundleFuture.get(5, TimeUnit.SECONDS)
                        error("post-completion failure")
                    },
                )
            }
            assertEquals(1, detSession.closes.get())
            assertEquals(1, recSession.closes.get())
            assertTrue(executor.isTerminated)
        }
    }

    @Test
    fun closeEngineResourcesJoinsInitAndTerminatesWorkersBeforeScrubAndCloseEvenWhenInterrupted() {
        val events = Collections.synchronizedList(mutableListOf<String>())
        val initClosed = AtomicBoolean(false)
        val initStarted = CountDownLatch(1)
        val initRelease = CountDownLatch(1)
        val recSession = FakeCloseable { events += "recSessionClosed" }
        val detSession = FakeCloseable { events += "detSessionClosed" }
        val recBundleFuture = CompletableFuture<PaddleOcrEngine.OpenedRecognizer<FakeCloseable>>()
        val recInitThread = Thread {
            initStarted.countDown()
            while (initRelease.count > 0) {
                try {
                    initRelease.await()
                } catch (_: InterruptedException) {
                    // Simulate native init that ignores interrupt until finished.
                }
            }
            recBundleFuture.complete(PaddleOcrEngine.OpenedRecognizer(recSession, CtcBeamDecoder(listOf("a", " "))))
            events += "recInitExited"
        }.apply { start() }

        val workerStarted = CountDownLatch(1)
        val workerRelease = CountDownLatch(1)
        val executor = Executors.newSingleThreadExecutor()
        executor.execute {
            workerStarted.countDown()
            while (workerRelease.count > 0) {
                try {
                    workerRelease.await()
                } catch (_: InterruptedException) {
                    // Simulate in-flight native work finishing before worker exits.
                }
            }
            events += "workerExited"
        }

        assertTrue(initStarted.await(5, TimeUnit.SECONDS))
        assertTrue(workerStarted.await(5, TimeUnit.SECONDS))

        val releaser = Thread {
            Thread.sleep(40)
            initRelease.countDown()
            Thread.sleep(40)
            workerRelease.countDown()
        }.apply { start() }

        var interruptPreserved = false
        try {
            // Caller is ALREADY interrupted (e.g. after executeAndAwaitAll restored interrupt flag).
            Thread.currentThread().interrupt()
            PaddleOcrEngine.closeEngineResources(
                initClosed = initClosed,
                recInitThread = recInitThread,
                recExecutor = executor,
                recBundleFuture = recBundleFuture,
                detector = detSession,
                scrubScratches = { events += "scrubbed" },
            )
            interruptPreserved = Thread.currentThread().isInterrupted
        } finally {
            Thread.interrupted()
            initRelease.countDown()
            workerRelease.countDown()
            releaser.join(5_000)
        }

        assertTrue(interruptPreserved)
        assertTrue(executor.isTerminated)
        assertEquals(1, recSession.closes.get())
        assertEquals(1, detSession.closes.get())
        val scrubIdx = events.indexOf("scrubbed")
        assertTrue("recInit must exit before scrub: $events", events.indexOf("recInitExited") in 0 until scrubIdx)
        assertTrue("worker must exit before scrub: $events", events.indexOf("workerExited") in 0 until scrubIdx)
        assertTrue("recSession must close after scrub: $events", events.indexOf("recSessionClosed") > scrubIdx)
        assertTrue("detSession must close after scrub: $events", events.indexOf("detSessionClosed") > scrubIdx)
    }

    private class FakeCloseable(
        private val onClose: () -> Unit = {},
    ) : AutoCloseable {
        val closes = AtomicInteger()
        override fun close() {
            closes.incrementAndGet()
            onClose()
        }
    }

    private class SingleOpenAssetFileDescriptor(
        pfd: ParcelFileDescriptor,
        startOffset: Long,
        length: Long,
        private val openCount: AtomicInteger,
    ) : AssetFileDescriptor(pfd, startOffset, length) {
        override fun createInputStream(): FileInputStream {
            if (openCount.incrementAndGet() > 1) {
                throw IOException("AssetFileDescriptor already closed after first createInputStream()")
            }
            return super.createInputStream()
        }
    }

    private class RejectAfterNExecutor(
        private val delegate: ExecutorService,
        private val limit: Int,
    ) : AbstractExecutorService() {
        private val count = AtomicInteger()

        override fun execute(command: Runnable) {
            if (count.incrementAndGet() > limit) {
                throw RejectedExecutionException("rejected submission #${count.get()}")
            }
            delegate.execute(command)
        }

        override fun shutdown() = delegate.shutdown()
        override fun shutdownNow(): List<Runnable> = delegate.shutdownNow()
        override fun isShutdown(): Boolean = delegate.isShutdown
        override fun isTerminated(): Boolean = delegate.isTerminated
        override fun awaitTermination(timeout: Long, unit: TimeUnit): Boolean = delegate.awaitTermination(timeout, unit)
    }

    private inline fun <reified T : Throwable> assertThrows(block: () -> Unit) {
        try {
            block()
        } catch (t: Throwable) {
            if (t is T) return
            throw AssertionError("Expected ${T::class.java.simpleName}, got ${t::class.java.simpleName}", t)
        }
        throw AssertionError("Expected ${T::class.java.simpleName} to be thrown")
    }

    @Test
    fun aScriptRecognizerStaysOpenOnlyWhileScansUseIt() {
        var opened = 0
        var closed = 0
        val recognizer = PaddleOcrEngine.LazyRecognizer {
            opened++
            PaddleOcrEngine.OpenedRecognizer(AutoCloseable { closed++ }, CtcBeamDecoder(listOf("a")))
        }
        repeat(2) {
            recognizer.get()
            recognizer.releaseUnlessUsed()
        }
        assertEquals(1 to 0, opened to closed)
        recognizer.releaseUnlessUsed()
        assertEquals(1 to 1, opened to closed)
        recognizer.get()
        recognizer.close()
        assertEquals(2 to 2, opened to closed)
        assertNull(recognizer.get())
    }
}
