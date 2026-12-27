package nl.fiechtor.agent;

import android.content.Intent;
import android.os.RemoteException;
import android.speech.RecognitionService;
import android.speech.SpeechRecognizer;

// Android requires an assistant to name a recognition service. Agent Lab offers none to other
// apps; it listens with the phone's on-device recognizer itself.
public class AssistantRecognitionService extends RecognitionService {
    @Override protected void onStartListening(Intent intent, Callback callback) {
        try { callback.error(SpeechRecognizer.ERROR_CLIENT); } catch (RemoteException ignored) {}
    }
    @Override protected void onCancel(Callback callback) {}
    @Override protected void onStopListening(Callback callback) {}
}
