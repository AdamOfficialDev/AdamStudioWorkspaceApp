package com.adamstudio.workspace

import android.graphics.PixelFormat
import android.media.FakeTestImage
import android.media.Image
import android.media.ImageReader
import com.adamstudio.workspace.service.LiveScreenFrameEncoder
import com.adamstudio.workspace.service.LiveScreenShareBridge
import com.adamstudio.workspace.service.LiveScreenShareService
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.annotation.RealObject
import org.robolectric.shadow.api.Shadow
import java.util.Collections
import java.util.IdentityHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * Regression tests for the fatal crash:
 * `java.lang.IllegalStateException: Image is already closed`
 * at `ImageReader$SurfaceImage$SurfacePlane.getBuffer` on thread `adam-live-screen`.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], shadows = [LiveScreenShareImageLifecycleTest.FakeImageReaderShadow::class])
class LiveScreenShareImageLifecycleTest {

    class ReaderState(
        val acquireCount: AtomicInteger = AtomicInteger(0),
        val closeCount: AtomicInteger = AtomicInteger(0),
        val listenerClearedCount: AtomicInteger = AtomicInteger(0),
    )

    @Implements(ImageReader::class)
    class FakeImageReaderShadow {
        @RealObject
        private lateinit var realReader: ImageReader

        @Implementation
        protected fun __constructor__() {}

        @Implementation
        protected fun acquireLatestImage(): Image? {
            stateFor(realReader).acquireCount.incrementAndGet()
            return nextImageProvider?.invoke()
        }

        @Implementation
        protected fun setOnImageAvailableListener(
            listener: ImageReader.OnImageAvailableListener?,
            handler: android.os.Handler?,
        ) {
            if (listener == null) {
                stateFor(realReader).listenerClearedCount.incrementAndGet()
            }
        }

        @Implementation
        protected fun close() {
            stateFor(realReader).closeCount.incrementAndGet()
            onCloseHook?.invoke(realReader)
        }

        companion object {
            private val states: MutableMap<ImageReader, ReaderState> =
                Collections.synchronizedMap(IdentityHashMap())

            @Volatile
            var nextImageProvider: (() -> Image?)? = null

            @Volatile
            var onCloseHook: ((ImageReader) -> Unit)? = null

            fun stateFor(reader: ImageReader): ReaderState =
                states.getOrPut(reader) { ReaderState() }

            @Implementation
            @JvmStatic
            fun newInstance(width: Int, height: Int, format: Int, maxImages: Int): ImageReader {
                return Shadow.newInstanceOf(ImageReader::class.java).also {
                    states[it] = ReaderState()
                }
            }

            fun reset() {
                nextImageProvider = null
                onCloseHook = null
                states.clear()
            }
        }
    }

    private lateinit var service: LiveScreenShareService

    @Before
    fun setUp() {
        FakeImageReaderShadow.reset()
        LiveScreenShareBridge.onFrameArgb = null
        LiveScreenShareBridge.onFrameEncoded = null
        LiveScreenShareBridge.setPrivacyPaused(false)
        LiveScreenShareBridge.forceNextFrame.set(false)
        LiveScreenShareBridge.setSharingActive(false)
        service = LiveScreenShareService()
    }

    @After
    fun tearDown() {
        service.teardownCapture()
        LiveScreenShareBridge.onFrameArgb = null
        LiveScreenShareBridge.onFrameEncoded = null
        LiveScreenShareBridge.setPrivacyPaused(false)
        LiveScreenShareBridge.forceNextFrame.set(false)
        LiveScreenShareBridge.setSharingActive(false)
        FakeImageReaderShadow.reset()
    }

    private fun installActiveReader(reader: ImageReader, generation: Long) {
        val readerField = LiveScreenShareService::class.java.getDeclaredField("imageReader")
        readerField.isAccessible = true
        readerField.set(service, reader)

        val genField = LiveScreenShareService::class.java.getDeclaredField("captureGeneration")
        genField.isAccessible = true
        (genField.get(service) as AtomicLong).set(generation)
    }

    private fun getActiveGeneration(): Long {
        val genField = LiveScreenShareService::class.java.getDeclaredField("captureGeneration")
        genField.isAccessible = true
        return (genField.get(service) as AtomicLong).get()
    }

