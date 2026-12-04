package tech.trackium.core;

import android.content.Context;
import android.os.Build;
import android.os.SystemClock;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.eurobuddha.minimaapi.direct.DirectNodeApi;
import com.eurobuddha.minimacore.integrated.EmbeddedNodeTransport;
import java.io.File;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.minima.Minima;
import org.minima.system.Main;
import org.minima.system.params.GeneralParams;
import static org.junit.Assert.*;

/** Runs the actual APK node and host command dispatch against a disposable private chain. */
@RunWith(AndroidJUnit4.class)
public class PrivatePublicationHostTest {
    @Test public void actualHostSignsMinesAndFindsPrivateCommitment() throws Exception {
        var instrumentation = InstrumentationRegistry.getInstrumentation();
        assertEquals("true", InstrumentationRegistry.getArguments().getString("trackiumDisposable"));
        assertTrue(Build.HARDWARE.contains("ranchu") || Build.FINGERPRINT.contains("generic"));
        Context context = instrumentation.getTargetContext();
        assertNull("An existing node must never be used", Main.getInstance());
        File storage = new File(context.getNoBackupFilesDir(), "private-node-" + UUID.randomUUID());
        assertTrue(storage.mkdirs());
        new Minima().mainStarter(new String[]{
            "-data", storage.getAbsolutePath(), "-solo", "-noconnect", "-host", "127.0.0.1",
            "-port", "19106", "-dbpassword", "disposable-emulator-fixture", "-noshutdownhook"
        });
        EmbeddedNodeTransport transport = new EmbeddedNodeTransport(context);
        long startup = SystemClock.elapsedRealtime() + 120_000;
        while (!transport.ready() && SystemClock.elapsedRealtime() < startup) SystemClock.sleep(250);
        assertTrue("Private embedded node did not start", transport.ready());
        assertTrue("Reject signing on a production chain", GeneralParams.TEST_PARAMS);
        DirectNodeApi.install(transport);
        DirectNodeApi api = new DirectNodeApi(context, null);
        try {
            JSONObject status = object(api, "status");
            String version = status.getString("version");
            assertTrue(version, version.contains("-TEST."));
            JSONArray coins = (JSONArray) call(api, "coins relevant:true tokenid:0x00");
            String address = coins.getJSONObject(0).getString("address");
            assertTrue(address.matches("0x[0-9a-fA-F]{64}"));
            String id = "trackium-android-fixture";
            String wire = "0x54524b500100" + "ab".repeat(32);
            call(api, "txncreate id:" + id);
            call(api, "txnaddamount id:" + id + " amount:0.001 address:" + address +
                " fromaddress:" + address + " tokenid:0x00 burn:0 storestate:true");
            call(api, "txnstate id:" + id + " port:250 value:" + wire);
            call(api, "txnbasics id:" + id);
            call(api, "txnsign id:" + id + " publickey:auto");
            JSONObject check = object(api, "txncheck id:" + id);
            assertTrue(check.getBoolean("validtransaction"));
            assertTrue(check.getBoolean("validamounts"));
            assertTrue(check.getBoolean("allsignaturesvalid"));
            assertTrue(check.getJSONObject("valid").getBoolean("scripts"));
            assertTrue(check.getJSONObject("valid").getBoolean("mmrproofs"));
            JSONObject mined = object(api, "txnmine id:" + id);
            String txpow = mined.getString("txpowid");
            assertTrue(txpow.matches("0x[0-9a-fA-F]{64}"));
            JSONObject posted = object(api, "txnminepost data:" + mined.getString("data")).getJSONObject("data");
            assertEquals(txpow, posted.getString("txpowid"));
            JSONObject inclusion;
            long deadline = SystemClock.elapsedRealtime() + 120_000;
            do {
                inclusion = object(api, "txpow onchain:" + txpow);
                if (!inclusion.optBoolean("found")) SystemClock.sleep(1000);
            } while (!inclusion.optBoolean("found") && SystemClock.elapsedRealtime() < deadline);
            assertTrue("Private transaction not included", inclusion.getBoolean("found"));
            assertTrue(inclusion.getLong("block") > 0);
            assertTrue(inclusion.getString("blockid").matches("0x[0-9a-fA-F]{64}"));
            JSONObject found = object(api, "txpow txpowid:" + txpow);
            assertEquals(txpow, found.getString("txpowid"));
            JSONArray state = found.getJSONObject("body").getJSONObject("txn").getJSONArray("state");
            assertEquals(250, state.getJSONObject(0).getInt("port"));
            assertEquals(wire, state.getJSONObject(0).getString("data").toLowerCase(java.util.Locale.ROOT));
            call(api, "txndelete id:" + id);
            android.util.Log.i("TrackiumPrivatePublication", "Embedded Android " + version + " signed, posted and verified private inclusion");
        } finally {
            api.onDestroy();
        }
    }

    private JSONObject object(DirectNodeApi api, String command) throws Exception {
        return (JSONObject) call(api, command);
    }

    private Object call(DirectNodeApi api, String command) throws Exception {
        AtomicReference<JSONObject> response = new AtomicReference<>();
        CountDownLatch latch = new CountDownLatch(1);
        api.Command(command, () -> GeneralParams.TEST_PARAMS, row -> {
            response.set(row);
            latch.countDown();
        });
        String operation = command.split(" ", 2)[0];
        assertTrue(operation + " timed out", latch.await(100, TimeUnit.SECONDS));
        JSONObject row = response.get();
        assertTrue(operation + " failed: " + row.optString("error", row.optString("transporterror")), row.optBoolean("status"));
        return row.get("response");
    }
}
