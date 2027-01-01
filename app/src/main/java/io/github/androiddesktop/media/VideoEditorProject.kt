package io.github.androiddesktop.media

import android.net.Uri
import kotlin.math.roundToLong

data class VideoClip(
    val id: Long,
    val uri: Uri,
    val displayName: String,
    val sourceDurationUs: Long,
    val width: Int,
    val height: Int,
    val hasAudio: Boolean,
    val sourceRotation: Int = 0,
    val startUs: Long = 0L,
    val endUs: Long = sourceDurationUs,
    val speed: Float = 1f,
    val rotationDegrees: Int = 0,
    val frameDurationUs: Long = 33334,
    val muted: Boolean = false,
    val mirror: Boolean = false,
    val grayscale: Boolean = false,
    val fillFrame: Boolean = false,
    val chromaKey: VideoChromaKey = VideoChromaKey.Off,
) {
    init {
        require(sourceDurationUs > 0 && width > 0 && height > 0)
        require(startUs >= 0 && endUs <= sourceDurationUs && endUs > startUs)
        require(speed in 0.25f..4f && rotationDegrees in setOf(0, 90, 180, 270))
    }
    val outputDurationUs get() = ((endUs - startUs) / speed.toDouble()).roundToLong()
    val orientedWidth get() = if ((sourceRotation + rotationDegrees) % 180 == 0) width else height
    val orientedHeight get() = if ((sourceRotation + rotationDegrees) % 180 == 0) height else width
}

enum class VideoOutputResolution { Preserve, HD, FullHD, UltraHD }
data class VideoOutputSize(val width: Int, val height: Int)

data class VideoEditorProject(
    val clips: List<VideoClip> = emptyList(),
    val selectedClipId: Long? = null,
    val revision: Long = 0,
    val savedRevision: Long = 0,
    val outputResolution: VideoOutputResolution = VideoOutputResolution.Preserve,
    val savedClips: List<VideoClip> = emptyList(),
    val savedOutputResolution: VideoOutputResolution = VideoOutputResolution.Preserve,
    private val nextClipId: Long = 1,
) {
    val isDirty get() = clips != savedClips || outputResolution != savedOutputResolution
    val selected get() = clips.firstOrNull { it.id == selectedClipId }
    val durationUs get() = clips.sumOf { it.outputDurationUs }
    val outputSize: VideoOutputSize get() {
        require(clips.isNotEmpty())
        val width = clips.maxOf { it.orientedWidth }
        val height = clips.maxOf { it.orientedHeight }
        if (outputResolution == VideoOutputResolution.Preserve) return VideoOutputSize(width, height)
        val landscape = when (outputResolution) {
            VideoOutputResolution.HD -> VideoOutputSize(1280, 720)
            VideoOutputResolution.FullHD -> VideoOutputSize(1920, 1080)
            VideoOutputResolution.UltraHD -> VideoOutputSize(3840, 2160)
            VideoOutputResolution.Preserve -> error("Preserve uses source geometry")
        }
        return if (height > width) VideoOutputSize(landscape.height, landscape.width) else landscape
    }

    fun add(clip: VideoClip) = copy(clips = clips + clip.copy(id = nextClipId), selectedClipId = nextClipId,
        revision = revision + 1, nextClipId = nextClipId + 1)
    fun select(id: Long): VideoEditorProject { require(clips.any { it.id == id }); return copy(selectedClipId = id) }
    fun update(clip: VideoClip): VideoEditorProject {
        require(clips.any { it.id == clip.id })
        if (clips.first { it.id == clip.id } == clip) return this
        return copy(clips = clips.map { if (it.id == clip.id) clip else it }, revision = revision + 1)
    }
    fun duplicate(id: Long): VideoEditorProject {
        val index = clips.indexOfFirst { it.id == id }
        require(index >= 0)
        val ordered = clips.toMutableList()
        ordered.add(index + 1, clips[index].copy(id = nextClipId))
        return copy(clips = ordered, selectedClipId = nextClipId, nextClipId = nextClipId + 1, revision = revision + 1)
    }

    fun move(id: Long, delta: Int): VideoEditorProject {
        val from = clips.indexOfFirst { it.id == id }; require(from >= 0)
        val target = (from + delta).coerceIn(0, clips.lastIndex)
        if (from == target) return this
        val ordered = clips.toMutableList(); ordered.add(target, ordered.removeAt(from))
        return copy(clips = ordered, revision = revision + 1)
    }
    fun remove(id: Long): VideoEditorProject {
        val index = clips.indexOfFirst { it.id == id }; require(index >= 0)
        val remaining = clips.filter { it.id != id }
        return copy(clips = remaining, selectedClipId = remaining.getOrNull(index.coerceAtMost(remaining.lastIndex))?.id,
            revision = revision + 1)
    }
    fun split(id: Long, sourcePositionUs: Long): VideoEditorProject {
        val index = clips.indexOfFirst { it.id == id }; require(index >= 0)
        val clip = clips[index]
        require(sourcePositionUs > clip.startUs && sourcePositionUs < clip.endUs) { "请把播放头移到所选片段内部" }
        val ordered = clips.toMutableList()
        ordered[index] = clip.copy(endUs = sourcePositionUs)
        ordered.add(index + 1, clip.copy(id = nextClipId, startUs = sourcePositionUs))
        return copy(clips = ordered, selectedClipId = nextClipId, revision = revision + 1, nextClipId = nextClipId + 1)
    }
    fun offsetUs(id: Long): Long {
        val index = clips.indexOfFirst { it.id == id }; require(index >= 0)
        return clips.take(index).sumOf { it.outputDurationUs }
    }
    fun setOutputResolution(value: VideoOutputResolution) = if (value == outputResolution) this
        else copy(outputResolution = value, revision = revision + 1)
    fun markExported(exportedRevision: Long, exportedClips: List<VideoClip>, resolution: VideoOutputResolution) =
        copy(savedRevision = exportedRevision, savedClips = exportedClips, savedOutputResolution = resolution)
}
