package android.media

import android.graphics.PixelFormat
import android.graphics.Rect
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean

class FakeTestImage(
    private val imgWidth: Int = 8,
    private val imgHeight: Int = 8,
    private val throwOnGetBuffer: Boolean = false,
    private val throwOnGetBufferMessage: String = "Image is already closed",
    private val onGetBuffer: (() -> Unit)? = null,
    pixelFill: Byte = 0x40,
) : Image() {
    val closed = AtomicBoolean(false)
    private val backingBuffer: ByteBuffer = ByteBuffer.allocate(imgWidth * imgHeight * 4).apply {
        for (i in 0 until capacity()) put(pixelFill)
        rewind()
    }

    private val fakePlane = object : Plane() {
        override fun getRowStride(): Int = imgWidth * 4
        override fun getPixelStride(): Int = 4
        override fun getBuffer(): ByteBuffer {
            onGetBuffer?.invoke()
            if (throwOnGetBuffer || closed.get()) {
                throw IllegalStateException(throwOnGetBufferMessage)
            }
            return backingBuffer
        }
    }

    override fun getFormat(): Int = PixelFormat.RGBA_8888
    override fun getWidth(): Int = imgWidth
    override fun getHeight(): Int = imgHeight
    override fun getTimestamp(): Long = 1L
    override fun getCropRect(): Rect = Rect(0, 0, imgWidth, imgHeight)
    override fun setCropRect(rect: Rect?) {}
    override fun getPlanes(): Array<Plane> {
        if (closed.get()) throw IllegalStateException("Image is already closed")
        return arrayOf(fakePlane)
    }

    override fun close() {
        closed.set(true)
    }
}
