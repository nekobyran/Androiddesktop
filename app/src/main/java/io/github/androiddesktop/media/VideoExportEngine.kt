package io.github.androiddesktop.media

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.system.Os
import androidx.annotation.OptIn
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import java.io.File
import java.io.FileOutputStream
import java.util.ArrayDeque
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicBoolean

data class VideoExportResult(val width: Int, val height: Int, val durationUs: Long, val bytes: Long,
    val videoSamples: Int, val hasAudio: Boolean, val revision: Long, val rotationDegrees: Int = 0, val audioSamples: Int = 0)

class VideoExportTask internal constructor(internal val cancelAction: () -> Unit) {
    fun cancel() = cancelAction()
}

/** One encoder job for the whole app; waiting windows consume no codec or frame buffers. */
@OptIn(UnstableApi::class)
object VideoExportEngine {
    private val thread by lazy { HandlerThread("androiddesktop-video-export").apply { start() } }
    private val handler by lazy { Handler(thread.looper) }
    private val main = Handler(Looper.getMainLooper())
    private val queue = ArrayDeque<Job>()
    private var active: Job? = null

    private class Job(val context: Context, val project: VideoEditorProject, val target: Uri,
        val progress: (Int) -> Unit, val completed: (Result<VideoExportResult>) -> Unit) {
        val cancellation = MediaExportCancellation()
        val finished = AtomicBoolean(false)
        var transformer: Transformer? = null
        var temporary: File? = null
        var poll: Runnable? = null
    }

    fun export(context: Context, project: VideoEditorProject, target: Uri,
        progress: (Int) -> Unit = {}, completed: (Result<VideoExportResult>) -> Unit): VideoExportTask {
        val job = Job(context.applicationContext, project, target, progress, completed)
        handler.post { queue.addLast(job); main.post { progress(-1) }; pump() }
        return VideoExportTask {
            if (job.cancellation.cancel()) handler.post {
                if (active === job) { job.transformer?.cancel(); finish(job, Result.failure(CancellationException())) }
                else if (queue.remove(job)) finish(job, Result.failure(CancellationException()))
            }
        }
    }