    @Test
    fun `extractArgbPixels and encodeImageToJpeg return null when Image is already closed`() {
        val scratch = LiveScreenFrameEncoder.FrameScratch()
        val closedBufferImage = FakeTestImage(throwOnGetBuffer = true)

        assertNull(LiveScreenFrameEncoder.extractArgbPixels(closedBufferImage, scratch))
        assertNull(LiveScreenFrameEncoder.encodeImageToJpeg(closedBufferImage, jpegQuality = 80, scratch = scratch))

        val closedPlanesImage = FakeTestImage().apply { close() }
        assertNull(LiveScreenFrameEncoder.extractArgbPixels(closedPlanesImage, scratch))
        assertNull(LiveScreenFrameEncoder.encodeImageToJpeg(closedPlanesImage, jpegQuality = 80, scratch = scratch))
        scratch.release()
    }

    @Test
    fun `handleImageAvailable catches Image is already closed from getBuffer and closes image cleanly`() {
        val reader = ImageReader.newInstance(8, 8, PixelFormat.RGBA_8888, 2)
        val gen = 7L
        installActiveReader(reader, gen)

        val badImage = FakeTestImage(throwOnGetBuffer = true)
        FakeImageReaderShadow.nextImageProvider = { badImage }
        val callbackCalled = AtomicBoolean(false)
        LiveScreenShareBridge.onFrameArgb = { _, _, _ ->
            callbackCalled.set(true)
            true
        }

        // Exact crash condition from stack trace must not throw.
        service.handleImageAvailable(reader, gen)

        assertTrue("Image must still be closed in finally", badImage.closed.get())
        assertFalse("No frame callback should fire on invalidated image", callbackCalled.get())
    }

    @Test
    fun `handleImageAvailable ignores stale reader or generation after teardownCapture`() {
        val oldReader = ImageReader.newInstance(8, 8, PixelFormat.RGBA_8888, 2)
        val newReader = ImageReader.newInstance(8, 8, PixelFormat.RGBA_8888, 2)
        val oldState = FakeImageReaderShadow.stateFor(oldReader)
        val newState = FakeImageReaderShadow.stateFor(newReader)
        val gen = 3L
        installActiveReader(oldReader, gen)

        val callbackCalled = AtomicBoolean(false)
        LiveScreenShareBridge.onFrameArgb = { _, _, _ ->
            callbackCalled.set(true)
            true
        }
        FakeImageReaderShadow.nextImageProvider = { FakeTestImage() }

        // Wrong reader instance must be ignored immediately without acquiring.
        service.handleImageAvailable(newReader, gen)
        assertEquals(0, newState.acquireCount.get())

        // After teardownCapture, old queued callbacks must not acquire or close anything again.
        service.teardownCapture()
        assertEquals(1, oldState.closeCount.get())
        assertEquals(1, oldState.listenerClearedCount.get())
        assertTrue(getActiveGeneration() > gen)

        service.handleImageAvailable(oldReader, gen)
        assertEquals(0, oldState.acquireCount.get())
        assertFalse(callbackCalled.get())

        // Even if a new reader is installed, callbacks from the old generation are ignored.
        installActiveReader(oldReader, gen + 1L)
        service.handleImageAvailable(oldReader, gen)
        assertEquals(0, oldState.acquireCount.get())
        assertFalse(callbackCalled.get())
    }

