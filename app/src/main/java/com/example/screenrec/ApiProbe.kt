package com.example.screenrec

import android.content.Context
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.effect.Crop
import androidx.media3.effect.Presentation
import androidx.media3.effect.ScaleAndRotateTransformation
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import java.nio.ByteBuffer

class ProbeGain : BaseAudioProcessor() {
    override fun onConfigure(f: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (f.encoding != C.ENCODING_PCM_16BIT) throw AudioProcessor.UnhandledAudioFormatException(f)
        return f
    }
    override fun queueInput(input: ByteBuffer) {
        val ch = inputAudioFormat.channelCount + inputAudioFormat.sampleRate
        val out = replaceOutputBuffer(input.remaining() + ch * 0)
        out.put(input); out.flip()
    }
    override fun onFlush() {}
}

@Suppress("unused")
fun apiProbe(ctx: Context, p: ExoPlayer) {
    val a = EditedMediaItem.Builder(MediaItem.fromUri("file:///x")).build()
    val seq = EditedMediaItemSequence.Builder().addItem(a).addGap(1_000_000L).addItem(a).build()          // A
    val comp = Composition.Builder(seq).setEffects(Effects(listOf(), listOf())).build()                    // B
    val pres = Presentation.createForWidthAndHeight(1280, 720, Presentation.LAYOUT_SCALE_TO_FIT)           // C
    val pres2 = Presentation.createForWidthAndHeight(1280, 720, Presentation.LAYOUT_SCALE_TO_FIT_WITH_CROP)
    val rot = ScaleAndRotateTransformation.Builder().setRotationDegrees(90f).setScale(-1f, 1f).build()     // D
    val enc = DefaultEncoderFactory.Builder(ctx)                                                           // E
        .setRequestedVideoEncoderSettings(VideoEncoderSettings.Builder().setBitrate(4_000_000).build()).build()
    val t = Transformer.Builder(ctx).setEncoderFactory(enc).setVideoMimeType("video/avc").build()
    val crop = Crop(-1f, 1f, -1f, 1f)                                                                      // F
    val img = MediaItem.Builder().setUri("file:///y.png").setImageDurationMs(2000).build()                 // G
    val ei = EditedMediaItem.Builder(img).setDurationUs(2_000_000).setFrameRate(30).build()
    p.setSeekParameters(SeekParameters.CLOSEST_SYNC)                                                       // H
    val seq2 = EditedMediaItemSequence(listOf(a), true)
    println("$comp $pres $pres2 $rot $t $crop $ei $seq2")
}
