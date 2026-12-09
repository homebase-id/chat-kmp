package id.homebase.core.audio

import id.homebase.api.file.writeWebFileBytes
import id.homebase.api.util.jsUint8ArrayToByteArray
import kotlinx.coroutines.await
import kotlin.js.Promise

/**
 * Records 16-bit mono PCM through Web Audio and writes a WAV, like the desktop recorder: every receiver already
 * plays desktop's WAV, while a browser's MediaRecorder makes WebM/Opus (Chrome, Firefox), which AVPlayer on iOS
 * can't play. The file lands at the given path in the in-memory web filesystem.
 */
class WebAudioRecorder : AudioRecorder {
    private var capture: JsAny? = null
    private var path: String? = null
    private var session = 0

    override fun getAudioFileExtension(): String = "wav"

    override suspend fun startRecording(fileName: String) {
        val mine = ++session
        path = fileName
        val opened = openCapture().await<JsAny>()
        val error = captureError(opened)
        when {
            error == null && mine != session -> finishCapture(opened)
            error == null -> capture = opened
            error == "NotAllowedError" || error == "SecurityError" ->
                throw MicrophoneBlockedException(IllegalStateException(captureMessage(opened)))
            error == "NotFoundError" || error == "OverconstrainedError" ->
                throw NoMicrophoneException(IllegalStateException(captureMessage(opened)))
            else -> throw IllegalStateException("$error: ${captureMessage(opened)}")
        }
    }

    override fun stopRecording(): String? {
        session++
        val opened = capture ?: return null
        capture = null
        val pcm = jsUint8ArrayToByteArray(finishCapture(opened))
        val target = path ?: return null
        writeWebFileBytes(target, pcm16MonoWav(pcm, captureSampleRate(opened)))
        return target
    }
}

internal const val WAV_HEADER_BYTES = 44

internal fun pcm16MonoWav(pcm: ByteArray, sampleRate: Int): ByteArray {
    val wav = ByteArray(WAV_HEADER_BYTES + pcm.size)
    fun ascii(at: Int, text: String) = text.forEachIndexed { i, c -> wav[at + i] = c.code.toByte() }
    fun littleEndian(at: Int, value: Int, bytes: Int) = repeat(bytes) { wav[at + it] = (value shr (8 * it)).toByte() }
    ascii(0, "RIFF")
    littleEndian(4, 36 + pcm.size, 4)
    ascii(8, "WAVE")
    ascii(12, "fmt ")
    littleEndian(16, 16, 4)
    littleEndian(20, 1, 2) // PCM
    littleEndian(22, 1, 2) // mono
    littleEndian(24, sampleRate, 4)
    littleEndian(28, sampleRate * 2, 4)
    littleEndian(32, 2, 2)
    littleEndian(34, 16, 2)
    ascii(36, "data")
    littleEndian(40, pcm.size, 4)
    pcm.copyInto(wav, WAV_HEADER_BYTES)
    return wav
}

// Resolves to the capture, or to { error, message } so the DOMException's name survives the trip into Kotlin.
private fun openCapture(): Promise<JsAny> = js(
    """(async () => {
        let stream, ctx;
        try {
            stream = await navigator.mediaDevices.getUserMedia({ audio: true });
            ctx = new AudioContext();
            const tap = "registerProcessor('homebase-pcm-tap', class extends AudioWorkletProcessor {" +
                " process(inputs) { const c = inputs[0][0]; if (c) this.port.postMessage(c.slice(0)); return true; } });";
            const url = URL.createObjectURL(new Blob([tap], { type: 'text/javascript' }));
            try { await ctx.audioWorklet.addModule(url); } finally { URL.revokeObjectURL(url); }
            const node = new AudioWorkletNode(ctx, 'homebase-pcm-tap', { channelCount: 1, channelCountMode: 'explicit' });
            const chunks = [];
            node.port.onmessage = (e) => chunks.push(e.data);
            ctx.createMediaStreamSource(stream).connect(node);
            // Outputs silence; connected so every browser keeps pulling the node.
            node.connect(ctx.destination);
            ctx.resume();
            return { stream, ctx, chunks };
        } catch (e) {
            if (stream) stream.getTracks().forEach((t) => t.stop());
            if (ctx) ctx.close();
            return { error: (e && e.name) || 'Error', message: String((e && e.message) || e) };
        }
    })()"""
)

private fun captureError(capture: JsAny): String? = js("capture.error || null")

private fun captureMessage(capture: JsAny): String = js("capture.message || ''")

private fun captureSampleRate(capture: JsAny): Int = js("capture.ctx.sampleRate")

private fun finishCapture(capture: JsAny): JsAny = js(
    """{
        capture.stream.getTracks().forEach((t) => t.stop());
        capture.ctx.close();
        let n = 0;
        for (const c of capture.chunks) n += c.length;
        const pcm = new DataView(new ArrayBuffer(n * 2));
        let at = 0;
        for (const c of capture.chunks) {
            for (let i = 0; i < c.length; i++, at += 2) {
                const s = Math.max(-1, Math.min(1, c[i]));
                pcm.setInt16(at, s < 0 ? s * 0x8000 : s * 0x7fff, true);
            }
        }
        return new Uint8Array(pcm.buffer);
    }"""
)
