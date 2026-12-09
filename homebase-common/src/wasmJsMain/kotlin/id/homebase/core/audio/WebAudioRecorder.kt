package id.homebase.core.audio

import id.homebase.api.file.writeWebFileBytes
import id.homebase.api.util.jsUint8ArrayToByteArray
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.await
import kotlin.js.Promise

// WAV like the desktop sends, not MediaRecorder's WebM/Opus, which AVPlayer on iOS can't play.
class WebAudioRecorder : AudioRecorder {
    private var recording: Pair<JsAny, String>? = null
    private var session = 0

    override fun getAudioFileExtension(): String = "wav"

    override suspend fun startRecording(fileName: String) {
        recording?.let { finishCapture(it.first) }
        recording = null
        val mine = ++session
        val pending = openCapture()
        val opened = try {
            pending.await<JsAny>()
        } catch (e: CancellationException) {
            closeWhenOpened(pending)
            throw e
        }
        val error = captureError(opened)
        if (error == null) {
            if (mine == session) recording = opened to fileName else finishCapture(opened)
            return
        }
        val cause = IllegalStateException("$error: ${captureMessage(opened)}")
        throw when (error) {
            "NotAllowedError", "SecurityError" -> MicrophoneBlockedException(cause)
            "NotFoundError", "OverconstrainedError" -> NoMicrophoneException(cause)
            else -> cause
        }
    }

    override fun stopRecording(): String? {
        session++
        val (opened, path) = recording ?: return null
        recording = null
        val pcm = jsUint8ArrayToByteArray(finishCapture(opened))
        check(pcm.isNotEmpty()) { "The microphone sent no sound" }
        writeWebFileBytes(path, pcm16MonoWav(pcm, captureSampleRate(opened)))
        return path
    }
}

private fun closeWhenOpened(pending: Promise<JsAny>): Unit = js(
    "{ pending.then((c) => { if (c.stream) { c.stream.getTracks().forEach((t) => t.stop()); c.ctx.close(); } }); }"
)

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
