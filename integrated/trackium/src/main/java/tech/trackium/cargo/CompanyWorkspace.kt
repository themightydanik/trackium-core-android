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
import android.widget.HorizontalScrollView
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
    private val primary = listOf("Home", "Fleet", "Shipments", "Devices", "Activity")
    private val pages = primary + listOf("Company", "Settings", "Minima", "Evidence", "Shipment", "Device")
    private var page = "Home"
    private var parent = "Home"
    internal var shipmentId: String? = null
    internal var deviceId: String? = null
    private var active = false
    private var busy = false
    private var generation = 0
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
        parent = state?.getString("company.parent")?.takeIf(pages::contains) ?: "Home"
        shipmentId = state?.getString("company.shipment")
        deviceId = state?.getString("company.device")
        search = state?.getString("company.search").orEmpty()
        status = state?.getString("company.status") ?: "All"
        viewportId = shipmentId
        viewport = ObservationPlot.Viewport(
            state?.getFloat("company.zoom", 1f) ?: 1f,
            state?.getFloat("company.x") ?: 0f,
            state?.getFloat("company.y") ?: 0f,
            state?.getBoolean("company.fit") ?: false
        )
    }

    fun save(out: Bundle) {
        out.putString("company.page", page)
        out.putString("company.parent", parent)
        out.putString("company.shipment", shipmentId)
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
        active = false
        main.removeCallbacks(tick)
        dialog?.dismiss()
    }

    fun back(): Boolean {
        if (page == "Home") return false
        open(if (page in listOf("Shipment", "Device", "Evidence")) parent else "Home")
        return true
    }

    fun open(destination: String, previous: String = page) {
        if (destination == page) return
        parent = previous
        page = destination
        generation++
        error = ""
        retry = null
        refresh()
    }

    fun shipment(id: String, destination: String = "Shipment") {
        rememberShipment(id)
        if (page == destination) refresh() else open(destination)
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
        deviceId = CompanyProtocol.id(id)
        open("Device")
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
        if (!active || !api.connected() || busy || page in listOf("Minima", "Settings")) {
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
                page = "Home"
                refresh()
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
    internal fun action(parent: LinearLayout, caption: String, enabled: Boolean = true, go: () -> Unit) =
        Button(activity).apply {
            text = caption
            isAllCaps = false
            minHeight = dp(48)
            setTextColor(activity.getColorStateList(Design.color.tc_ds1_primary_content))
            backgroundTintList = activity.getColorStateList(Design.color.tc_ds1_primary_container)
            isEnabled = enabled
            setOnClickListener { go() }
            parent.addView(this, LinearLayout.LayoutParams(-1,-2).apply { topMargin = dp(4) })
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
    internal fun input(parent: LinearLayout, title: String, value: String = "", multi: Boolean = false) =
        EditText(activity).apply {
            hint = title
            contentDescription = title
            setText(value)
            if (!multi) setSingleLine(true)
            minHeight = dp(48)
            parent.addView(this, LinearLayout.LayoutParams(-1,-2))
        }

    internal fun form(title: String, submit: String, fields: (LinearLayout) -> (() -> Unit)) {
        val panel = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20),dp(8),dp(20),dp(8))
        }
        val submitForm = fields(panel)
        val container = ScrollView(activity).apply { addView(panel) }
        dialog = AlertDialog.Builder(activity).setTitle(title).setView(container)
            .setNegativeButton("Cancel",null).setPositiveButton(submit, null).create()
        val sheet = requireNotNull(dialog)
        sheet.setOnShowListener {
            sheet.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                try { submitForm(); sheet.dismiss() }
                catch (e: Exception) {
                    label(panel,e.message ?: "Check the values and try again.")
                }
            }
        }
        sheet.show()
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
            setPadding(dp(16),dp(12),dp(16),dp(8))
            setOnApplyWindowInsetsListener { view, insets ->
                view.setPadding(dp(16)+insets.systemWindowInsetLeft, dp(12)+insets.systemWindowInsetTop,
                    dp(16)+insets.systemWindowInsetRight, dp(8)+insets.systemWindowInsetBottom)
                insets
            }
        }
        activity.setContentView(root)
        root.requestApplyInsets()
        label(root,"Trackium Core",23f,true)
        val tabs = LinearLayout(activity)
        root.addView(HorizontalScrollView(activity).apply {
            isHorizontalScrollBarEnabled = false
            addView(tabs)
        })
        for (destination in primary) tabs.addView(Button(activity).apply {
            text = destination
            isAllCaps = false
            minHeight = dp(48)
            isSelected = page == destination
            isEnabled = page != destination
            setOnClickListener { open(destination) }
        })
        if (busy) root.addView(ProgressBar(activity,null,android.R.attr.progressBarStyleHorizontal).apply {
            isIndeterminate = true
            contentDescription = "Loading company workspace"
        }, LinearLayout.LayoutParams(-1,dp(4)))
        area = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        val contentScroll = ScrollView(activity).apply { isSaveEnabled = false; addView(area) }
        root.addView(contentScroll, LinearLayout.LayoutParams(-1,0,1f))
        scroll = contentScroll
        rendered = "$page/${shipmentId.orEmpty()}/${deviceId.orEmpty()}"
        val y = positions[rendered] ?: 0
        contentScroll.post { contentScroll.scrollTo(0,y) }
        CoreShellNavigation.create(activity)?.let { root.addView(it) }

        label(area,page,26f,true)
        if (api.connected()) {
            val source = when {
                api.validUntil() <= System.currentTimeMillis() -> "Access needs renewal"
                offline -> "Offline · last loaded data"
                lastSuccess == 0L -> "Checking connection"
                else -> "Gateway · updated " + java.text.DateFormat.getTimeInstance().format(java.util.Date(lastSuccess))
            }
            label(area,"${api.name()} · $source",14f)
        }
        if (error.isNotBlank()) {
            label(area,error,15f).accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE

        }
        if (retry != null && canWrite()) action(area,"Retry last request") { retry?.invoke() }
        if (api.connected() && page !in listOf("Settings","Minima","Company")) {
            action(area,"Refresh",!busy) { refresh() }
        }

        if (page !in listOf("Home","Company","Minima","Settings") && !api.connected()) {
            label(area,"Connect a company to open this workspace.")
            action(area,"Connect company") { open("Company") }
            return
        }
        when (page) {
            "Home" -> home()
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
        if (api.connected()) {
            val rows = records(data(shipList()),"shipments")
            val overview = card(area,api.name())
            label(overview,"${rows.count { it.optString("status") == "active" }} active · " +
                "${rows.count { it.optBoolean("temperature_violation") || it.optBoolean("route_violation") }} flagged in this shipment page")
            for (row in rows.filter { it.optBoolean("temperature_violation") || it.optBoolean("route_violation") }.take(3))
                action(overview,row.optString("name")) { shipment(row.getString("id")) }
            for (item in rows.sortedByDescending { it.optString("updated_at") }.take(3)) {
                val path = "/v1/shipments/" + CompanyProtocol.id(item.getString("id"))
                val openConditions = records(data("$path/completion"),"unmet_conditions")
                if (openConditions.isNotEmpty()) label(overview,"${item.optString("name")} · ${openConditions.size} outstanding completion checks")
                records(data(recentEvents(item)),"events").lastOrNull()?.let {
                    label(overview,"${item.optString("name")} · ${it.optString("event_type").replace('_',' ')} · ${it.optString("event_time")}")
                }
            }
            action(overview,"Create shipment",canWrite()) { workflows.shipmentForm(null,null) }
            action(overview,"Open Fleet") { open("Fleet") }
            action(overview,"Find shipment") { open("Shipments") }
        } else {
            val overview = card(area,"Standalone Core")
            label(overview,controller.coreState)
            action(overview,"Connect company") { open("Company") }
        }
        val shortcuts = card(area,"Core tools")
        action(shortcuts,"Company connection") { open("Company") }
        action(shortcuts,"Minima and Wallet") { open("Minima") }
        action(shortcuts,"Settings") { open("Settings") }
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
                            run({ api.disconnect() }) { offline = false; retry = null; page = "Home" }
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
        action(tools,"Create shipment",canWrite()) { workflows.shipmentForm(null,null) }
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
            val row = card(area,item.optString("name"))
            label(row,item.optString("status").replaceFirstChar(Char::uppercase))
            action(row,"Open shipment") { shipment(item.getString("id")) }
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

    private fun fleet() {
        selector(area)
        val path = shipPath() ?: return
        val item = data(path) ?: return
        val pane = card(area,item.optString("name"))
        val selected = item.optString("device_id")
        val device = if (selected.isBlank()) null else data("/v1/devices/$selected")
        val location = device?.let { snapshot(it, data("/v1/devices/$selected/location")) }
        val points = records(item,"route").mapNotNull { stop ->
            runCatching { LocalFieldPlan.Stop(stop.getDouble("latitude"),stop.getDouble("longitude")) }.getOrNull()
        }
        val selectedRevision = data("$path/road-routes/active")?.optJSONObject("revision")
        val calculation = selectedRevision?.optJSONObject("calculation")
        val roadPoints = records(selectedRevision,"stops").map {
            LocalFieldPlan.Stop(it.getDouble("latitude"),it.getDouble("longitude"))
        }.ifEmpty { points }
        val road = calculation?.let { runCatching { FieldRoads.fromGateway(it,roadPoints) }.getOrNull() }
        val fix = location?.let(PhysicalPositions::current)
        val cell = location?.let(PhysicalPositions::cell)
        val map = ObservationPlot(activity,fix,emptyList(),points,road,offlineRoads,viewport,
            color(Design.color.tc_ds1_warning),color(Design.color.tc_ds1_accent),
            color(Design.color.tc_ds1_text_secondary),cell)
        pane.addView(map,LinearLayout.LayoutParams(-1,dp(300)))
        label(pane,"Planned checkpoints · " + (if (road == null) "No active road geometry" else "Calculated road route"))
        label(pane,"GNSS: ${fix?.measured ?: "unavailable"} · Cell/LBS: " +
            (cell?.let { "approximate ±${it.accuracy.toInt()} m, ${it.age(Instant.now()).name.lowercase()}" } ?: "unavailable"))
        val controls = LinearLayout(activity)
        pane.addView(controls)
        for ((name,zoom) in listOf("Zoom in" to 1.4f,"Zoom out" to 0.7f,"Fit shipment" to 0f)) {
            val control = Button(activity).apply {
                text = name
                isAllCaps = false
                minHeight = dp(48)
                setOnClickListener { if (zoom == 0f) map.fit(true) else map.zoom(zoom) }
            }
            controls.addView(control,LinearLayout.LayoutParams(0,-2,1f))
        }
        if (offlineRoads.isNotEmpty()) label(pane,"Offline road linework · OpenStreetMap contributors",13f)
        for (point in records(item,"checkpoints")) label(pane,point.optString("name"))
        action(pane,"Open shipment") { shipment(item.getString("id")) }
    }

    private fun devices() {
        val tools = card(area,"Company trackers")
        action(tools,"Register device",canWrite()) { workflows.manageDevice("Register device","/v1/account/device",null) }
        action(tools,"Activate tracker",canWrite() && data("/v1/session")?.optBoolean("device_activation") == true) {
            workflows.activateDevice()
        }
        action(tools,"Enroll physical tracker",canWrite() && data("/v1/session")?.optBoolean("can_enroll_aovx") == true) {
            workflows.enrollDevice()
        }
        val rows = records(data(deviceList()),"devices")
        if (rows.isEmpty()) label(area,"No devices on this page.")
        for (device in rows) {
            val row = card(area,device.optString("label"))
            label(row,"${device.optString("mode")} · ${if (device.optBoolean("enabled")) "Enabled" else "Disabled"}")
            action(row,"View device") { openDevice(device.getString("id")) }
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
            val row = card(area,event.optString("event_type").replace('_',' '))
            label(row,"${event.optString("event_time")} · ${event.optString("source_trust")}")
        }
        if (rows.size == 100) action(area,"Next events") { eventAfter = events!!.getInt("next_after"); refresh() }
        if (eventAfter > 0) action(area,"First events") { eventAfter = 0; refresh() }
        val timeline = data("$path/evidence-timeline")
        for (event in records(timeline,"items").filter { activityFilter != "Cargo events" &&
                (activityFilter != "Operational evidence" || it.optString("source") != "cargo") }) {
            val row = card(area,event.optString("category","Evidence").replace('_',' '))
            label(row,"${event.optString("occurred_at")} · ${event.optString("provenance")}")
        }
    }

    private fun evidence() {
        selector(area)
        val path = shipPath() ?: return
        workflows.evidence(area,path)
    }

    internal fun exportEvidence(bundle: JSONObject) = activity.share(bundle)

    internal fun trackerPicker(done: (List<JSONObject>) -> Unit) =
        fetch("/v1/devices?limit=100") { done(records(it,"devices")) }

    internal fun snapshot(device: JSONObject, location: JSONObject?): JSONObject =
        JSONObject(device.toString()).put("location",location)
            .put("last_cell_position",location?.optJSONObject("last_cell_position"))
}