    @Test
    fun `teardownCapture waits for in-flight handleImageAvailable read before closing reader`() {
        val reader = ImageReader.newInstance(8, 8, PixelFormat.RGBA_8888, 2)
        val readerState = FakeImageReaderShadow.stateFor(reader)
        val gen = 10L
        installActiveReader(reader, gen)

        val enteredRead = CountDownLatch(1)
        val allowFinishRead = CountDownLatch(1)
        val readerClosedDuringRead = AtomicBoolean(false)
        val closeCompleted = CountDownLatch(1)
        val workerError = AtomicReference<Throwable?>(null)

        val activeImage = FakeTestImage(
            onGetBuffer = {
                enteredRead.countDown()
                allowFinishRead.await(2, TimeUnit.SECONDS)
                if (readerState.closeCount.get() > 0) {
                    readerClosedDuringRead.set(true)
                }
            },
        )
        FakeImageReaderShadow.nextImageProvider = { activeImage }
        FakeImageReaderShadow.onCloseHook = { closedReader ->
            if (closedReader === reader) {
                closeCompleted.countDown()
            }
        }
        LiveScreenShareBridge.onFrameArgb = { _, _, _ -> true }

        val executor = Executors.newFixedThreadPool(2)
        try {
            val frameFuture = executor.submit {
                try {
                    service.handleImageAvailable(reader, gen)
                } catch (t: Throwable) {
                    workerError.set(t)
                }
            }
            assertTrue("Worker should enter getBuffer()", enteredRead.await(2, TimeUnit.SECONDS))

            val teardownFuture = executor.submit {
                service.teardownCapture()
            }

            // While worker is still inside getBuffer(), reader.close() must NOT have executed yet.
            assertFalse(
                "teardownCapture must wait for in-flight image read before closing ImageReader",
                closeCompleted.await(150, TimeUnit.MILLISECONDS),
            )

            allowFinishRead.countDown()
            frameFuture.get(2, TimeUnit.SECONDS)
            teardownFuture.get(2, TimeUnit.SECONDS)

            assertNull("Worker must not throw: ${workerError.get()}", workerError.get())
            assertFalse("Reader must not close while getBuffer() is active", readerClosedDuringRead.get())
            assertTrue("Image must be closed after read completes", activeImage.closed.get())
            assertEquals(1, readerState.closeCount.get())
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun `frame callback executes outside lock so re-entrant teardown does not deadlock and skips stale commit`() {
        val reader = ImageReader.newInstance(8, 8, PixelFormat.RGBA_8888, 2)
        val readerState = FakeImageReaderShadow.stateFor(reader)
        val gen = 21L
        installActiveReader(reader, gen)

        val image = FakeTestImage(pixelFill = 0x55)
        FakeImageReaderShadow.nextImageProvider = { image }
        LiveScreenShareBridge.forceNextFrame.set(true)

        val callbackCount = AtomicInteger(0)
        LiveScreenShareBridge.onFrameArgb = { pixels, width, height ->
            callbackCount.incrementAndGet()
            assertEquals(8, width)
            assertEquals(8, height)
            assertEquals(64, pixels.size)
            // Calling teardownCapture directly inside the callback must not deadlock.
            service.teardownCapture()
            true
        }

        val executor = Executors.newSingleThreadExecutor()
        try {
            executor.submit { service.handleImageAvailable(reader, gen) }.get(2, TimeUnit.SECONDS)
        } finally {
            executor.shutdownNow()
        }

        assertEquals(1, callbackCount.get())
        assertTrue("Image must be closed before callback runs", image.closed.get())
        assertEquals(1, readerState.closeCount.get())
        // Stale frame callback after teardown must NOT clear forceNextFrame or commit signature.
        assertTrue("Stale frame must not clear forceNextFrame", LiveScreenShareBridge.forceNextFrame.get())
    }

    @Test
    fun `happy path commits frame state on enqueue true and arms retry on enqueue false`() {
        val reader = ImageReader.newInstance(8, 8, PixelFormat.RGBA_8888, 2)
        val gen = 30L
        installActiveReader(reader, gen)

        val firstImage = FakeTestImage(pixelFill = 0x33)
        FakeImageReaderShadow.nextImageProvider = { firstImage }
        LiveScreenShareBridge.forceNextFrame.set(true)

        val seenWidths = mutableListOf<Int>()
        LiveScreenShareBridge.onFrameArgb = { _, width, _ ->
            seenWidths.add(width)
            false // simulate backpressure drop
        }

        service.handleImageAvailable(reader, gen)
        assertEquals(listOf(8), seenWidths)
        assertTrue("Backpressure drop must keep forceNextFrame armed", LiveScreenShareBridge.forceNextFrame.get())
        assertTrue(firstImage.closed.get())

        val secondImage = FakeTestImage(pixelFill = 0x77)
        FakeImageReaderShadow.nextImageProvider = { secondImage }
        LiveScreenShareBridge.onFrameArgb = { _, width, _ ->
            seenWidths.add(width)
            true // simulate successful enqueue
        }

        service.handleImageAvailable(reader, gen)
        assertEquals(listOf(8, 8), seenWidths)
        assertFalse("Successful forced frame must clear forceNextFrame", LiveScreenShareBridge.forceNextFrame.get())
        assertTrue(secondImage.closed.get())
        assertNotNull(LiveScreenShareBridge.latestFrameJpegProvider)
    }
}
