package tech.trackium.cargo

import android.app.AlertDialog
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import com.google.zxing.integration.android.IntentIntegrator
import java.io.IOException
import java.time.Instant
import org.json.JSONObject
import tech.trackium.designsystem.R as Design

/** Company presentation shares the existing host Activity and its secure window. */
internal class CompanyWorkspace(
    private val activity: MainActivity,
    private val controller: AppController,
    private val localTools: () -> Unit
) {
    companion object { const val SCAN_REQUEST = 782 }
    private val api get() = controller.company
    private val main = Handler(Looper.getMainLooper())
    private val primary = WorkspaceChrome.roots.keys
    private val pages = primary + listOf("Company", "Settings", "Minima", "Evidence", "Activity", "Shipment", "Device")
    private var page = "Home"
    private data class Destination(val page: String, val shipment: String?, val device: String?, val section: String) {
        fun encode() = listOf(page,shipment.orEmpty(),device.orEmpty(),section).joinToString("|")
    }
    private val backStack = ArrayDeque<Destination>()
    private var tab = "Home"
    private var shipmentSection = "Overview"
    internal var shipmentId: String? = null
    internal var deviceId: String? = null
    @Volatile private var active = false
    private var busy = false
    @Volatile private var generation = 0
    private var error = ""
    private var offline = false
    private var lastSuccess = 0L
    private var search = ""
    private var status = "All"
    private var activityFilter = "All"
    private var eventAfter = 0
    private val offlineRoads by lazy { runCatching { FieldRoads.offlineRoads(controller.secure.read("field-basemap")) }.getOrDefault(emptyList()) }
    private var shipmentCursor: String? = null
    private var deviceCursor: String? = null
    private var dialog: AlertDialog? = null
    private val cache = linkedMapOf<String, JSONObject>()
    private var grant = ""
    private var viewportId: String? = null
    private val vectorCameras = mutableMapOf<String,org.maplibre.android.camera.CameraPosition>()
    internal var viewport = ObservationPlot.Viewport()
        private set
    private lateinit var area: LinearLayout
    private var scroll: ScrollView? = null
    private var rendered = ""
    private val positions = mutableMapOf<String, Int>()
    private val workflows = CompanyWorkflows(this)
    private val tick = object : Runnable {
        override fun run() {
            if (!active) return
            val pending = api.pending()
            if (!busy && page == "Company" && pending != null) claim(pending)
            else if (!busy && api.connected() && (api.validUntil() <= System.currentTimeMillis() ||
                    lastSuccess + 30_000 <= System.currentTimeMillis())) refresh()
            main.postDelayed(this, 5_000)
        }
    }

    fun restore(state: Bundle?) {
        page = state?.getString("company.page")?.takeIf(pages::contains) ?: "Home"
        tab = state?.getString("company.tab")?.takeIf(primary::contains)
            ?: page.takeIf(primary::contains) ?: "More"
        shipmentSection = state?.getString("company.section") ?: "Overview"
        state?.getStringArrayList("company.back")?.takeLast(16)?.forEach { entry ->
            val parts = entry.split('|')
            if (parts.size == 4 && parts[0] in pages) {
                backStack.addLast(Destination(parts[0],parts[1].ifEmpty { null },parts[2].ifEmpty { null },parts[3]))
            }
        }
        shipmentId = state?.getString("company.shipment")
        deviceId = state?.getString("company.device")
        search = state?.getString("company.search").orEmpty()
        status = state?.getString("company.status") ?: "All"
        viewportId = shipmentId
        shipmentId?.let { id ->
            @Suppress("DEPRECATION")
            state?.getParcelable<org.maplibre.android.camera.CameraPosition>("company.vectorCamera")?.let {
                vectorCameras[id] = it
            }
        }
        viewport = ObservationPlot.Viewport(
            state?.getFloat("company.zoom", 1f) ?: 1f,
            state?.getFloat("company.x") ?: 0f,
            state?.getFloat("company.y") ?: 0f,
            state?.getBoolean("company.fit") ?: false
        )
    }

    fun save(out: Bundle) {
        out.putString("company.page", page)
        out.putString("company.tab",tab)
        out.putString("company.section",shipmentSection)
        out.putStringArrayList("company.back",ArrayList(backStack.map { it.encode() }))
        out.putString("company.shipment", shipmentId)
        out.putParcelable("company.vectorCamera",vectorCameras[shipmentId])
        out.putString("company.device", deviceId)
        out.putString("company.search", search)
        out.putString("company.status", status)
        out.putFloat("company.zoom", viewport.zoom)
        out.putFloat("company.x", viewport.x)
        out.putFloat("company.y", viewport.y)
        out.putBoolean("company.fit", viewport.fitRoute)
    }

    fun resume() {
        active = true
        if (api.connected()) offline = true
        main.removeCallbacks(tick)
        main.postDelayed(tick, 5_000)
        refresh()
    }

    fun pause() {
        generation++
        active = false
        main.removeCallbacks(tick)
        dialog?.dismiss()
    }

    private fun currentDestination() = Destination(page,shipmentId,deviceId,shipmentSection)

    fun back(): Boolean {
        val previous = backStack.removeLastOrNull()
        if (previous != null) {
            previous.shipment?.let(::rememberShipment)
            shipmentId = previous.shipment
            deviceId = previous.device
            shipmentSection = previous.section
            changePage(previous.page)
            return true
        }
        if (page == "Home") return false
        navigate("Home")
        return true
    }

    private fun navigate(destination: String) {
        if (destination == page) return
        backStack.clear()
        tab = destination
        changePage(destination)
    }

    fun open(destination: String) {
        if (destination == page) return
        pushDestination()
        changePage(destination)
    }

    private fun pushDestination() {
        if (backStack.size == 16) backStack.removeFirst()
        backStack.addLast(currentDestination())
    }

    private fun changePage(destination: String) {
        page = destination
        generation++
        error = ""
        retry = null
        refresh()
    }

    fun shipment(id: String, destination: String = "Shipment") {
        if (page != destination) pushDestination()
        if (id != shipmentId) shipmentSection = "Overview"
        rememberShipment(id)
        if (page == destination) refresh() else changePage(destination)
    }

    internal fun section() = shipmentSection
    internal fun selectSection(section: String) {
        shipmentSection = section
        scroll = null
        render()
    }

    private fun rememberShipment(id: String) {
        shipmentId = CompanyProtocol.id(id)
        if (viewportId != id) {
            eventAfter = 0
            viewport = ObservationPlot.Viewport()
            viewportId = id
        }
    }

    private fun openDevice(id: String) {
        pushDestination()
        deviceId = CompanyProtocol.id(id)
        changePage("Device")
    }

    private fun syncGrant() {
        val id = api.state().optString("id").takeIf { api.connected() }.orEmpty()
        if (grant != id) {
            if (grant.isNotEmpty()) {
                cache.clear()
                retry = null
                error = ""
                positions.clear()
                shipmentId = null
                deviceId = null
                search = ""
                shipmentCursor = null
                deviceCursor = null
            }
            grant = id
            lastSuccess = 0L
        }
    }

    private fun shipList() = "/v1/shipments?limit=30" + (shipmentCursor?.let { "&cursor=$it" } ?: "") +
        if (status == "Archived") "&view=archived" else ""
    private fun deviceList() = "/v1/devices?limit=30" + (deviceCursor?.let { "&cursor=$it" } ?: "")
    private fun recentEvents(item: JSONObject) = "/v1/shipments/" + CompanyProtocol.id(item.getString("id")) +
        "/events?limit=5&after=" + (item.optLong("event_sequence") - 5).coerceAtLeast(0)
    private fun shipPath() = shipmentId?.let { "/v1/shipments/$it" }
    private fun devicePath() = deviceId?.let { "/v1/devices/$it" }

    private fun refresh() {
        syncGrant()
        if (!active || !api.connected() || busy || page in listOf("Minima", "Settings", "More")) {
            render()
            return
        }
        val selectedPage = page
        val ship = shipPath()
        val device = devicePath()
        val ships = shipList()
        val devices = deviceList()
        val eventPage = eventAfter
        run({
            val rows = linkedMapOf<String, JSONObject>()
            fun get(path: String, optional: Boolean = false): JSONObject? {
                return try { api.call(path).also { rows[path] = it } }
                catch (e: CompanyFailure) { if (optional && e.status in setOf(403, 404)) null else throw e }
            }
            get("/v1/session")
            when (selectedPage) {
                "Home" -> {
                    val shipments = records(get(ships),"shipments")
                    val latest = shipments.sortedByDescending { it.optString("updated_at") }
                    for (item in latest.take(3)) {
                        val path = "/v1/shipments/" + CompanyProtocol.id(item.getString("id"))
                        get(recentEvents(item),true)
                        if (item.optString("status") == "active") get("$path/completion",true)
                    }
                }
                "Shipments" -> get(ships)
                "Devices" -> get(devices)
            }
            if (selectedPage in listOf("Fleet","Activity","Evidence")) get(ships)
            if (ship != null) when (selectedPage) {
                "Fleet" -> {
                    val item = get(ship)
                    get("$ship/road-routes/active", true)
                    val tracker = item?.optString("device_id").orEmpty()
                    if (tracker.isNotBlank()) {
                        val path = "/v1/devices/" + CompanyProtocol.id(tracker)
                        get(path, true)
                        get("$path/location", true)
                        get("$path/events?limit=30", true)
                    }
                }
                "Shipment" -> {
                    get(ship)
                    get("$ship/road-routes", true)
                    get("$ship/operations?limit=50", true)
                    get("$ship/completion", true)
                    get("$ship/assignments", true)
                }
                "Activity" -> {
                    get(ship)
                    get("$ship/events?limit=100&after=$eventPage")
                    get("$ship/evidence-timeline", true)
                }
                "Evidence" -> {
                    get(ship)
                    get("$ship/proofs?limit=50")
                    get("/v1/proof-publisher")
                    get("$ship/events?limit=100")
                    if (rows["/v1/session"]?.optBoolean("integritas_proofs") == true) get("/v1/integritas/proofs",true)
                }
            }
            if (selectedPage == "Device" && device != null) {
                get(device)
                get("$device/location")
                get("$device/events?limit=30")
                get("$device/diagnostics", true)
                get("$device/radio-positions", true)
            }
            rows
        }) { data ->
            cache.putAll(data)
            while (cache.size > 45) cache.remove(cache.keys.first())
            offline = false
            lastSuccess = System.currentTimeMillis()
        }
    }

    private fun <T> run(work: () -> T, done: (T) -> Unit) {
        if (busy || !active) return
        val token = generation
        busy = true
        error = ""
        render()
        controller.companyIo.execute {
            val result = runCatching(work)
            main.post {
                busy = false
                if (!active || activity.isDestroyed || !TrackiumCoreAccess.authorized()) return@post
                syncGrant()
                if (token != generation) {
                    refresh()
                    return@post
                }
                result.fold(done) { e ->
                    offline = e is IOException && e !is CompanyFailure || e is CompanyFailure && e.status >= 500
                    error = if (offline) "Gateway is unavailable. Reconnect and refresh." else
                        e.message?.take(200) ?: "The operation could not be completed."
                }
                render()
            }
        }
    }

    fun scanned(raw: String) {
        if (!active) return
        if (page != "Company") {
            pushDestination()
            generation++
            page = "Company"
        }
        run({
            try { api.inspect(raw) }
            catch (e: android.util.MalformedJsonException) { error("This QR is not a supported company invitation.") }
        }) { invitation ->
            val fingerprint = api.fingerprint()
            dialog = AlertDialog.Builder(activity).setTitle("Connect to ${invitation.name}?")
                .setMessage("This installation can manage company logistics. Compare this fingerprint with the company owner.\n\n$fingerprint")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Connect") { _, _ ->
                    run({ api.register(invitation) }) {}
                }.show()
        }
    }

    private fun claim(pending: CompanyGateway.Invitation) {
        run({
            try { api.claim(pending); true }
            catch (e: CompanyFailure) { if (e.status == 409) false else throw e }
        }) { connected ->
            if (connected) {
                offline = false
                navigate("Home")
            }
        }
    }

    internal fun localPublicationState(id: String): JSONObject? =
        runCatching { controller.store.load(CompanyProtocol.id(id)) }.getOrNull()
            ?.takeIf { it.optString("tenant_id") == api.state().optString("tenant_id") }

    internal fun reviewEmbeddedPublication(shipment: String, event: String, proof: String, description: String) {
        if (!canWrite()) return
        val epoch = generation
        val session = api.state()
        val tenant = CompanyProtocol.id(session.getString("tenant_id"))
        val grantId = session.getString("id")
        fun authorized() = active && generation == epoch && controller.foreground &&
            api.state().optString("id") == grantId && api.state().optString("tenant_id") == tenant
        val gateway = object : GatewayPort {
            override val origin = OfficialDeviceAccess.origin
            override val tenant = tenant
            override fun checkpoint(id: String, input: JSONObject): JSONObject {
                check(authorized())
                return api.call("/v1/proofs/${CompanyProtocol.id(id)}/local-checkpoint","POST",input)
            }
            override fun result(id: String, input: JSONObject): JSONObject {
                check(authorized())
                return api.call("/v1/proofs/${CompanyProtocol.id(id)}/local-result","POST",input)
            }
        }
        data class Review(val packet: JSONObject,val pin: String,val job: ProofProtocol.Job,val readiness: JSONObject)
        run({
            check(authorized())
            val publisher = api.call("/v1/proof-publisher")
            val policy = publisher.getJSONObject("policy")
            check(publisher.getBoolean("enabled") && policy.getString("publisher_kind") == "local" &&
                policy.getString("publisher_transport") == "android_minimaapi")
            val pin = publisher.getString("signer_fingerprint")
            require(Regex("[a-f0-9]{64}").matches(pin))
            val pinFile = "proof-signer-$tenant"
            val accepted = controller.secure.read(pinFile).optString("fingerprint")
            check(accepted.isEmpty() || accepted == pin) { "Gateway publication signer changed; contact company administration." }
            val id = CompanyProtocol.id(proof)
            val previous = controller.store.load(CompanyProtocol.id(id))
            val packet = if (previous?.optBoolean("sign_requested") == true)
                previous.getJSONObject("job") else api.call("/v1/proofs/$id/local-job")
            val job = ProofProtocol.job(packet,pin)
            require(job.id == id && job.event == event && job.proof.getString("shipment_id") == shipment &&
                job.address.equals(policy.getString("publisher_address"),ignoreCase = true) &&
                job.records.getJSONObject(0).getString("tenant_id") == tenant)
            require(job.proof.getJSONObject("commitment").getString("source_trust") != "synthetic") {
                "Synthetic events cannot be published from the embedded wallet."
            }
            val readiness = if (previous?.optBoolean("sign_requested") == true) JSONObject()
                else EmbeddedPublication(activity,job,controller.store,false,::authorized).use { port ->
                    NativePublisher(controller.store,port,gateway,::authorized).readiness(job)
                }
            Review(packet,pin,job,readiness)
        }) { review ->
            val job = review.job
            form("Publish to Minima Mainnet","Approve and publish") { fields ->
                val record = job.records.getJSONObject(job.records.length()-1)
                val title = data("/v1/shipments/$shipment")?.optString("name").orEmpty()
                if (title.isNotBlank()) label(fields,title,16f,true)
                label(fields,record.optString("event_type").replace('_',' '),14f,true)
                label(fields,description,13f)
                label(fields,"Commitment · ${job.wire}",13f)
                label(fields,"Wallet · ${job.address}",13f)
                val funds = review.readiness.optString("spendable_minima")
                if (funds.isNotEmpty()) label(fields,"Available $funds MINIMA · input limit ${job.maxInput} MINIMA")
                else label(fields,"Resume the original transaction from the saved journal. No new signature will be created.")
                label(fields,"0.001 MINIMA self-transfer · zero requested burn. This uses the embedded wallet and may temporarily lock inputs.")
                val consent = input(fields,"Type PUBLISH MAINNET to confirm")
                ({
                    require(consent.text.toString() == "PUBLISH MAINNET") { "Confirm this exact publication." }
                    run({
                        check(authorized())
                        controller.secure.write("proof-signer-$tenant",JSONObject().put("fingerprint",review.pin))
                        EmbeddedPublication(activity,job,controller.store,true,::authorized).use { port ->
                            NativePublisher(controller.store,port,gateway,::authorized)
                                .run(review.packet,review.pin,"PUBLISH MAINNET ${job.event}",true,true,1)
                        }
                    }) { result ->
                        form("Minima publication","Done") { panel ->
                            label(panel,result.optString("phase").replace('_',' '))
                            label(panel,result.optString("txpow_id"),13f)
                            ({ refresh() })
                        }
                    }
                })
            }
        }
    }

    internal fun mutate(path: String, method: String, body: JSONObject? = null, safeReplay: Boolean = false,
        success: (JSONObject) -> Unit = { refresh() }) {
        if (!canWrite()) return
        retry = if (safeReplay) ({ mutate(path, method, body, true, success) }) else null
        run({ api.call(path, method, body) }) { result ->
            retry = null
            success(result)
        }
    }
    private var retry: (() -> Unit)? = null
    internal fun fetch(path: String, done: (JSONObject) -> Unit) = run({ api.call(path) }, done)
    internal fun canWrite() = api.connected() && !offline && api.validUntil() > System.currentTimeMillis() && !busy
    internal fun data(path: String) = if (api.connected() && api.validUntil() > System.currentTimeMillis()) cache[path] else null
    internal fun records(value: JSONObject?, key: String) = CargoPresentation.records(value?.optJSONArray(key))

    internal fun dp(value: Int) = (value * activity.resources.displayMetrics.density).toInt()
    internal fun color(id: Int) = activity.getColor(id)
    internal fun label(parent: LinearLayout, caption: String, size: Float = 16f, title: Boolean = false) =
        TextView(activity).apply {
            text = caption
            textSize = size
            setTextColor(color(if (title) Design.color.tc_ds1_text else Design.color.tc_ds1_text_secondary))
            setPadding(0, dp(5), 0, dp(5))
            if (title) { setTypeface(null, Typeface.BOLD); isAccessibilityHeading = true }
            parent.addView(this)
        }
    internal fun action(parent: LinearLayout, caption: String, enabled: Boolean = true,
        primary: Boolean = false, go: () -> Unit) = Button(activity).apply {
        text = caption
        isAllCaps = false
        textSize = 14f
        minHeight = dp(48)
        gravity = android.view.Gravity.CENTER
        setPadding(dp(14),dp(8),dp(14),dp(8))
        setTextColor(color(when {
            !enabled -> Design.color.tc_ds1_disabled_text
            primary -> Design.color.tc_ds1_on_accent
            else -> Design.color.tc_ds1_accent
        }))
        background = WorkspaceChrome.ripple(activity,color(when {
            !enabled -> Design.color.tc_ds1_disabled_container
            primary -> Design.color.tc_ds1_accent
            else -> Design.color.tc_ds1_surface_raised
        }),dp(12).toFloat())
        isEnabled = enabled
        setOnClickListener { go() }
        parent.addView(this,LinearLayout.LayoutParams(-1,-2).apply { topMargin = dp(6) })
    }

    internal fun item(parent: LinearLayout, title: String, detail: String, go: (() -> Unit)? = null) {
        val row = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            minimumHeight = dp(52)
            setPadding(dp(12),dp(4),dp(12),dp(4))
            background = WorkspaceChrome.ripple(activity,color(Design.color.tc_ds1_surface_raised),dp(10).toFloat())
            if (go != null) {
                contentDescription = listOf(title,detail).filter(String::isNotBlank).joinToString(". ")
                isFocusable = true
                setOnClickListener { go() }
            }
        }
        parent.addView(row,LinearLayout.LayoutParams(-1,-2).apply { topMargin = dp(6) })
        label(row,if (go == null) title else "$title  ›",15f,true)
        if (detail.isNotBlank()) label(row,detail,13f)
    }

    internal fun badge(parent: LinearLayout, caption: String, tone: Int = Design.color.tc_ds1_accent) =
        TextView(activity).apply {
            text = caption
            textSize = 12f
            setTypeface(null,Typeface.BOLD)
            setTextColor(color(tone))
            setPadding(dp(10),dp(4),dp(10),dp(4))
            background = WorkspaceChrome.shape(color(Design.color.tc_ds1_surface_raised),dp(12).toFloat())
            parent.addView(this,LinearLayout.LayoutParams(-2,-2).apply { topMargin = dp(4) })
        }
    internal fun card(parent: LinearLayout, heading: String) = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(16),dp(12),dp(16),dp(12))
        background = GradientDrawable().apply {
            setColor(color(Design.color.tc_ds1_surface))
            setStroke(dp(1), color(Design.color.tc_ds1_outline_subtle))
            cornerRadius = dp(16).toFloat()
        }
        parent.addView(this, LinearLayout.LayoutParams(-1,-2).apply { bottomMargin = dp(12) })
        label(this,heading,19f,true)
    }
    internal fun input(parent: LinearLayout, title: String, value: String = "", multi: Boolean = false): EditText {
        label(parent,title,13f,true)
        return EditText(activity).apply {
            hint = title
            contentDescription = title
            setText(value)
            if (!multi) setSingleLine(true)
            minHeight = dp(48)
            parent.addView(this, LinearLayout.LayoutParams(-1,-2))
        }
    }

    internal fun form(title: String, submit: String, fields: (LinearLayout) -> (() -> Unit)) {
        val panel = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20),dp(8),dp(20),dp(8))
        }
        val submitForm = fields(panel)
        val problem = label(panel,"",14f).apply {
            visibility = View.GONE
            setTextColor(color(Design.color.tc_ds1_danger))
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        val container = ScrollView(activity).apply { addView(panel) }
        dialog = AlertDialog.Builder(activity).setTitle(title).setView(container)
            .setNegativeButton("Cancel",null).setPositiveButton(submit, null).create()
        val sheet = requireNotNull(dialog)
        sheet.setOnShowListener {
            sheet.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                try { submitForm(); sheet.dismiss() }
                catch (e: Exception) {
                    problem.text = e.message ?: "Check the values and try again."
                    problem.visibility = View.VISIBLE
                    container.post { container.fullScroll(View.FOCUS_DOWN) }
                }
            }
        }
        sheet.window?.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
        sheet.show()
    }

    internal fun choiceField(parent: LinearLayout, title: String, values: List<String>): () -> Int {
        label(parent,title,13f,true)
        val select = android.widget.Spinner(activity).apply {
            contentDescription = title
            minimumHeight = dp(48)
            adapter = android.widget.ArrayAdapter(activity,android.R.layout.simple_spinner_dropdown_item,values)
        }
        parent.addView(select)
        return { select.selectedItemPosition }
    }

    internal fun segments(parent: LinearLayout, options: List<String>, selected: String, select: (String) -> Unit) {
        val row = LinearLayout(activity).apply {
            setPadding(dp(4),dp(4),dp(4),dp(4))
            background = WorkspaceChrome.shape(color(Design.color.tc_ds1_surface_raised),dp(14).toFloat())
        }
        parent.addView(row,LinearLayout.LayoutParams(-1,-2).apply { bottomMargin = dp(12) })
        for (option in options) {
            val active = option == selected
            val control = Button(activity).apply {
                text = option
                textSize = 13f
                isAllCaps = false
                minWidth = 0
                minHeight = dp(48)
                setPadding(dp(3),0,dp(3),0)
                isSelected = active
                setTextColor(color(if (active) Design.color.tc_ds1_accent else Design.color.tc_ds1_text_secondary))
                background = WorkspaceChrome.ripple(activity,color(
                    if (active) Design.color.tc_ds1_surface else Design.color.tc_ds1_surface_raised),dp(10).toFloat())
                setOnClickListener { select(option) }
            }
            row.addView(control,LinearLayout.LayoutParams(0,-1,1f))
        }
    }

    internal fun choose(title: String, options: List<String>, onChoice: (Int) -> Unit) {
        if (options.isEmpty()) return
        dialog = AlertDialog.Builder(activity).setTitle(title).setItems(options.toTypedArray()) { _, i ->
            onChoice(i)
        }.setNegativeButton("Cancel",null).show()
    }

    fun render() {
        if (activity.isDestroyed) return
        syncGrant()
        scroll?.let { positions[rendered] = it.scrollY }
        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(color(Design.color.tc_ds1_canvas))
            setOnApplyWindowInsetsListener { view, insets ->
                if (android.os.Build.VERSION.SDK_INT >= 30) {
                    val edges = insets.getInsets(android.view.WindowInsets.Type.systemBars() or
                        android.view.WindowInsets.Type.displayCutout() or android.view.WindowInsets.Type.ime())
                    view.setPadding(edges.left,edges.top,edges.right,edges.bottom)
                }
                insets
            }
        }
        activity.setContentView(root)
        root.requestApplyInsets()
        val header = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20),dp(10),dp(20),dp(8))
            setBackgroundColor(color(Design.color.tc_ds1_surface))
        }
        root.addView(header)
        val heading = LinearLayout(activity).apply { gravity = android.view.Gravity.CENTER_VERTICAL }
        header.addView(heading)
        val titles = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        heading.addView(titles,LinearLayout.LayoutParams(0,-2,1f))
        label(titles,"Trackium Core",12f)
        label(titles,page,25f,true)
        if (api.connected() && page !in listOf("Settings","Minima","Company","More")) {
            val refreshButton = android.widget.ImageButton(activity).apply {
                setImageResource(android.R.drawable.ic_popup_sync)
                setColorFilter(color(Design.color.tc_ds1_accent))
                contentDescription = "Refresh"
                isEnabled = !busy
                background = WorkspaceChrome.ripple(activity,color(Design.color.tc_ds1_surface_raised),dp(12).toFloat())
                setOnClickListener { refresh() }
            }
            heading.addView(refreshButton,LinearLayout.LayoutParams(dp(48),dp(48)))
        }
        if (api.connected()) {
            val source = when {
                api.validUntil() <= System.currentTimeMillis() -> "Access needs renewal"
                offline -> "Offline · last loaded data"
                lastSuccess == 0L -> "Checking connection"
                else -> "Gateway · updated " + java.text.DateFormat.getTimeInstance().format(java.util.Date(lastSuccess))
            }
            badge(header,"${api.name()} · $source",if (offline) Design.color.tc_ds1_warning else Design.color.tc_ds1_accent)
        }
        if (busy) root.addView(ProgressBar(activity,null,android.R.attr.progressBarStyleHorizontal).apply {
            isIndeterminate = true
            contentDescription = "Loading company workspace"
        }, LinearLayout.LayoutParams(-1,dp(4)))
        area = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16),dp(12),dp(16),dp(10))
        }
        val contentScroll = ScrollView(activity).apply { isSaveEnabled = false; addView(area) }
        root.addView(contentScroll, LinearLayout.LayoutParams(-1,0,1f))
        scroll = contentScroll
        rendered = "$page/${shipmentId.orEmpty()}/${deviceId.orEmpty()}"
        val y = positions[rendered] ?: 0
        contentScroll.post { contentScroll.scrollTo(0,y) }
        root.addView(WorkspaceChrome.navigation(activity,tab,::dp,::navigate))

        if (error.isNotBlank()) {
            label(area,error,15f).accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE

        }
        if (retry != null && canWrite()) action(area,"Retry last request") { retry?.invoke() }

        if (page !in listOf("Home","Company","Minima","Settings","More") && !api.connected()) {
            label(area,"Connect a company to open this workspace.")
            action(area,"Connect company") { open("Company") }
            return
        }
        when (page) {
            "Home" -> home()
            "More" -> more()
            "Company" -> company()
            "Settings" -> settings()
            "Minima" -> minima()
            "Shipments" -> shipments()
            "Fleet" -> fleet()
            "Shipment" -> shipPath()?.let { workflows.shipment(area,it) }
            "Devices" -> devices()
            "Device" -> devicePath()?.let { workflows.device(area,it) }
            "Activity" -> activity()
            "Evidence" -> evidence()
        }
    }

    private fun home() {
        if (!api.connected()) {
            val node = card(area,"Standalone Core")
            badge(node,"Local Minima")
            label(node,controller.coreState)
            item(node,"Minima and Wallet","Node status and local wallet access") { open("Minima") }
            val connection = card(area,"Company logistics")
            label(connection,"Connect to manage your company’s shipments, trackers and evidence.")
            action(connection,"Connect company",primary = true) { open("Company") }
            return
        }
        val rows = records(data(shipList()),"shipments")
        val active = rows.count { it.optString("status") == "active" }
        val attention = rows.filter { row ->
            val shipment = "/v1/shipments/" + row.getString("id")
            row.optBoolean("temperature_violation") || row.optBoolean("route_violation") ||
                records(data("$shipment/completion"),"unmet_conditions").isNotEmpty()
        }
        val overview = card(area,"Shipment attention")
        badge(overview,"$active active · ${attention.size} require attention",
            if (attention.isEmpty()) Design.color.tc_ds1_accent else Design.color.tc_ds1_warning)
        label(overview,"Based on the loaded shipment page.",13f)
        if (attention.isEmpty()) label(overview,if (busy) "Checking shipments…" else "No open alerts in this page.")
        for (row in attention.take(4)) {
            val signals = buildList {
                if (row.optBoolean("temperature_violation")) add("Temperature alert")
                if (row.optBoolean("route_violation")) add("Route alert")
                val checks = records(data("/v1/shipments/${row.getString("id")}/completion"),"unmet_conditions")
                if (checks.isNotEmpty()) add("${checks.size} completion checks")
            }
            item(overview,row.optString("name"),signals.joinToString(" · ")) { shipment(row.getString("id")) }
        }
        action(overview,"Create shipment",canWrite(),primary = true) { workflows.shipmentForm(null,null) }
        val recent = card(area,"Recent activity")
        val recentRows = rows.flatMap { shipment ->
            records(data(recentEvents(shipment)),"events").map { shipment to it }
        }.sortedByDescending { it.second.optString("event_time") }.take(4)
        if (recentRows.isEmpty()) label(recent,"No recent events loaded.")
        for ((row,event) in recentRows) {
            item(recent,event.optString("event_type").replace('_',' '),
                "${row.optString("name")} · ${event.optString("event_time")}") { shipment(row.getString("id"),"Activity") }
        }
    }

    private fun more() {
        val work = card(area,"Company workspace")
        item(work,"Activity","Shipment events and operational reports") { open("Activity") }
        item(work,"Evidence","Verification and publication records") { open("Evidence") }
        item(work,"Company",if (api.connected()) api.name() else "Connect with a QR invitation") { open("Company") }
        val local = card(area,"Core")
        item(local,"Minima","Embedded node status and local tools") { open("Minima") }
        if (CoreShellNavigation.hasWallet())
            item(local,"Wallet","Open the local Minima wallet") { CoreShellNavigation.openWallet(activity) }
        item(local,"Settings","Appearance and advanced tools") { open("Settings") }
    }

    private fun company() {
        val pending = api.pending()
        val state = card(area,api.name().ifBlank { "Connect to your company" })
        when {
            api.connected() -> {
                label(state,"Manage your company’s shipments, devices and evidence.")
                action(state,"Disconnect company",!busy) {
                    dialog = AlertDialog.Builder(activity).setTitle("Disconnect company?")
                        .setMessage("This removes this installation’s company access. You can reconnect with a new invitation.")
                        .setNegativeButton("Cancel",null).setPositiveButton("Disconnect") { _,_ ->
                            run({ api.disconnect() }) { offline = false; navigate("Home") }
                        }.show()
                }
            }
            pending != null -> {
                label(state,"Waiting for company approval")
            if (pending.expires > System.currentTimeMillis()) label(state,"Invitation expires at " +
                java.text.DateFormat.getTimeInstance().format(java.util.Date(pending.expires)))
                label(state,"Ask the company owner to compare this fingerprint.")
                label(state,runCatching(api::fingerprint).getOrDefault("Fingerprint unavailable"))
                action(state,"Check approval",!busy) { claim(pending) }
                action(state,"Forget invitation",!busy) { run({ api.disconnect() }) {} }
            }
            else -> label(state,"Scan the invitation from your company owner.")
        }
        if (!api.connected()) action(state,"Scan company QR",!busy) {
            IntentIntegrator(activity).apply {
                setRequestCode(SCAN_REQUEST)
                setDesiredBarcodeFormats(IntentIntegrator.QR_CODE)
                setPrompt("Scan a Trackium company invitation")
                setBeepEnabled(false)
                setOrientationLocked(false)
                initiateScan()
            }
        }
    }

    private fun settings() {
        val theme = card(area,"Appearance")
        action(theme,"System, light or dark") {
            choose("Appearance",listOf("System","Light","Dark")) { index ->
                tech.trackium.designsystem.ThemePreference.set(activity,listOf("system","light","dark")[index])
                activity.recreate()
            }
        }
        val local = card(area,"Local tools")
        action(local,"Tracker activation, field maps and advanced diagnostics") { pause(); localTools() }
    }

    private fun minima() {
        val node = card(area,"Embedded Minima")
        label(node,controller.coreState)
        action(node,"Refresh local node status",!controller.busy.get()) { controller.connectCore() }
        action(node,"Return to the Minima and Wallet host") { activity.finish() }
        action(node,"Open independent field tools") { pause(); localTools() }
    }

    private fun selectedShipments(): List<JSONObject> = records(data(shipList()),"shipments")
    private fun shipments() {
        val tools = card(area,"Shipment workspace")
        action(tools,"Create shipment",canWrite(),primary = true) { workflows.shipmentForm(null,null) }
        action(tools,"Filter · $status") {
            val values = listOf("All","Draft","Active","Delivered","Completed","Cancelled","Archived")
            choose("Shipment status",values) { status = values[it]; shipmentCursor = null; refresh() }
        }
        action(tools,if (search.isBlank()) "Search loaded shipments" else "Search · $search") {
            form("Find shipment","Search") { view ->
                val field = input(view,"Shipment name",search)
                ({ search = field.text.toString().trim(); render() })
            }
        }
        val rows = selectedShipments().filter {
            it.optString("name").contains(search,true) &&
                (status in listOf("All","Archived") || it.optString("status").equals(status,true))
        }
        if (rows.isEmpty()) label(area,"No matching shipments on this page.")
        for (item in rows) {
            item(area,item.optString("name"),item.optString("status").replaceFirstChar(Char::uppercase)) {
                shipment(item.getString("id"))
            }
        }
        pageButtons(data(shipList()),shipmentCursor) { shipmentCursor = it; refresh() }
    }

    private fun pageButtons(result: JSONObject?, cursor: String?, update: (String?) -> Unit) {
        if (cursor != null) action(area,"First page") { update(null) }
        val next = result?.opt("next_cursor") as? String
        if (next != null) action(area,"Next page") { update(CompanyProtocol.id(next)) }
    }

    private fun selector(parent: LinearLayout) {
        val rows = selectedShipments()
        action(parent,"Choose shipment",rows.isNotEmpty()) {
            choose("Select shipment",rows.map { it.optString("name") }) { i ->
                rememberShipment(rows[i].getString("id"))
                refresh()
            }
        }
        pageButtons(data(shipList()),shipmentCursor) { shipmentCursor = it; refresh() }
    }

    private fun revisionRoad(revision: JSONObject?, fallback: List<LocalFieldPlan.Stop>): FieldRoads.Road? {
        val calculation = revision?.optJSONObject("calculation") ?: return null
        return runCatching {
            val points = records(revision,"stops").map {
                LocalFieldPlan.Stop(it.getDouble("latitude"),it.getDouble("longitude"))
            }.ifEmpty { fallback }
            FieldRoads.fromGateway(calculation,points)
        }.getOrNull()
    }

    internal fun previewRoadRevision(panel: LinearLayout, revision: JSONObject, shipment: JSONObject) {
        val stops = records(shipment,"route").map {
            LocalFieldPlan.Stop(it.optDouble("latitude"),it.optDouble("longitude"))
        }
        val road = revisionRoad(revision,stops)
        if (road == null) {
            label(panel,"Calculated road geometry is unavailable for this revision.",13f)
            return
        }
        label(panel,"Valhalla · ${road.meters / 1000.0} km · ${(road.seconds + 59) / 60} min",14f,true)
        label(panel,"Routing graph · ${road.snapshot}",13f)
        val frame = android.widget.FrameLayout(activity)
        val fallback = ObservationPlot(activity,null,emptyList(),road.stops,road,offlineRoads,ObservationPlot.Viewport(),
            color(Design.color.tc_ds1_warning),color(Design.color.tc_ds1_accent),color(Design.color.tc_ds1_text_secondary))
        val dark = activity.resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK ==
            android.content.res.Configuration.UI_MODE_NIGHT_YES
        if (!offline) {
            val vector = FleetVectorMap(activity,dark,road.legs,road.stops,emptyList(),null,null,{}, { _, _ -> },
                { if (it) fallback.visibility = android.view.View.GONE })
            frame.addView(vector,android.widget.FrameLayout.LayoutParams(-1,-1))
        }
        frame.addView(fallback,android.widget.FrameLayout.LayoutParams(-1,-1))
        panel.addView(frame,LinearLayout.LayoutParams(-1,dp(220)))
        label(panel,"© OpenStreetMap contributors · Protomaps",12f)
    }

    private fun fleet() {
        selector(area)
        val path = shipPath()
        if (path == null) {
            label(card(area,"No shipment selected"),"Choose a shipment to see its route and tracker positions.")
            return
        }
        val item = data(path) ?: return
        val pane = card(area,item.optString("name"))
        val selected = item.optString("device_id")
        val device = if (selected.isBlank()) null else data("/v1/devices/$selected")
        val location = device?.let { snapshot(it, data("/v1/devices/$selected/location")).put("history",data("/v1/devices/$selected/events?limit=30")) }
        val checkpoints = records(item,"checkpoints").ifEmpty { records(item,"route") }
            .mapNotNull { stop ->
                runCatching {
                    stop to LocalFieldPlan.Stop(stop.getDouble("latitude"),stop.getDouble("longitude"))
                }.getOrNull()
            }
        fun showCheckpoint(index: Int) {
            val (checkpoint, position) = checkpoints[index]
            val name = checkpoint.optString("name","Checkpoint ${index + 1}")
            form(name,"Done") { fields ->
                label(fields,"Planned checkpoint ${index + 1} of ${checkpoints.size}")
                label(fields,"${position.latitude}, ${position.longitude}")
                val visit = checkpoint.opt("visited_at") as? String
                label(fields,visit?.let { "Recorded telemetry visit · $it" } ?: "No recorded telemetry visit")
                ({})
            }
        }
        val points = checkpoints.map { it.second }
        val routeStops = records(item,"route").mapNotNull { stop ->
            runCatching { LocalFieldPlan.Stop(stop.getDouble("latitude"),stop.getDouble("longitude")) }.getOrNull()
        }
        val selectedRevision = data("$path/road-routes/active")?.optJSONObject("revision")
        val road = revisionRoad(selectedRevision,routeStops.ifEmpty { points })
        val fix = location?.let(PhysicalPositions::current)
        val cell = location?.let(PhysicalPositions::cell)
        val fallback = if (offlineRoads.isEmpty()) "Schematic · road tiles unavailable" else "Offline basemap"
        val basemap = badge(pane,fallback)
        val dark = activity.resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK ==
            android.content.res.Configuration.UI_MODE_NIGHT_YES
        val map = ObservationPlot(activity,fix,emptyList(),points,road,offlineRoads,viewport,
            color(Design.color.tc_ds1_warning),color(Design.color.tc_ds1_accent),
            color(Design.color.tc_ds1_text_secondary),cell,
            chart = ObservationPlot.ChartStyle(color(Design.color.tc_ds1_surface_raised),
                color(Design.color.tc_ds1_outline_subtle),color(Design.color.tc_ds1_info),
                color(Design.color.tc_ds1_surface),color(Design.color.tc_ds1_text)),
            onCheckpoint = ::showCheckpoint)
        val mapFrame = android.widget.FrameLayout(activity)
        val fleetId = item.getString("id")
        val history = location?.let(PhysicalPositions::history).orEmpty()
        val fixes = (history + listOfNotNull(fix)).distinct()
        val vector = if (offline) null else FleetVectorMap(activity,dark,road?.legs.orEmpty(),points,fixes,cell,
            vectorCameras[fleetId],{ vectorCameras[fleetId] = it },{ kind,index ->
                if (kind == "checkpoint") showCheckpoint(index)
                else form(device?.optString("label") ?: "Tracker observation","Done") { fields ->
                    if (kind == "gnss" || kind == "historical") fixes.getOrNull(index)?.let {
                        label(fields,"AOVX ${if (kind == "historical") "historical GNSS" else "GNSS"} · ${it.latitude}, ${it.longitude}")
                        label(fields,"Measured ${it.measured} · received ${it.received}",13f)
                    }
                    if (kind == "radio" && cell != null) {
                        label(fields,"Approximate AOVX Cell/LBS · ${cell.latitude}, ${cell.longitude}")
                        label(fields,"Uncertainty ±${cell.accuracy.toInt()} m · ${cell.age(Instant.now()).name.lowercase()}",13f)
                    }
                    if (selected.isNotBlank()) action(fields,"Open tracker") {
                        dialog?.dismiss()
                        openDevice(selected)
                    }
                    ({})
                }
            },{ ready ->
                if (ready) {
                    map.visibility = android.view.View.GONE
                    basemap.text = "© OpenStreetMap contributors · Protomaps"
                }
            },latestFix = fix)
        vector?.let { mapFrame.addView(it,android.widget.FrameLayout.LayoutParams(-1,-1)) }
        mapFrame.addView(map,android.widget.FrameLayout.LayoutParams(-1,-1))
        pane.addView(mapFrame,LinearLayout.LayoutParams(-1,dp(310)).apply { topMargin = dp(8) })
        val controls = LinearLayout(activity)
        pane.addView(controls)
        for ((name,zoom) in listOf("Zoom in" to 1.4f,"Zoom out" to 0.7f,"Fit all" to 0f,"Fit route" to -1f)) {
            val control = Button(activity).apply {
                text = when (name) { "Zoom in" -> "+"; "Zoom out" -> "−"; else -> name }
                contentDescription = name
                isAllCaps = false
                minWidth = 0
                setPadding(0,0,0,0)
                minHeight = dp(48)
                background = WorkspaceChrome.ripple(activity,color(Design.color.tc_ds1_surface_raised),dp(9).toFloat())
                isEnabled = zoom != -1f || road != null
                setOnClickListener {
                    if (vector?.controls(zoom) != true) {
                        if (zoom <= 0f) map.fit(zoom == -1f) else map.zoom(zoom)
                    }
                }
            }
            controls.addView(control,LinearLayout.LayoutParams(0,-2,1f).apply {
                topMargin = dp(4)
                marginEnd = dp(3)
            })
        }
        if (offlineRoads.isNotEmpty()) label(pane,"Offline road linework · OpenStreetMap contributors",13f)
        badge(pane,if (road == null) "Active road unavailable" else "Calculated road route · solid")
        if (road != null) label(pane,"Valhalla · ${road.meters / 1000.0} km · ${(road.seconds + 59) / 60} min",13f)
        badge(pane,"Planned checkpoints · numbered",Design.color.tc_ds1_warning)
        badge(pane,if (fix == null) "GNSS unavailable" else "GNSS · ${fix.measured}",Design.color.tc_ds1_info)
        val cellLabel = cell?.let { "Approximate Cell/LBS · ±${it.accuracy.toInt()} m · ${it.age(Instant.now()).name.lowercase()}" }
        label(pane,cellLabel ?: "Cell/LBS unavailable",13f)
        if (cell != null) {
            label(pane,"AOVX radio estimate · measured ${cell.measured ?: "unknown"}",13f)
            label(pane,"Received ${cell.received} · resolved ${cell.resolved}",13f)
        }
        if (fix != null) {
            val now = Instant.now()
            val age = when {
                fix.measured > now -> "Freshness unknown"
                fix.measured < now.minusSeconds(300) -> "Stale measurement"
                else -> "Recent measurement"
            }
            label(pane,"${device?.optString("label") ?: "AOVX tracker"} · ${fix.latitude}, ${fix.longitude} · $age",13f)
            label(pane,"AOVX GNSS · received ${fix.received}",13f)
        }
        if (history.isNotEmpty()) label(pane,"Historical GNSS · separate points",13f)
        val checkpointNames = checkpoints.map { it.first.optString("name") }
        action(pane,"Checkpoints · ${checkpointNames.size}",checkpointNames.isNotEmpty()) {
            choose("Planned checkpoints",checkpointNames.mapIndexed { index,name -> "${index + 1} · $name" }, ::showCheckpoint)
        }
        action(pane,"Open shipment") { shipment(item.getString("id")) }
    }

    private fun devices() {
        val tools = card(area,"Company trackers")
        action(tools,"Register device",canWrite(),primary = true) { workflows.manageDevice("Register device","/v1/account/device",null) }
        val session = data("/v1/session")
        val extra = buildList {
            if (session?.optBoolean("device_activation") == true) add("Activate tracker")
            if (session?.optBoolean("can_enroll_aovx") == true) add("Enroll physical tracker")
        }
        if (extra.isNotEmpty()) action(tools,"Tracker setup",canWrite()) {
            choose("Tracker setup",extra) {
                if (extra[it] == "Activate tracker") workflows.activateDevice() else workflows.enrollDevice()
            }
        }
        val rows = records(data(deviceList()),"devices")
        if (rows.isEmpty()) label(area,if (busy) "Loading trackers…" else "No trackers on this page.")
        for (device in rows) {
            val id = device.getString("id")
            val kind = device.optString("identity_kind",device.optString("mode"))
            val source = when (kind) { "physical" -> "Physical tracker"; "synthetic" -> "Synthetic"; else -> kind.replace('_',' ') }
            val diagnostic = data("/v1/devices/$id/diagnostics")
            val recent = diagnostic?.optString("packet_recency")?.replace('_',' ')
            item(area,device.optString("label"),listOfNotNull(source,
                if (device.optBoolean("enabled")) "Enabled" else "Disabled",recent).joinToString(" · ")) { openDevice(id) }
        }
        pageButtons(data(deviceList()),deviceCursor) { deviceCursor = it; refresh() }
    }

    private fun activity() {
        selector(area)
        val path = shipPath() ?: return
        val ship = data(path) ?: return
        val pane = card(area,ship.optString("name"))
        action(pane, "Open shipment") { shipment(ship.getString("id")) }
        action(pane, "Evidence and proofs") { open("Evidence") }
        action(pane,"Filter · $activityFilter") {
            val choices = listOf("All","Cargo events","Operational evidence")
            choose("Activity source",choices) { activityFilter = choices[it]; render() }
        }
        val events = data("$path/events?limit=100&after=$eventAfter")
        val rows = records(events,"events")
        for (event in rows.asReversed()
            .filter { activityFilter != "Operational evidence" }) {
            val category = event.optString("event_type")
            val row = card(area,category.replace('_',' ').replaceFirstChar(Char::uppercase))
            badge(row,if (category.contains("violation") || category.contains("alert")) "Attention" else "Cargo event",
                if (category.contains("violation") || category.contains("alert")) Design.color.tc_ds1_warning else Design.color.tc_ds1_info)
            label(row,"${ship.optString("name")} · ${event.optString("event_time")}",13f)
            label(row,event.optString("source_trust"),13f)
        }
        if (rows.size == 100) action(area,"Next events") { eventAfter = events!!.getInt("next_after"); refresh() }
        if (eventAfter > 0) action(area,"First events") { eventAfter = 0; refresh() }
        val timeline = data("$path/evidence-timeline")
        if (rows.isEmpty() && records(timeline,"items").isEmpty())
            label(pane,if (busy) "Loading events…" else "No events for this shipment.")
        for (event in records(timeline,"items").filter { activityFilter != "Cargo events" &&
                (activityFilter != "Operational evidence" || it.optString("source") != "cargo") }) {
            val row = card(area,event.optString("category","Evidence").replace('_',' '))
            badge(row,event.optString("source","Evidence").replaceFirstChar(Char::uppercase),Design.color.tc_ds1_info)
            label(row,"${ship.optString("name")} · ${event.optString("occurred_at")}",13f)
            label(row,event.optString("provenance").replace('_',' '),13f)
        }
    }

    private fun evidence() {
        selector(area)
        val path = shipPath() ?: return
        workflows.evidence(area,path)
    }

    internal fun openExplorer(url: String) {
        try {
            activity.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW,android.net.Uri.parse(url)))
        } catch (_: android.content.ActivityNotFoundException) {
            android.widget.Toast.makeText(activity,"No browser available",android.widget.Toast.LENGTH_SHORT).show()
        }
    }

    internal fun copyTransactionId(id: String) {
        val clipboard = activity.getSystemService(android.content.ClipboardManager::class.java)
        clipboard.setPrimaryClip(android.content.ClipData.newPlainText("Minima TxPoW ID",id))
    }

    internal fun exportEvidence(bundle: JSONObject) = activity.share(bundle)

    internal fun trackerPicker(done: (List<JSONObject>) -> Unit) =
        fetch("/v1/devices?limit=100") { done(records(it,"devices")) }

    internal fun snapshot(device: JSONObject, location: JSONObject?): JSONObject =
        JSONObject(device.toString()).put("location",location)
            .put("last_cell_position",location?.optJSONObject("last_cell_position"))
}
