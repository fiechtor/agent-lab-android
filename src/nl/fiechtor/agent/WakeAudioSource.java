package nl.fiechtor.agent;

import java.io.Closeable;
import java.io.IOException;

// 16 kHz mono 16-bit PCM source for the wake pipeline. Android's microphone and WAV files
// both implement this, so the pipeline has no Service or Activity dependencies.
interface WakeAudioSource extends Closeable {
    // Reads up to count samples into pcm. Returns -1 at the end, 0 when nothing is ready.
    int read(short[] pcm, int offset, int count) throws IOException;

    // True for the phone microphone; failures on a microphone are retryable mic blocks.
    default boolean microphone() { return false; }

    // Stops a blocked read without releasing resources; close() releases on the capture thread.
    default void cancel() { try { close(); } catch (RuntimeException ignored) {} }

    @Override void close();
}
