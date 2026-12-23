package nl.fiechtor.agent;
import android.app.Activity;
import android.os.Bundle;
import android.view.WindowManager;
import org.json.JSONObject;

/** PROTOTYPE (#27): pipes one engine process to a driver on the Mac through `adb reverse`. */
public class Probe extends Activity {
    @Override public void onCreate(Bundle b){
        super.onCreate(b);getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        new Engine(this,new Engine.Listener(){
            public void event(JSONObject e){} public void status(String s){}
            public void failure(String s){android.util.Log.e("guardprobe",s);}
        }).probe(new Engine.Config("x","http://127.0.0.1:8765/v1","test-model","sk-PROBE-SECRET"));
    }
}
