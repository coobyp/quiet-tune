package com.coobyp.quiettune

import android.content.ContentValues
import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import android.provider.MediaStore
import android.provider.OpenableColumns
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Decodes a song, cuts the band around f0, and saves it as AAC in Music/Quiet Tune. */
object Notcher {
    const val FOLDER = "Music/Quiet Tune"

    fun displayName(ctx: Context, uri: Uri): String {
        ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) return it.getString(0) ?: "song"
        }
        return "song"
    }

    /** Returns the saved file's name. Throws on failure (and cleans up). */
    fun process(ctx: Context, input: Uri, f0: Double, widthOct: Double, progress: (Float) -> Unit): String {
        val base = displayName(ctx, input).substringBeforeLast('.')
        val outName = "$base (quiet ${f0.toInt()} Hz).m4a"

        val ex = MediaExtractor()
        ex.setDataSource(ctx, input, null)
        var track = -1
        for (i in 0 until ex.trackCount) {
            val m = ex.getTrackFormat(i).getString(MediaFormat.KEY_MIME) ?: ""
            if (m.startsWith("audio/")) { track = i; break }
        }
        require(track >= 0) { "No audio in this file" }
        ex.selectTrack(track)
        val inFmt = ex.getTrackFormat(track)
        val durUs = if (inFmt.containsKey(MediaFormat.KEY_DURATION)) inFmt.getLong(MediaFormat.KEY_DURATION) else 0L

        val dec = MediaCodec.createDecoderByType(inFmt.getString(MediaFormat.KEY_MIME)!!)
        dec.configure(inFmt, null, null, 0)
        dec.start()

        val values = ContentValues().apply {
            put(MediaStore.Audio.Media.DISPLAY_NAME, outName)
            put(MediaStore.Audio.Media.MIME_TYPE, "audio/mp4")
            put(MediaStore.Audio.Media.RELATIVE_PATH, FOLDER)
            put(MediaStore.Audio.Media.IS_PENDING, 1)
        }
        val resolver = ctx.contentResolver
        val outUri = resolver.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, values)
            ?: throw IllegalStateException("Couldn't create output file")
        val pfd = resolver.openFileDescriptor(outUri, "rw")!!

        var enc: MediaCodec? = null
        var muxer: MediaMuxer? = null
        var ok = false
        try {
            muxer = MediaMuxer(pfd.fileDescriptor, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            var muxTrack = -1
            var muxStarted = false

            var sr = inFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var ch = inFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            var isFloat = false
            var filters: Array<BandStop>? = null
            var outCh = 2

            // pending 16-bit PCM for the encoder
            var pend = ByteArray(1 shl 20); var pendLen = 0; var pendPos = 0
            var framesFed = 0L

            val info = MediaCodec.BufferInfo()
            var exDone = false; var decDone = false; var encInDone = false; var encDone = false

            fun ensureEncoder() {
                if (enc != null) return
                outCh = ch.coerceAtMost(2)
                val f = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, sr, outCh)
                f.setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                f.setInteger(MediaFormat.KEY_BIT_RATE, 256_000)
                f.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 64 * 1024)
                enc = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC).apply {
                    configure(f, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE); start()
                }
                filters = Array(outCh) { BandStop(f0, widthOct, sr) }
            }

            while (!encDone) {
                // 1. feed decoder
                if (!exDone) {
                    val ii = dec.dequeueInputBuffer(2000)
                    if (ii >= 0) {
                        val b = dec.getInputBuffer(ii)!!
                        val n = ex.readSampleData(b, 0)
                        if (n < 0) {
                            dec.queueInputBuffer(ii, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); exDone = true
                        } else {
                            dec.queueInputBuffer(ii, 0, n, ex.sampleTime, 0); ex.advance()
                        }
                    }
                }
                // 2. drain decoder -> filter -> pending (only when there's room)
                if (!decDone && pendLen - pendPos < (1 shl 19)) {
                    val oi = dec.dequeueOutputBuffer(info, 2000)
                    if (oi == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        val of = dec.outputFormat
                        sr = of.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        ch = of.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                        isFloat = of.containsKey(MediaFormat.KEY_PCM_ENCODING) &&
                            of.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT
                    } else if (oi >= 0) {
                        ensureEncoder()
                        val ob = dec.getOutputBuffer(oi)!!.order(ByteOrder.LITTLE_ENDIAN)
                        ob.position(info.offset); ob.limit(info.offset + info.size)
                        val bytesPer = if (isFloat) 4 else 2
                        val frames = info.size / (bytesPer * ch)
                        val need = frames * outCh * 2
                        if (pendPos > 0) { // compact
                            System.arraycopy(pend, pendPos, pend, 0, pendLen - pendPos); pendLen -= pendPos; pendPos = 0
                        }
                        if (pendLen + need > pend.size) pend = pend.copyOf(maxOf(pend.size * 2, pendLen + need))
                        val fl = filters!!
                        for (fr in 0 until frames) {
                            for (c in 0 until ch) {
                                val x = if (isFloat) ob.float.toDouble() else ob.short / 32768.0
                                if (c < outCh) {
                                    val y = (fl[c].p(x) * 32767.0).coerceIn(-32768.0, 32767.0).toInt()
                                    pend[pendLen++] = (y and 0xff).toByte()
                                    pend[pendLen++] = ((y shr 8) and 0xff).toByte()
                                }
                            }
                        }
                        if (durUs > 0) progress((info.presentationTimeUs.toFloat() / durUs).coerceIn(0f, 1f))
                        dec.releaseOutputBuffer(oi, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) decDone = true
                    }
                }
                val e = enc
                if (e == null) {
                    if (decDone) throw IllegalStateException("Couldn't read the audio")
                    continue
                }
                // 3. feed encoder
                if (!encInDone && (pendLen - pendPos >= outCh * 2 || decDone)) {
                    val ii = e.dequeueInputBuffer(2000)
                    if (ii >= 0) {
                        val b = e.getInputBuffer(ii)!!
                        val avail = pendLen - pendPos
                        val frameBytes = outCh * 2
                        if (avail >= frameBytes) {
                            val n = minOf(avail, b.capacity()) / frameBytes * frameBytes
                            b.clear(); b.put(pend, pendPos, n); pendPos += n
                            val pts = framesFed * 1_000_000L / sr
                            framesFed += n / frameBytes
                            e.queueInputBuffer(ii, 0, n, pts, 0)
                        } else if (decDone) {
                            e.queueInputBuffer(ii, 0, 0, framesFed * 1_000_000L / sr, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            encInDone = true
                        }
                    }
                }
                // 4. drain encoder -> muxer
                val oi = e.dequeueOutputBuffer(info, 2000)
                if (oi == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    muxTrack = muxer.addTrack(e.outputFormat); muxer.start(); muxStarted = true
                } else if (oi >= 0) {
                    val ob: ByteBuffer = e.getOutputBuffer(oi)!!
                    if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) info.size = 0
                    if (info.size > 0 && muxStarted) {
                        ob.position(info.offset); ob.limit(info.offset + info.size)
                        muxer.writeSampleData(muxTrack, ob, info)
                    }
                    e.releaseOutputBuffer(oi, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) encDone = true
                }
            }
            muxer.stop()
            ok = true
        } finally {
            try { dec.stop(); dec.release() } catch (_: Exception) {}
            try { enc?.stop(); enc?.release() } catch (_: Exception) {}
            try { muxer?.release() } catch (_: Exception) {}
            ex.release()
            pfd.close()
            if (ok) {
                resolver.update(outUri, ContentValues().apply { put(MediaStore.Audio.Media.IS_PENDING, 0) }, null, null)
            } else {
                try { resolver.delete(outUri, null, null) } catch (_: Exception) {}
            }
        }
        progress(1f)
        return outName
    }
}
