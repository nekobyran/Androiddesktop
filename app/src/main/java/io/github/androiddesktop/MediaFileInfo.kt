package io.github.androiddesktop

import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Reads only values reported by the device's platform media implementation. */
internal object MediaFileInfo {
    fun read(file: File, requestedPath: String): JSONObject {
        val retriever = MediaMetadataRetriever()
        val info: JSONObject
        try {
            retriever.setDataSource(file.absolutePath)
            fun value(key: Int): Any = retriever.extractMetadata(key) ?: JSONObject.NULL
            fun number(key: Int): Any = retriever.extractMetadata(key)?.toLongOrNull() ?: JSONObject.NULL
            info = JSONObject().put("ok", true).put("exitCode", 0).put("path", requestedPath)
                .put("mimeType", value(MediaMetadataRetriever.METADATA_KEY_MIMETYPE))
                .put("durationMs", number(MediaMetadataRetriever.METADATA_KEY_DURATION))
                .put("trackCount", number(MediaMetadataRetriever.METADATA_KEY_NUM_TRACKS))
                .put("hasAudio", if (retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO) != null) true else JSONObject.NULL)
                .put("hasVideo", if (retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO) != null) true else JSONObject.NULL)
                .put("videoWidth", number(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH))
                .put("videoHeight", number(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT))
                .put("videoRotation", number(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION))
        } finally {
            retriever.release()
        }

        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(file.absolutePath)
            val tracks = JSONArray()
            for (index in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(index)
                fun integer(key: String): Any = if (format.containsKey(key)) format.getInteger(key) else JSONObject.NULL
                fun long(key: String): Any = if (format.containsKey(key)) format.getLong(key) else JSONObject.NULL
                tracks.put(JSONObject().put("index", index)
                    .put("mimeType", format.getString(MediaFormat.KEY_MIME) ?: JSONObject.NULL)
                    .put("durationUs", long(MediaFormat.KEY_DURATION))
                    .put("width", integer(MediaFormat.KEY_WIDTH))
                    .put("height", integer(MediaFormat.KEY_HEIGHT))
                    .put("sampleRate", integer(MediaFormat.KEY_SAMPLE_RATE))
                    .put("channelCount", integer(MediaFormat.KEY_CHANNEL_COUNT))
                    .put("language", format.getString(MediaFormat.KEY_LANGUAGE) ?: JSONObject.NULL))
            }
            info.put("tracks", tracks).put("tracksError", JSONObject.NULL)
        } catch (error: Exception) {
            info.put("tracks", JSONObject.NULL).put("tracksError", error.message ?: error.javaClass.simpleName)
        } finally {
            extractor.release()
        }
        return info
    }
}