    private fun pump() {
        if (active != null || queue.isEmpty()) return
        val job = queue.removeFirst(); active = job
        if (job.cancellation.isCancelled) { finish(job, Result.failure(CancellationException())); return }
        try {
            require(job.target.scheme == "file") { "请选择应用内文件夹作为导出位置" }
            val destination = File(requireNotNull(job.target.path)).canonicalFile
            require(destination.extension.equals("mp4", ignoreCase = true)) { "视频导出文件名需要 .mp4 后缀" }
            require(job.project.clips.none { it.uri == job.target || (it.uri.scheme == "file" &&
                File(requireNotNull(it.uri.path)).canonicalFile == destination) }) { "请保存到新文件，原片段将保留" }
            MediaSourceIdentity.requireDifferent(job.context, job.project.clips.map { it.uri }, destination)
            val directory = File(job.context.cacheDir, "video-editor-export").apply { mkdirs() }
            val temporary = File.createTempFile("composition-", ".mp4", directory)
            // Transformer requires a path it can create, rather than an already open output file.
            check(temporary.delete()); job.temporary = temporary
            val composition = VideoCompositionFactory.create(job.project)
            val transformer = Transformer.Builder(job.context).setLooper(thread.looper)
                .setVideoMimeType(MimeTypes.VIDEO_H264).setAudioMimeType(MimeTypes.AUDIO_AAC)
                .setEncoderFactory(DefaultEncoderFactory.Builder(job.context).setEnableFallback(false).build())
                .addListener(object : Transformer.Listener {
                    override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                        val result = runCatching {
                            checkCancelled(job)
                            val verified = inspect(temporary, job.project.revision)
                            require(verified.width > 0 && verified.height > 0 && verified.videoSamples > 0)
                            val outputSize = job.project.outputSize
                            require(verified.width == outputSize.width && verified.height == outputSize.height) {
                                "编码器输出 ${verified.width} × ${verified.height}，所选画布为 ${outputSize.width} × ${outputSize.height}"
                            }
                            val tolerance = maxOf(150000L, job.project.clips.maxOf { (it.frameDurationUs / it.speed).toLong() } + 50000)
                            require(kotlin.math.abs(verified.durationUs - job.project.durationUs) <= tolerance) {
                                "编码器输出时长 ${verified.durationUs} 微秒，剪辑时间线为 ${job.project.durationUs} 微秒"
                            }
                            require(job.project.clips.none { it.hasAudio && !it.muted } || (verified.hasAudio && verified.audioSamples > 0)) {
                                "导出文件缺少有效音轨"
                            }
                            commit(job, temporary, destination)
                            verified.copy(bytes = destination.length())
                        }
                        finish(job, result)
                    }
                    override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                        finish(job, Result.failure(exportException))
                    }
                }).build()
            job.transformer = transformer
            val holder = ProgressHolder()
            job.poll = object : Runnable {
                override fun run() {
                    if (job.finished.get()) return
                    val percentage = if (transformer.getProgress(holder) == Transformer.PROGRESS_STATE_AVAILABLE) holder.progress else 0
                    main.post { if (!job.finished.get()) job.progress(percentage) }
                    handler.postDelayed(this, 200)
                }
            }
            transformer.start(composition, temporary.path)
            handler.post(requireNotNull(job.poll))
        } catch (failure: Exception) { finish(job, Result.failure(failure)) }
    }

    private fun checkCancelled(job: Job) { if (job.cancellation.isCancelled) throw CancellationException() }

    private fun commit(job: Job, source: File, destination: File) {
        val temporary = File.createTempFile(".video-edit-", ".tmp", requireNotNull(destination.parentFile))
        try {
            source.inputStream().use { input -> FileOutputStream(temporary).use { output ->
                val buffer = ByteArray(65536)
                while (true) {
                    checkCancelled(job)
                    val count = input.read(buffer); if (count < 0) break
                    output.write(buffer, 0, count)
                }
                output.fd.sync()
            } }
            checkCancelled(job)
            MediaSourceIdentity.requireDifferent(job.context, job.project.clips.map { it.uri }, destination)
            job.cancellation.commit { Os.rename(temporary.path, destination.path) }
        } finally { temporary.delete() }
    }

    private fun finish(job: Job, result: Result<VideoExportResult>) {
        if (!job.finished.compareAndSet(false, true)) return
        job.poll?.let { handler.removeCallbacks(it) }
        job.temporary?.delete(); job.temporary = null; job.transformer = null
        if (active === job) active = null
        main.post { job.completed(result) }
        pump()
    }

    fun inspect(file: File, revision: Long = 0): VideoExportResult {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(file.path)
            var videoIndex = -1; var audioIndex = -1
            for (index in 0 until extractor.trackCount) {
                val mime = extractor.getTrackFormat(index).getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("video/") && videoIndex < 0) videoIndex = index
                if (mime.startsWith("audio/")) audioIndex = index
            }
            require(videoIndex >= 0) { "导出文件没有视频轨道" }
            val format = extractor.getTrackFormat(videoIndex)
            extractor.selectTrack(videoIndex)
            if (audioIndex >= 0) extractor.selectTrack(audioIndex)
            var samples = 0
            var audioSamples = 0
            var lastTime = 0L
            // AAC priming can precede time zero. The track index, not the timestamp, signals EOF.
            while (true) {
                when (extractor.sampleTrackIndex) {
                    -1 -> break
                    videoIndex -> {
                        samples++
                        lastTime = maxOf(lastTime, extractor.sampleTime)
                    }
                    audioIndex -> audioSamples++
                }
                if (!extractor.advance()) break
            }
            val duration = if (format.containsKey(MediaFormat.KEY_DURATION)) format.getLong(MediaFormat.KEY_DURATION) else lastTime
            // MP4 may represent a lossless quarter-turn in its track matrix. Report display geometry.
            val rotation = if (format.containsKey(MediaFormat.KEY_ROTATION)) format.getInteger(MediaFormat.KEY_ROTATION) else 0
            val codedWidth = format.getInteger(MediaFormat.KEY_WIDTH)
            val codedHeight = format.getInteger(MediaFormat.KEY_HEIGHT)
            return VideoExportResult(if (rotation % 180 == 0) codedWidth else codedHeight,
                if (rotation % 180 == 0) codedHeight else codedWidth,
                duration, file.length(), samples, audioIndex >= 0, revision, rotation, audioSamples)
        } finally { extractor.release() }
    }
}
