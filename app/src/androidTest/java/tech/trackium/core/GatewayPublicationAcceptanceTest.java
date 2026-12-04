package tech.trackium.core;

import android.app.Application;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import android.provider.Settings;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.eurobuddha.minimaapi.direct.DirectNodeApi;
import com.eurobuddha.minimacore.integrated.EmbeddedNodeTransport;
import kotlin.Unit;
import okhttp3.HttpUrl;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.minima.Minima;
import org.minima.database.MinimaDB;
import org.minima.system.Main;
import org.minima.system.params.GeneralParams;
import tech.trackium.cargo.*;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class GatewayPublicationAcceptanceTest {
    private static final String FIXTURE = "http://127.0.0.1:40113";
    private static final String ORIGIN = "https://trackium-gateway-production.up.railway.app";
    private static final String RUN = "private-proof-acceptance";
    private final OkHttpClient http = new OkHttpClient.Builder().followRedirects(false).build();
    private DirectNodeApi reader;

    @Test public void publishAndRecoverAcrossProcesses() throws Exception {
        var instrument = InstrumentationRegistry.getInstrumentation();
        assertEquals("true", InstrumentationRegistry.getArguments().getString("trackiumDisposable"));
        var context = instrument.getTargetContext();
        assertTrue(Build.HARDWARE.contains("ranchu") || Build.FINGERPRINT.contains("generic"));
        assertEquals(1, Settings.Global.getInt(context.getContentResolver(), Settings.Global.AIRPLANE_MODE_ON, 0));
        String phase = InstrumentationRegistry.getArguments().getString("publicationPhase");
        assertTrue("Expected sign, post or verify", java.util.List.of("sign","post","verify").contains(phase));
        assertNull("Never use a running operator wallet", Main.getInstance());
        var secure = new SecureStore(context);
        JSONObject run = secure.read(RUN);
        boolean first = "sign".equals(phase);
        assertEquals(first, !run.has("proof"));
        File wallet = new File(context.getNoBackupFilesDir(),"acceptance-private-minima");
        if (first) assertTrue(wallet.mkdirs());
        else assertTrue(wallet.isDirectory());
        new Minima().mainStarter(new String[]{
            "-data", wallet.getAbsolutePath(), "-solo", "-noconnect", "-nop2p",
            "-host", "127.0.0.1", "-port", "19107", "-dbpassword", "private-proof-fixture", "-noshutdownhook"
        });
        EmbeddedNodeTransport transport = new EmbeddedNodeTransport(context);
        long startup = SystemClock.elapsedRealtime() + 120_000;
        while (!transport.ready() && SystemClock.elapsedRealtime() < startup) SystemClock.sleep(100);
        assertTrue(transport.ready());
        assertTrue(GeneralParams.TEST_PARAMS);
        DirectNodeApi.install(transport);
        TrackiumCoreAccess.install(() -> GeneralParams.TEST_PARAMS);
        reader = new DirectNodeApi(context,null);
        var status = callNode("status").getJSONObject("response");
        assertEquals("1.1.2-TEST.31-euro4",status.getString("version"));
        assertEquals(0,status.getJSONObject("network").getInt("connected"));

        OkHttpClient gatewayHttp = http.newBuilder().addInterceptor(chain -> {
            Request request = chain.request();
            assertEquals(HttpUrl.get(ORIGIN).host(),request.url().host());
            return chain.proceed(request.newBuilder().url(FIXTURE + request.url().encodedPath() +
                (request.url().encodedQuery() == null ? "" : "?" + request.url().encodedQuery())).build());
        }).build();
        CompanyGateway company = new CompanyGateway(secure,gatewayHttp);
        if (first) prepare(company,secure,run);
        else assertNotEquals(run.getInt("pid"),android.os.Process.myPid());
        String proof = run.getString("proof");
        var packet = run.getJSONObject("packet");
        String pin = run.getString("pin");
        var job = ProofProtocol.INSTANCE.job(packet,pin);
        assertEquals(run.getString("event"),job.getEvent());
        assertEquals(run.getString("shipment"),job.getProof().getString("shipment_id"));
        assertEquals(company.state().getString("tenant_id"),job.getRecords().getJSONObject(0).getString("tenant_id"));
        DiskPublisherStore journal = new DiskPublisherStore(secure);
        GatewayPort gateway = new GatewayPort() {
            public String getOrigin() { return ORIGIN; }
            public String getTenant() { return run.optString("tenant"); }
            public JSONObject checkpoint(String id, JSONObject input) { return company.call("/v1/proofs/"+id+"/local-checkpoint","POST",input); }
            public JSONObject result(String id, JSONObject input) { return company.call("/v1/proofs/"+id+"/local-result","POST",input); }
        };

        try (ServerSocket rpc = new ServerSocket(40114, 8, InetAddress.getByName("127.0.0.1"));
             EmbeddedPublication port = new EmbeddedPublication(context,job,journal,true,() -> true,
                     () -> GeneralParams.TEST_PARAMS,command -> {
                         String verb = command.substring(0,command.indexOf(' ') < 0 ? command.length() : command.indexOf(' '));
                         if ("txnsign".equals(verb) || "txnminepost".equals(verb)) {
                             try {
                                 run.put(verb,run.optInt(verb)+1);
                                 secure.write(RUN,run);
                             } catch (Exception error) { throw new AssertionError(error); }
                             return ("sign".equals(phase) && "txnsign".equals(verb)) ||
                                 ("post".equals(phase) && "txnminepost".equals(verb));
                         }
                         return false;
                     })) {
            Thread rpcThread = new Thread(() -> readOnlyRpc(rpc),"fixture-proof-reader");
            rpcThread.setDaemon(true);
            rpcThread.start();
            var publisher = new NativePublisher(journal,port,gateway,() -> true);
            String approval = "PUBLISH PRIVATE FIXTURE " + job.getEvent();
            if (!"verify".equals(phase)) {
                try {
                    publisher.run(packet,pin,approval,true,false,1);
                    fail("Expected an ambiguous " + phase + " result");
                } catch (Exception expected) {
                    assertTrue(expected.toString(), expected instanceof UnknownOutcome && expected.getMessage().contains("Fixture discarded"));
                }
                JSONObject state = journal.load(proof);
                assertEquals("RECONCILIATION_REQUIRED",state.getString("phase"));
                assertEquals(1,run.getInt("txnsign"));
                if ("sign".equals(phase)) {
                    assertFalse(state.has("mined_data"));
                    var row = callNode("txnlist id:trk_"+job.getWire().substring(14)).getJSONObject("response");
                    run.put("signed_transaction",row.getJSONObject("transaction").getString("transactionid"));
                    run.put("signed_signature",ProofProtocol.INSTANCE.sha(ProofProtocol.INSTANCE.canonical(
                        row.getJSONObject("witness").getJSONArray("signatures"))));
                } else {
                    assertEquals(1,run.getInt("txnminepost"));
                    assertEquals(run.getString("signed_transaction").toLowerCase(java.util.Locale.ROOT),state.getString("transaction_id"));
                    run.put("checkpoint_txpow",state.getString("txpow_id"));
                    awaitInclusion(state.getString("txpow_id"));
                }
                run.put("pid",android.os.Process.myPid());
                secure.write(RUN,run);
                MinimaDB.getDB().saveAllDB();
                return;
            }

            JSONObject state = null;
            long deadline = SystemClock.elapsedRealtime() + 90_000;
            while (SystemClock.elapsedRealtime() < deadline) {
                try { state = publisher.run(packet,pin,approval,true,false,1); }
                catch (Exception e) { if (!(e instanceof CompanyFailure) || ((CompanyFailure)e).getStatus() != 429) throw e; }
                if (state != null && "CONFIRMED".equals(state.optString("phase"))) break;
                SystemClock.sleep(1300);
            }
            assertNotNull(state);
            assertEquals("CONFIRMED",state.getString("phase"));
            assertEquals(1,run.getInt("txnsign"));
            assertEquals(1,run.getInt("txnminepost"));
            String txpow = state.getString("txpow_id");
            assertEquals(run.getString("checkpoint_txpow"),txpow);
            var local = state.getJSONObject("local_inclusion");
            var independent = state.getJSONObject("verification");
            assertTrue(independent.getBoolean("verified"));
            assertEquals(local.getString("block_id"),independent.getString("included_block_id"));
            assertEquals(local.getLong("block"),independent.getLong("included_height"));
            var actual = callNode("txpow txpowid:"+txpow).getJSONObject("response").getJSONObject("body");
            assertEquals(job.getWire(),actual.getJSONObject("txn").getJSONArray("state").getJSONObject(0)
                .getString("data").toLowerCase(java.util.Locale.ROOT));
            assertEquals(run.getString("signed_signature"),ProofProtocol.INSTANCE.sha(ProofProtocol.INSTANCE.canonical(
                actual.getJSONObject("witness").getJSONArray("signatures"))));
            var remote = company.call("/v1/proofs/"+proof,"GET",null);
            assertEquals(txpow,remote.getString("txpow_id"));
            assertEquals(job.getWire(),remote.getString("wire"));
            assertEquals(state.getString("transaction_id"),remote.getString("transaction_id"));
            capture(context, gatewayHttp,run.getString("shipment"),remote,local);
            var evidence = new JSONObject().put("proof",proof).put("event",job.getEvent())
                .put("transaction_id",state.getString("transaction_id")).put("txpow_id",txpow)
                .put("wire",job.getWire()).put("block_id",local.getString("block_id"))
                .put("height",local.getLong("block")).put("verified",true)
                .put("signatures_requested",run.getInt("txnsign"))
                .put("posts_requested",run.getInt("txnminepost"))
                .put("version",status.getString("version"));
            try (FileOutputStream out = new FileOutputStream(new File(output(context),"private-publication.json"))) {
                out.write(evidence.toString(2).getBytes(StandardCharsets.UTF_8));
            }
            System.out.println("TRACKIUM_PRIVATE_PUBLICATION " + evidence);
        } finally {
            reader.onDestroy();
        }
    }

    private void prepare(CompanyGateway company, SecureStore secure, JSONObject run) throws Exception {
        var coins = callNode("coins relevant:true tokenid:0x00").getJSONArray("response");
        String address = coins.getJSONObject(0).getString("address");
        assertTrue(address.matches("0x[0-9a-fA-F]{64}"));
        String funding = "fixture-funding";
        callNode("txncreate id:"+funding);
        callNode("txnaddamount id:"+funding+" amount:0.01 address:"+address+
            " fromaddress:"+address+" tokenid:0x00 burn:0 storestate:false");
        callNode("txnbasics id:"+funding);
        callNode("txnsign id:"+funding+" publickey:auto");
        var artifact = callNode("txnmine id:"+funding).getJSONObject("response");
        callNode("txnminepost data:"+artifact.getString("data"));
        callNode("txndelete id:"+funding);
        long deadline = SystemClock.elapsedRealtime() + 60_000;
        boolean funded = false;
        while (SystemClock.elapsedRealtime() < deadline && !funded) {
            var available = callNode("coins relevant:true sendable:true checkmempool:true tokenid:0x00 address:"+address)
                .getJSONArray("response");
            for (int i=0; i<available.length(); ++i)
                funded |= "0.01".equals(available.getJSONObject(i).getString("amount"));
            if (!funded) SystemClock.sleep(400);
        }
        assertTrue("Missing bounded private wallet input",funded);
        var invite = company.inspect(post("invite",new JSONObject()).toString());
        company.register(invite);
        post("approve",new JSONObject().put("id",invite.getId()).put("fingerprint",company.fingerprint()));
        company.claim(invite);
        var tracker = post("publication-tracker",new JSONObject());
        var route = new JSONArray().put(new JSONObject().put("name","Start").put("latitude",50.45).put("longitude",30.52))
            .put(new JSONObject().put("name","End").put("latitude",50.42).put("longitude",30.52));
        var shipment = company.call("/v1/shipments","POST",new JSONObject().put("name","Private proof acceptance")
            .put("device_id",tracker.getString("id")).put("route",route)
            .put("conditions",new JSONObject().put("temperature_min_c",0).put("temperature_max_c",8)));
        String shipmentId = shipment.getString("id");
        var event = company.call("/v1/shipments/"+shipmentId+"/events","GET",null).getJSONArray("events").getJSONObject(0);
        assertEquals("shipment_created",event.getString("event_type"));
        assertEquals("unverified",event.getString("source_trust"));
        String eventId = event.getString("id");
        var approved = post("publication-approval",new JSONObject().put("address",address).put("event",eventId));
        assertTrue(approved.getBoolean("approved"));
        assertEquals("local",approved.getString("publisher_kind"));
        String proof = approved.getString("proof_id");
        var packet = company.call("/v1/proofs/"+proof+"/local-job","GET",null);
        run.put("proof",proof).put("shipment",shipmentId).put("event",eventId).put("packet",packet)
            .put("tenant",company.state().getString("tenant_id"))
            .put("pin",company.call("/v1/proof-publisher","GET",null).getString("signer_fingerprint"));
        secure.write(RUN,run);
    }

    private JSONObject post(String action, JSONObject body) throws Exception {
        Request request = new Request.Builder().url(FIXTURE+"/fixture/"+action)
            .post(RequestBody.create(body.toString(),MediaType.get("application/json"))).build();
        try (var response = http.newCall(request).execute()) {
            String json = java.util.Objects.requireNonNull(response.body()).string();
            assertTrue(action+" returned "+response.code()+" "+json,response.isSuccessful());
            return new JSONObject(json);
        }
    }

    private JSONObject callNode(String command) throws Exception {
        JSONObject row = readNode(command);
        assertTrue(command.split(" ",2)[0]+" failed: "+row.optString("error",row.optString("transporterror")),
            row.optBoolean("status"));
        return row;
    }

    private JSONObject readNode(String command) throws Exception {
        AtomicReference<JSONObject> response = new AtomicReference<>();
        CountDownLatch done = new CountDownLatch(1);
        reader.Command(command,() -> GeneralParams.TEST_PARAMS,row -> { response.set(row); done.countDown(); });
        assertTrue("Private node did not answer",done.await(25,TimeUnit.SECONDS));
        return response.get();
    }

    private void awaitInclusion(String txpow) throws Exception {
        long deadline = SystemClock.elapsedRealtime() + 60_000;
        while (SystemClock.elapsedRealtime() < deadline) {
            if (callNode("txpow onchain:"+txpow).getJSONObject("response").optBoolean("found")) return;
            SystemClock.sleep(400);
        }
        fail("Private transaction was not included");
    }

    private void readOnlyRpc(ServerSocket server) {
        while (!server.isClosed()) {
            try (Socket socket = server.accept()) {
                socket.setSoTimeout(5000);
                var input = new BufferedInputStream(socket.getInputStream());
                String request = line(input);
                int length = 0;
                boolean authenticated = false;
                for (String header = line(input); !header.isEmpty(); header = line(input)) {
                    String lower = header.toLowerCase(java.util.Locale.ROOT);
                    if (lower.startsWith("content-length:")) length = Integer.parseInt(header.substring(15).trim());
                    if (lower.startsWith("authorization:")) authenticated =
                        header.substring(14).trim().equals("Basic "+
                            android.util.Base64.encodeToString("fixture:disposable-reader".getBytes(StandardCharsets.UTF_8),
                                android.util.Base64.NO_WRAP));
                }
                if (!authenticated || !request.startsWith("POST / ") || length < 1 || length > 120)
                    throw new IllegalArgumentException("Invalid fixture reader request");
                String command = new String(input.readNBytes(length),StandardCharsets.US_ASCII);
                if (!command.matches("status|txpow (block:[1-9][0-9]{0,17}|(txpowid|onchain):0x[0-9a-fA-F]{64})"))
                    throw new IllegalArgumentException("Fixture reader is read-only");
                byte[] result = readNode(command).toString().getBytes(StandardCharsets.UTF_8);
                socket.getOutputStream().write(("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: "+
                    result.length+"\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
                socket.getOutputStream().write(result);
                socket.getOutputStream().flush();
            } catch (Exception error) {
                if (!server.isClosed()) android.util.Log.e("PrivateProofReader",error.getClass().getSimpleName());
            }
        }
    }

    private String line(BufferedInputStream input) throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        for (int ch; (ch=input.read()) >= 0 && ch != '\n';) {
            if (bytes.size() > 4096) throw new IllegalArgumentException("Fixture header too large");
            if (ch != '\r') bytes.write(ch);
        }
        return bytes.toString("US-ASCII");
    }

    private File output(Context context) {
        File output = new File(context.getExternalFilesDir(null),"private-proof-review");
        output.mkdirs();
        return output;
    }

    private void capture(Context context, OkHttpClient gatewayHttp, String shipment, JSONObject proof, JSONObject inclusion) throws Exception {
        try (var scenario = ActivityScenario.launch(tech.trackium.cargo.MainActivity.class)) {
            AtomicReference<CompanyWorkspace> workspace = new AtomicReference<>();
            scenario.onActivity(activity -> {
                TrackiumRuntime.INSTANCE.get(activity.getApplication()).setListener(null);
                var controller = AppController.Companion.withCompanyClient((Application)activity.getApplication(),
                    store -> new CompanyGateway(store,gatewayHttp));
                var view = new CompanyWorkspace(activity,controller,() -> Unit.INSTANCE);
                Bundle state = new Bundle();
                state.putString("company.page","Evidence");
                state.putString("company.shipment",shipment);
                view.restore(state);
                view.resume();
                workspace.set(view);
            });
            String[] required = {proof.getString("txpow_id"),proof.getString("transaction_id"),proof.getString("wire"),
                inclusion.getString("block_id"),"Gateway verification · verified","PRIVATE CHAIN FIXTURE"};
            long deadline = SystemClock.elapsedRealtime() + 15000;
            java.util.concurrent.atomic.AtomicBoolean captured = new java.util.concurrent.atomic.AtomicBoolean();
            while (!captured.get() && SystemClock.elapsedRealtime() < deadline) {
                scenario.onActivity(activity -> {
                    View root = activity.findViewById(android.R.id.content);
                    StringBuilder labels = new StringBuilder();
                    readLabels(root,labels);
                    for (String expected: required) if (!labels.toString().contains(expected)) return;
                    assertFalse(labels.toString().contains("Open in Minima Explorer"));
                    Bitmap image = Bitmap.createBitmap(root.getWidth(),root.getHeight(),Bitmap.Config.ARGB_8888);
                    root.draw(new Canvas(image));
                    try (var file = new FileOutputStream(new File(output(context),"private-publication-core.png"))) {
                        image.compress(Bitmap.CompressFormat.PNG,100,file);
                    } catch (java.io.IOException error) { throw new AssertionError(error); }
                    image.recycle();
                    captured.set(true);
                });
                if (!captured.get()) SystemClock.sleep(150);
            }
            assertTrue("Core did not display the verified publication identity",captured.get());
            scenario.onActivity(activity -> workspace.get().pause());
        }
    }

    private void readLabels(View view,StringBuilder result) {
        if (view instanceof TextView) result.append(((TextView)view).getText()).append('\n');
        if (view instanceof ViewGroup) {
            ViewGroup parent = (ViewGroup)view;
            for (int i=0; i<parent.getChildCount(); ++i) readLabels(parent.getChildAt(i),result);
        }
    }
}
