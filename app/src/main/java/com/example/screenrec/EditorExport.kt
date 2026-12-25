package com.example.screenrec

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.SonicAudioProcessor
import androidx.media3.effect.OverlayEffect
import androidx.media3.effect.Presentation
import androidx.media3.effect.RgbMatrix
import androidx.media3.effect.ScaleAndRotateTransformation
import androidx.media3.effect.SpeedChangeEffect
import androidx.media3.effect.TextureOverlay
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import com.google.common.collect.ImmutableList
import java.io.File
import kotlin.math.max
import kotlin.math.min

class ExportSettings(val shortSide: Int, val quality: Int, val audioOnly: Boolean) {
    companion object {
        val RES_NAMES = arrayOf("480p", "720p", "1080p", "1440p")
        val RES = intArrayOf(480, 720, 1080, 1440)
        val QUALITY_NAMES = arrayOf("Ligera", "Equilibrada", "Alta", "Máxima")
        private val BPP = floatArrayOf(0.06f, 0.10f, 0.16f, 0.26f)
        fun bitrate(w: Int, h: Int, q: Int) = (w.toLong() * h * 30 * BPP[q]).toLong().coerceIn(1_200_000L, 45_000_000L).toInt()
    }
}

class Built(val composition: Composition, val temps: List<File>, val width: Int, val height: Int, val bitrate: Int)

object EditorExport {

    /** Tamaño de salida: el lado corto vale `shortSide`; ambos lados pares. */
    fun size(p: Project, shortSide: Int): Pair<Int, Int> {
        val r = p.canvasRatio()
        var w: Int
        var h: Int
        if (r >= 1f) { h = shortSide; w = (shortSide * r).toInt() } else { w = shortSide; h = (shortSide / r).toInt() }
        return Pair(w and 1.inv(), h and 1.inv())
    }

    /** Estima el tamaño del archivo en MB. */
    fun estimateMb(p: Project, s: ExportSettings): Float {
        val (w, h) = size(p, s.shortSide)
        val bits = ExportSettings.bitrate(w, h, s.quality) + 160_000L
        return bits / 8f * p.totalMs() / 1000f / 1_000_000f
    }

    fun build(ctx: Context, source: Project, s: ExportSettings): Built {
        // copia independiente: el usuario puede seguir tocando el proyecto mientras se exporta
        val p = Project().also { it.load(source.toJson()) }
        val (w, h) = size(p, s.shortSide)
        val total = p.totalMs()
        val temps = ArrayList<File>()
        val layout = if (p.fill) Presentation.LAYOUT_SCALE_TO_FIT_WITH_CROP else Presentation.LAYOUT_SCALE_TO_FIT
        val needOverlay = p.layers.isNotEmpty() || p.vignette > 0
        for (l in p.layers) if (l.kind == Layer.KIND_IMAGE) Imgs.load(ctx, l.uri)

        val items = ArrayList<EditedMediaItem>()
        for ((i, c) in p.clips.withIndex()) {
            val item = MediaItem.Builder().setUri(Uri.parse(c.uri)).setClippingConfiguration(
                MediaItem.ClippingConfiguration.Builder().setStartPositionMs(c.inMs).setEndPositionMs(c.outMs).build()
            ).build()
            val len = c.lenMs()
            val audioFx = ArrayList<AudioProcessor>()
            val videoFx = ArrayList<Effect>()
            if (c.speed != 1f) {
                audioFx += SonicAudioProcessor().apply { setSpeed(c.speed) }
                if (!s.audioOnly) videoFx += SpeedChangeEffect(c.speed)
            }
            if (c.clean > 0 || c.level) audioFx += VoiceCleanProcessor(c.clean, c.level)
            audioFx += GainProcessor(c.volume, FadeMath.inMs(p, i), FadeMath.outMs(p, i), len)
            if (!s.audioOnly) {
                if (c.rot != 0 || c.srcFlipX() || c.srcFlipY()) {
                    videoFx += ScaleAndRotateTransformation.Builder()
                        .setRotationDegrees(-90f * c.rot)
                        .setScale(if (c.srcFlipX()) -1f else 1f, if (c.srcFlipY()) -1f else 1f)
                        .build()
                }
                videoFx += Presentation.createForWidthAndHeight(w, h, layout)
                FilterLib.gl(p)?.let { m -> videoFx += RgbMatrix { _, _ -> m } }
                if (FadeMath.inMs(p, i) > 0 || FadeMath.outMs(p, i) > 0) {
                    var first = Long.MIN_VALUE
                    videoFx += RgbMatrix { pts, _ ->
                        if (first == Long.MIN_VALUE) first = pts
                        val (f, color) = FadeMath.at(p, i, (pts - first) / 1000)
                        val m = FloatArray(16)
                        m[0] = f; m[5] = f; m[10] = f; m[15] = 1f
                        if (color == 1) { val o = 1f - f; m[12] = o; m[13] = o; m[14] = o }
                        m
                    }
                }
                if (needOverlay) {
                    videoFx += OverlayEffect(ImmutableList.of<TextureOverlay>(OverlayArt.Export(p, w, h, p.clipStart(i))))
                }
            }
            items += EditedMediaItem.Builder(item)
                .setRemoveVideo(s.audioOnly)
                .setEffects(Effects(audioFx, videoFx))
                .build()
        }
        val sequences = arrayListOf(EditedMediaItemSequence(items))

        for (t in p.tracks) {
            if (t.startMs >= total) continue
            val seq = ArrayList<EditedMediaItem>()
            if (t.startMs > 0) {
                val wav = File(ctx.cacheDir, "silence_${t.id}.wav")
                SilentWav.create(wav, t.startMs)
                temps += wav
                seq += EditedMediaItem.Builder(MediaItem.fromUri(Uri.fromFile(wav))).setRemoveVideo(true).build()
            }
            val end = min(t.outMs, t.inMs + (total - t.startMs))
            val clipped = (end - t.inMs).coerceAtLeast(Clip.MIN_MS)
            val mi = MediaItem.Builder().setUri(Uri.parse(t.uri)).setClippingConfiguration(
                MediaItem.ClippingConfiguration.Builder().setStartPositionMs(t.inMs).setEndPositionMs(max(end, t.inMs + Clip.MIN_MS)).build()
            ).build()
            val tfx = ArrayList<AudioProcessor>()
            if (t.clean > 0 || t.level) tfx += VoiceCleanProcessor(t.clean, t.level)
            tfx += GainProcessor(t.volume, t.fadeInMs, t.fadeOutMs, clipped)
            seq += EditedMediaItem.Builder(mi).setRemoveVideo(true)
                .setEffects(Effects(tfx, listOf<Effect>()))
                .build()
            sequences += EditedMediaItemSequence(seq)
        }

        val anyAudio = p.clips.any { it.hasAudio } || p.tracks.isNotEmpty()
        val force = anyAudio && p.clips.any { !it.hasAudio }
        val comp = Composition.Builder(sequences).experimentalSetForceAudioTrack(force).build()
        return Built(comp, temps, w, h, ExportSettings.bitrate(w, h, s.quality))
    }

