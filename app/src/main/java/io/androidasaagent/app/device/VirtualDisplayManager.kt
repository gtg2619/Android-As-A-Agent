package io.androidasaagent.app.device

import android.content.Context
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import io.androidasaagent.app.core.AgentLogger
import kotlinx.serialization.Serializable
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.ConcurrentHashMap

@Serializable
data class VirtualDisplayInfo(
    val ok: Boolean,
    val displayId: Int = -1,
    val name: String = "",
    val width: Int = 0,
    val height: Int = 0,
    val dpi: Int = 0,
    val ownerTag: String = "",
    val error: String = ""
)

class VirtualDisplayManager(private val context: Context) {
    companion object {
        private const val TAG = "VirtualDisplayManager"
        private const val MAX_CONCURRENT_VIRTUAL_DISPLAYS = 3
    }

    private data class ManagedDisplay(
        val displayId: Int,
        val name: String,
        val width: Int,
        val height: Int,
        val dpi: Int,
        val ownerTag: String,
        val virtualDisplay: VirtualDisplay,
        val imageReader: ImageReader
    )

    private val displayManager = context.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
    private val displays = ConcurrentHashMap<Int, ManagedDisplay>()
    private val handlerThread = HandlerThread("AAA-VirtualDisplay").apply { start() }
    private val handler = Handler(handlerThread.looper)

    fun create(
        width: Int = 720,
        height: Int = 1600,
        dpi: Int = 320,
        name: String = "aaa_vdisp_${System.currentTimeMillis() % 10000}",
        ownerTag: String = "manual"
    ): VirtualDisplayInfo {
        if (displays.size >= MAX_CONCURRENT_VIRTUAL_DISPLAYS) {
            return VirtualDisplayInfo(
                ok = false,
                error = "Max concurrent virtual displays ($MAX_CONCURRENT_VIRTUAL_DISPLAYS) reached; destroy existing ones first."
            )
        }
        return try {
            val reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
            // Public + own content + destroy content on removal (1 << 8) so destroying the
            // virtual display never reparents background activities onto the user's foreground screen.
            val destroyContentOnRemoval = 1 shl 8
            val flags = DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC or
                DisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION or
                DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY or
                destroyContentOnRemoval
            val vd = displayManager.createVirtualDisplay(
                name,
                width,
                height,
                dpi,
                reader.surface,
                flags,
                null,
                handler
            )
            val id = vd.display.displayId
            displays[id] = ManagedDisplay(id, name, width, height, dpi, ownerTag, vd, reader)
            AgentLogger.i(TAG, "Created virtual display id=$id (${width}x${height}@${dpi}dpi) owner=$ownerTag")
            VirtualDisplayInfo(
                ok = true,
                displayId = id,
                name = name,
                width = width,
                height = height,
                dpi = dpi,
                ownerTag = ownerTag
            )
        } catch (e: Exception) {
            AgentLogger.e(TAG, "Failed to create virtual display", e)
            VirtualDisplayInfo(ok = false, error = e.message ?: "createVirtualDisplay failed")
        }
    }

    fun destroy(displayId: Int): VirtualDisplayInfo {
        val managed = displays.remove(displayId)
            ?: return VirtualDisplayInfo(ok = false, displayId = displayId, error = "Virtual display $displayId not found")
        runCatching { managed.virtualDisplay.release() }
        runCatching { managed.imageReader.close() }
        AgentLogger.i(TAG, "Destroyed virtual display id=$displayId owner=${managed.ownerTag}")
        return VirtualDisplayInfo(ok = true, displayId = displayId, name = managed.name, ownerTag = managed.ownerTag)
    }

    fun destroyAllForOwner(ownerTag: String): Int {
        val ids = displays.values.filter { it.ownerTag == ownerTag }.map { it.displayId }
        ids.forEach { destroy(it) }
        if (ids.isNotEmpty()) {
            AgentLogger.i(TAG, "RAII cleanup released ${ids.size} virtual display(s) for owner=$ownerTag")
        }
        return ids.size
    }

    fun destroyAll(): Int {
        val ids = displays.keys.toList()
        ids.forEach { destroy(it) }
        return ids.size
    }

    fun hasDisplay(displayId: Int): Boolean = displays.containsKey(displayId)

    fun getInfo(displayId: Int): VirtualDisplayInfo? = displays[displayId]?.let {
        VirtualDisplayInfo(true, it.displayId, it.name, it.width, it.height, it.dpi, it.ownerTag)
    }

    fun list(): List<VirtualDisplayInfo> = displays.values.map {
        VirtualDisplayInfo(true, it.displayId, it.name, it.width, it.height, it.dpi, it.ownerTag)
    }

    fun capturePng(displayId: Int, outFile: File): Pair<Boolean, String> {
        val managed = displays[displayId] ?: return false to "Virtual display $displayId not found"
        val image = managed.imageReader.acquireLatestImage()
            ?: return false to "No frame rendered on virtual display $displayId yet"
        return try {
            val plane = image.planes[0]
            val buffer = plane.buffer
            val pixelStride = plane.pixelStride
            val rowStride = plane.rowStride
            val rowPadding = rowStride - pixelStride * managed.width
            val bitmap = Bitmap.createBitmap(
                managed.width + rowPadding / pixelStride,
                managed.height,
                Bitmap.Config.ARGB_8888
            )
            bitmap.copyPixelsFromBuffer(buffer)
            val cropped = Bitmap.createBitmap(bitmap, 0, 0, managed.width, managed.height)
            FileOutputStream(outFile).use { fos ->
                cropped.compress(Bitmap.CompressFormat.PNG, 90, fos)
            }
            bitmap.recycle()
            cropped.recycle()
            true to outFile.absolutePath
        } catch (e: Exception) {
            false to (e.message ?: "capturePng failed")
        } finally {
            image.close()
        }
    }
}
