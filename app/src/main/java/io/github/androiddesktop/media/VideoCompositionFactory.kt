package io.github.androiddesktop.media

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.audio.SpeedProvider
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.Presentation
import androidx.media3.effect.ScaleAndRotateTransformation
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects

/** Media3 Composition is shared verbatim by preview and export. */
@OptIn(UnstableApi::class)
object VideoCompositionFactory {
    fun readClip(context: Context, uri: Uri, title: String): VideoClip {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(context, uri, null)
            var video: MediaFormat? = null
            var videoIndex = -1
            var hasAudio = false
            for (index in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(index)
                val mime = format.getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("video/") && video == null) { video = format; videoIndex = index }
                if (mime.startsWith("audio/")) hasAudio = true
            }
            val format = requireNotNull(video) { "文件没有可编辑的视频轨道" }
            val metadata = MediaMetadataRetriever()
            val duration: Long
            val rotation: Int
            try {
                metadata.setDataSource(context, uri)
                duration = requireNotNull(metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()) {
                    "无法读取视频时长"
                } * 1000
                rotation = metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toInt() ?: 0
            } finally { metadata.release() }
            extractor.selectTrack(videoIndex)
            val timestamps = ArrayList<Long>(8)
            while (timestamps.size < 8 && extractor.sampleTime >= 0) {
                timestamps += extractor.sampleTime
                if (!extractor.advance()) break
            }
            timestamps.sort()
            val frameDuration = timestamps.zipWithNext { a, b -> b - a }.filter { it > 0 }.minOrNull() ?: duration
            return VideoClip(0, uri, title, duration, format.getInteger(MediaFormat.KEY_WIDTH),
                format.getInteger(MediaFormat.KEY_HEIGHT), hasAudio, rotation, frameDurationUs = frameDuration)
        } finally { extractor.release() }
    }

    fun create(project: VideoEditorProject): Composition {
        require(project.clips.isNotEmpty()) { "至少添加一个视频片段" }
        val output = project.outputSize
        val items = project.clips.map { clip ->
            val media = MediaItem.Builder().setUri(clip.uri).setClippingConfiguration(
                MediaItem.ClippingConfiguration.Builder().setStartPositionUs(clip.startUs).setEndPositionUs(clip.endUs).build())
                .build()
            val effects = ArrayList<Effect>(2)
            if (clip.rotationDegrees != 0) effects += ScaleAndRotateTransformation.Builder()
                .setRotationDegrees(clip.rotationDegrees.toFloat()).build()
            if (clip.mirror) effects += ScaleAndRotateTransformation.Builder().setScale(-1f, 1f).build()
            if (clip.chromaKey != VideoChromaKey.Off) effects += ChromaEffect(clip.chromaKey)
            if (clip.grayscale) effects += androidx.media3.effect.RgbFilter.createGrayscaleFilter()
            val layout = if (clip.fillFrame) Presentation.LAYOUT_SCALE_TO_FIT_WITH_CROP else Presentation.LAYOUT_SCALE_TO_FIT
            effects += Presentation.createForWidthAndHeight(output.width, output.height, layout)
            val builder = EditedMediaItem.Builder(media).setDurationUs(clip.sourceDurationUs)
                .setRemoveAudio(clip.muted)
                .setEffects(Effects(emptyList(), effects))
            if (clip.speed != 1f) builder.setSpeed(object : SpeedProvider {
                override fun getSpeed(timeUs: Long) = clip.speed
                override fun getNextSpeedChangeTimeUs(timeUs: Long) = C.TIME_UNSET
            })
            builder.build()
        }
        val tracks = if (project.clips.any { it.hasAudio && !it.muted }) setOf(C.TRACK_TYPE_VIDEO, C.TRACK_TYPE_AUDIO) else setOf(C.TRACK_TYPE_VIDEO)
        return Composition.Builder(EditedMediaItemSequence.Builder(tracks).addItems(items).build()).build()
    }
}