    fun transformer(ctx: Context, b: Built, audioOnly: Boolean, l: Transformer.Listener): Transformer {
        val builder = Transformer.Builder(ctx).setAudioMimeType(MimeTypes.AUDIO_AAC).addListener(l)
        if (!audioOnly) {
            builder.setEncoderFactory(
                DefaultEncoderFactory.Builder(ctx)
                    .setRequestedVideoEncoderSettings(VideoEncoderSettings.Builder().setBitrate(b.bitrate).build())
                    .build()
            )
        }
        return builder.build()
    }

    /** Convierte una foto en un clip de video para poder editarla como cualquier otro fragmento. */
    fun photoClip(ctx: Context, photo: Uri, out: File, ms: Long, done: (Boolean) -> Unit): Transformer? {
        val b = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        try { ctx.contentResolver.openInputStream(photo)?.use { BitmapFactory.decodeStream(it, null, b) } } catch (e: Exception) { done(false); return null }
        if (b.outWidth <= 0 || b.outHeight <= 0) { done(false); return null }
        val k = min(1f, 1920f / max(b.outWidth, b.outHeight))
        val w = (b.outWidth * k).toInt() and 1.inv()
        val h = (b.outHeight * k).toInt() and 1.inv()
        val mi = MediaItem.Builder().setUri(photo).setImageDurationMs(ms).build()
        val ei = EditedMediaItem.Builder(mi).setDurationUs(ms * 1000).setFrameRate(30)
            .setEffects(Effects(listOf<AudioProcessor>(), listOf<Effect>(Presentation.createForWidthAndHeight(w, h, Presentation.LAYOUT_SCALE_TO_FIT))))
            .build()
        val comp = Composition.Builder(EditedMediaItemSequence(listOf(ei))).build()
        out.delete()
        val t = Transformer.Builder(ctx).addListener(object : Transformer.Listener {
            override fun onCompleted(composition: Composition, exportResult: androidx.media3.transformer.ExportResult) = done(true)
            override fun onError(composition: Composition, exportResult: androidx.media3.transformer.ExportResult, exportException: androidx.media3.transformer.ExportException) = done(false)
        }).build()
        t.start(comp, out.absolutePath)
        return t
    }

    /** Guarda el fotograma de un instante como PNG en Imágenes/Vortice, con el filtro aplicado. */
    fun saveFrame(ctx: Context, clip: Clip, srcMs: Long, p: Project): Boolean {
        val r = MediaMetadataRetriever()
        return try {
            r.setDataSource(ctx, Uri.parse(clip.uri))
            val raw = r.getFrameAtTime(srcMs * 1000, MediaMetadataRetriever.OPTION_CLOSEST) ?: return false
            val out = Bitmap.createBitmap(raw.width, raw.height, Bitmap.Config.ARGB_8888)
            val paint = Paint(Paint.FILTER_BITMAP_FLAG)
            FilterLib.matrix(p)?.let { paint.colorFilter = ColorMatrixColorFilter(it) }
            Canvas(out).drawBitmap(raw, 0f, 0f, paint)
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, "Vortice_${System.currentTimeMillis()}.png")
                put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                if (Build.VERSION.SDK_INT >= 29) put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/Vortice")
            }
            val uri = ctx.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return false
            ctx.contentResolver.openOutputStream(uri)?.use { out.compress(Bitmap.CompressFormat.PNG, 100, it) }
            true
        } catch (e: Exception) {
            false
        } finally {
            r.release()
        }
    }
}
