package tech.trackium.cargo

import android.widget.LinearLayout
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

/** Native forms submit the Gateway's existing operation contracts. */
internal class CompanyWorkflows(private val ui: CompanyWorkspace) {
    private fun requestId() = UUID.randomUUID().toString()
    private fun confirm(title: String, message: String, action: () -> Unit) =
        ui.form(title,"Confirm") { parent ->
            ui.label(parent,message)
            action
        }

    fun shipment(parent: LinearLayout, path: String) = with(ui) {
        val item = data(path) ?: return
        val status = item.optString("status")
        val points = records(item,"checkpoints")
        val section = section()
        segments(parent,listOf("Overview","Route","Operations"),section,::selectSection)
        when (section) {
            "Route" -> {
                routes(parent,path,item)
                checkpoints(parent,points)
                return
            }
            "Operations" -> {
                operations(parent,path,points,item.getString("event_sequence"))
                completion(parent,path)
                assignments(parent,path)
                return
            }
        }
        val summary = card(parent,item.optString("name"))
        badge(summary,status.replaceFirstChar(Char::uppercase))
        label(summary,"Observation source · ${item.optString("source_trust")}",13f)
        val visited = points.count { it.opt("visited_at") is String }
        label(summary,"$visited of ${points.size} checkpoints have telemetry visits.",14f)
        item(summary,"Show on Fleet","Active route and tracker observations") { shipment(item.getString("id"),"Fleet") }
        val history = card(parent,"Shipment records")
        item(history,"Activity","Cargo events and operational history") { open("Activity") }
        item(history,"Evidence and proofs","Publication and verification") { open("Evidence") }
        val actions = card(parent,"Shipment actions")
        if (status == "draft") action(actions,"Edit draft",canWrite(),primary = true) { shipmentForm(path,item) }
        if (status in listOf("active","delivered") && data("$path/operations?limit=50") != null)
            action(actions,"Open operations",primary = true) { selectSection("Operations") }
        val allowed = when (status) {
            "draft" -> listOf("active","cancelled")
            "active" -> if (data("$path/completion") == null) listOf("delivered","cancelled") else listOf("cancelled")
            "delivered" -> if (data("$path/completion") == null) listOf("completed") else emptyList()
            else -> emptyList()
        }
        for (next in allowed) action(actions,"Mark ${next.replace("active","as active")}",canWrite()) {
            confirm("Change shipment status?","Change to $next and record the transition.") {
                mutate("$path/transitions","POST",JSONObject().put("status",next))
            }
        }
        val archived = item.opt("archived_at") is String
        val workspaceActions = buildList {
            if (status in listOf("cancelled","completed")) add(if (archived) "restore" else "archive")
            if (item.optBoolean("can_delete")) add("delete")
        }
        for (operation in workspaceActions) action(actions,operation.replaceFirstChar(Char::uppercase),canWrite()) {
            confirm("${operation.replaceFirstChar(Char::uppercase)} shipment?","Gateway will record this change.") {
                val body = JSONObject().put("request_id",requestId())
                    .put("expected_version",item.getInt("workspace_version"))
                    .put("expected_sequence",item.getString("event_sequence"))
                mutate("$path/workspace/$operation","POST",body,true) {
                    if (operation == "delete") open("Shipments") else shipment(item.getString("id"))
                }
            }
        }
    }

    private fun checkpoints(parent: LinearLayout, points: List<JSONObject>) = with(ui) {
        val panel = card(parent,"Checkpoint progress")
        if (points.isEmpty()) label(panel,"No planned checkpoints.")
        for ((index,point) in points.withIndex()) {
            val visit = point.opt("visited_at") as? String
            item(panel,"${index + 1} · ${point.optString("name")}",
                visit?.let { "Telemetry visit · $it" } ?: "Awaiting telemetry visit")
        }
    }

    fun shipmentForm(path: String?, item: JSONObject?) = ui.trackerPicker { devices ->
        if (devices.isEmpty()) {
            confirm("Tracker required","Register a company device before creating a shipment.") { ui.open("Devices") }
            return@trackerPicker
        }
        val device = devices.indexOfFirst { it.optString("id") == item?.optString("device_id") }.coerceAtLeast(0)
        ui.choose("Select shipment tracker",devices.map { it.optString("label") + " · " + it.optString("mode") }) { selected ->
            shipmentFields(path,item,devices[selected.takeIf { it >= 0 } ?: device].getString("id"))
        }
    }

    private fun shipmentFields(path: String?, item: JSONObject?, device: String) = with(ui) {
        val existing = records(item,"route")
        form(if (path == null) "Create shipment" else "Edit draft","Save shipment") { content ->
            val name = input(content,"Shipment name",item?.optString("name").orEmpty())
            label(content,"Add checkpoints in travel order.")
            val checkpoints = LinearLayout(content.context).apply { orientation = LinearLayout.VERTICAL }
            content.addView(checkpoints)
            data class CheckpointFields(
                val panel: LinearLayout, val heading: android.widget.TextView,
                val name: android.widget.EditText, val latitude: android.widget.EditText,
                val longitude: android.widget.EditText, val radius: android.widget.EditText,
            )
            val rows = mutableListOf<CheckpointFields>()
            fun reorder() {
                checkpoints.removeAllViews()
                rows.forEachIndexed { index, fields ->
                    fields.heading.text = "Checkpoint ${index + 1}"
                    checkpoints.addView(fields.panel)
                }
            }
            fun add(initial: JSONObject?) {
                if (rows.size == 32) return
                val section = LinearLayout(content.context).apply { orientation = LinearLayout.VERTICAL }
                val heading = label(section,"",16f,true)
                val fields = CheckpointFields(section,heading,input(section,"Name",initial?.optString("name").orEmpty()),
                    input(section,"Latitude",initial?.optString("latitude").orEmpty()),
                    input(section,"Longitude",initial?.optString("longitude").orEmpty()),
                    input(section,"Arrival radius (m)",initial?.optString("radius_m","200") ?: "200"))
                for (field in listOf(fields.latitude,fields.longitude,fields.radius)) {
                    field.inputType = android.text.InputType.TYPE_CLASS_NUMBER or
                        android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL or android.text.InputType.TYPE_NUMBER_FLAG_SIGNED
                }
                action(section,"Move earlier") {
                    val index = rows.indexOf(fields)
                    if (index > 0) {
                        java.util.Collections.swap(rows,index,index - 1)
                        reorder()
                    }
                }
                action(section,"Remove checkpoint") {
                    if (rows.size > 2) {
                        rows.remove(fields)
                        reorder()
                    }
                }
                rows.add(fields)
                reorder()
            }
            if (existing.size >= 2) existing.forEach(::add) else repeat(2) { add(null) }
            action(content,"Add checkpoint") { add(null) }
            val conditions = item?.optJSONObject("conditions")
            val minimum = input(content,"Minimum temperature °C",conditions?.optString("temperature_min_c") ?: "0")
            val maximum = input(content,"Maximum temperature °C",conditions?.optString("temperature_max_c") ?: "8")
            val tolerance = input(content,"Temperature tolerance °C",conditions?.optString("tolerance_c") ?: "0")
            val deviation = input(content,"Maximum route deviation (m)",conditions?.optString("max_deviation_m") ?: "1000")
            ({
                val stops = rows.mapIndexed { index, fields ->
                    val checkpoint = fields.name.text.toString().trim()
                    val lat = number(fields.latitude.text.toString())
                    val lon = number(fields.longitude.text.toString())
                    val radius = number(fields.radius.text.toString())
                    require(checkpoint.isNotEmpty() && lat in -90.0..90.0 && lon in -180.0..180.0 && radius > 0) {
                        "Check the name, coordinates and radius for checkpoint ${index + 1}."
                    }
                    JSONObject().put("name",checkpoint).put("latitude",lat).put("longitude",lon).put("radius_m",radius)
                }
                require(stops.size in 2..32 && name.text.isNotBlank()) { "Enter a shipment name and at least two checkpoints." }
                val limits = JSONObject().put("temperature_min_c",number(minimum.text.toString()))
                    .put("temperature_max_c",number(maximum.text.toString())).put("tolerance_c",number(tolerance.text.toString()))
                    .put("max_deviation_m",number(deviation.text.toString()))
                val body = JSONObject().put("name",name.text.toString().trim()).put("device_id",device)
                    .put("route",JSONArray(stops)).put("conditions",limits)
                if (path == null) body.put("request_id",requestId())
                else body.put("expected_sequence",requireNotNull(item).getString("event_sequence"))
                mutate(path ?: "/v1/shipments",if (path == null) "POST" else "PATCH",body,path == null) { result ->
                    shipment(result.getString("id"))
                }
            })
        }
    }

    private fun number(value: String) = value.trim().toDoubleOrNull()?.takeIf(Double::isFinite)
        ?: throw IllegalArgumentException("Enter a valid numeric value.")

    private fun routes(parent: LinearLayout, path: String, shipment: JSONObject) = with(ui) {
        val current = data("$path/road-routes")
        if (current == null) {
            label(card(parent,"Road routes"),"Route revisions are unavailable for this shipment.")
            return
        }
        val cards = card(parent,"Road routes")
        val generation = current.optInt("generation")
        val points = records(shipment,"route").map {
            JSONObject().put("latitude",it.getDouble("latitude")).put("longitude",it.getDouble("longitude"))
        }
        action(cards,"Calculate and propose road route",canWrite() && points.size >= 2,primary = true) {
            fun profile(stops: List<JSONObject>) = choose("Routing profile", listOf("Car","Truck")) { selected ->
                val calculation = CompanyProtocol.calculation(stops,if (selected == 0) "auto" else "truck")
                fun propose() = mutate("$path/road-routes","POST",JSONObject()
                    .put("expected_generation",generation).put("request_id",requestId()).put("calculation",calculation),true)
                if (selected == 0) propose() else form("Truck dimensions","Calculate and propose") { panel ->
                    val height = input(panel,"Height (m)")
                    val width = input(panel,"Width (m)")
                    val length = input(panel,"Length (m)")
                    val weight = input(panel,"Weight (t)")
                    val axle = input(panel,"Maximum axle load (t)")
                    ({
                        calculation.put("truck", JSONObject().put("height_m",number(height.text.toString()))
                            .put("width_m",number(width.text.toString())).put("length_m",number(length.text.toString()))
                            .put("weight_t",number(weight.text.toString())).put("axle_load_t",number(axle.text.toString())))
                        propose()
                    })
                }
            }
            if (points.size <= 10) profile(points)
            else form("Select intermediate stops","Continue") { panel ->
                label(panel,"The first and last checkpoint stay on the route. Enter up to eight intermediate checkpoint numbers in order.")
                val selection = input(panel,"Intermediate checkpoint numbers (comma separated)")
                ({
                    val index = selection.text.toString().split(',').filter(String::isNotBlank).map {
                        it.trim().toIntOrNull()?.minus(1) ?: error("Enter valid checkpoint numbers.")
                    }
                    require(index.size <= 8 && index.all { it in 1 until points.lastIndex } &&
                        index.zipWithNext().all { (a,b) -> a < b }) { "Use up to eight different intermediate checkpoints in order." }
                    profile(listOf(points.first()) + index.map(points::get) + points.last())
                })
            }
        }
        for (revision in records(current,"revisions")) {
            val state = revision.optString("state")
            val revisionPath = "$path/road-routes/" + CompanyProtocol.id(revision.getString("id"))
            item(cards,"Revision ${revision.optInt("version")} · $state",
                "${revision.optInt("distance_m")} m · ${revision.optInt("estimated_duration_s") / 60} min") {
                fetch(revisionPath) { result ->
                    val details = result.optJSONObject("revision") ?: result
                    form("Revision ${details.optInt("version")}","Done") { panel ->
                        label(panel,"${details.optString("state")} · ${details.optString("calculated_at")}")
                        previewRoadRevision(panel,details,shipment)
                        for (event in records(details,"audit")) label(panel,"${event.optString("state")} · ${event.optString("occurred_at")}")
                        ({})
                    }
                }
            }
            val next = when (state) { "proposed" -> "approve"; "approved" -> "activate"; else -> null }
            if (next != null) action(cards,next.replaceFirstChar(Char::uppercase),canWrite()) {
                confirm("${next.replaceFirstChar(Char::uppercase)} road revision?","This change is recorded in route history.") {
                    mutate("$revisionPath/$next","POST",JSONObject().put("expected_generation",generation))
                }
            }
        }
    }

    private fun operations(parent: LinearLayout, path: String, points: List<JSONObject>, sequence: String) = with(ui) {
        val state = data("$path/operations?limit=50")
        if (state == null) {
            label(card(parent,"Operational reports"),"Reports are unavailable for this shipment.")
            return
        }
        val next = card(parent,"Next action")
        val readiness = data("$path/completion")
        val conditions = records(readiness,"unmet_conditions")
        val reports = records(state,"events").asReversed()
        when {
            readiness?.optJSONObject("closure") != null -> label(next,"Shipment completion is recorded.")
            readiness?.optString("cargo_status") == "draft" -> label(next,"Review the route and start the shipment from Overview.")
            conditions.isNotEmpty() -> {
                badge(next,"${conditions.size} completion checks",tech.trackium.designsystem.R.color.tc_ds1_warning)
                label(next,conditions.first().optString("code").replace('_',' ').replaceFirstChar(Char::uppercase))
            }
            readiness != null -> label(next,"Review completion eligibility and the receipt before closing the shipment.")
            else -> label(next,"Record checkpoint activity or report an issue.")
        }
        label(next,"Manual reports remain separate from tracker observations.",13f)
        val version = state.optInt("version")
        val kinds = listOf("arrival","departure","handoff","issue")
        val reasons = listOf("checkpoint_activity","handoff","delay","damage","access","discrepancy","correction","other")
        action(next,"Record operational report",canWrite(),primary = true) {
            form("Operational report","Submit report") { fields ->
                val kind = choiceField(fields,"Report type",kinds.map { it.replaceFirstChar(Char::uppercase) })
                val checkpoint = choiceField(fields,"Checkpoint",listOf("Select a checkpoint") + points.map { it.optString("name") })
                val reason = choiceField(fields,"Reason",reasons.map { it.replace('_',' ').replaceFirstChar(Char::uppercase) })
                val note = input(fields,"Notes",multi = true)
                ({
                    val selectedKind = kinds[kind()]
                    val selectedReason = reasons[reason()]
                    require(selectedKind == "issue" || checkpoint() > 0) { "Choose a checkpoint for this report." }
                    require(selectedReason !in listOf("correction","other") || note.text.isNotBlank()) { "Enter a note for this reason." }
                    val body = command(selectedKind,version,selectedReason,note.text.toString())
                    if (checkpoint() > 0) body.put("checkpoint_id",points[checkpoint()-1].getString("id"))
                    mutate("$path/operations","POST",body,true)
                })
            }
        }
        val history = card(parent,"Operational reports")
        if (reports.isEmpty()) label(history,"No operational reports recorded.")
        fun title(event: JSONObject) = event.optString("kind").replace('_',' ').replaceFirstChar(Char::uppercase)
        fun receipt(event: JSONObject) = "${event.optString("outcome").replace('_',' ')} · ${event.optString("occurred_at")}"
        fun selectReport(event: JSONObject) {
            val kind = event.optString("kind")
            val actions = when {
                kind == "handoff" -> listOf("Review report","Confirm receipt")
                kind in kinds -> listOf("Review report")
                kind in listOf("review","confirm_receipt") && readiness?.optJSONObject("closure") == null -> listOf("Invalidate decision")
                else -> emptyList()
            }
            if (actions.isEmpty() || !canWrite()) {
                form(title(event),"Done") { fields ->
                    label(fields,receipt(event))
                    ({})
                }
                return
            }
            form(title(event),"Record decision") { fields ->
                label(fields,receipt(event))
                val review = if (kind == "issue") listOf("Accept","Reject","Resolve") else listOf("Accept","Reject")
                val choices = buildList {
                    if ("Review report" in actions) addAll(review)
                    addAll(actions.filter { it != "Review report" })
                }
                val decision = choiceField(fields,"Action",choices)
                if ("Confirm receipt" in choices) label(fields,"Receipt confirmation requires an independent account.",13f)
                val correction = if ("Invalidate decision" in choices) input(fields,"Correction note",multi = true) else null
                ({
                    val selected = choices[decision()]
                    val id = event.getString("id")
                    val body = when (selected) {
                        "Confirm receipt" -> command("confirm_receipt",version,"handoff")
                        "Invalidate decision" -> {
                            val note = correction?.text.toString()
                            require(note.isNotBlank()) { "Add a correction note." }
                            command("invalidate",version,"correction",note).put("expected_cargo_sequence",sequence)
                        }
                        else -> command("review",version,"checkpoint_activity").put("decision",selected.lowercase())
                    }.put("report_id",id)
                    mutate("$path/operations","POST",body,true)
                })
            }
        }
        for (event in reports.take(4)) item(history,title(event),receipt(event)) { selectReport(event) }
        if (reports.size > 4) action(history,"All reports · ${reports.size}") {
            choose("Operational reports",reports.map { "${title(it)} · ${receipt(it)}" }) { selectReport(reports[it]) }
        }
    }

    private fun assignments(parent: LinearLayout, path: String): Unit = with(ui) {
        val result = data("$path/assignments") ?: return
        val pane = card(parent,"Field assignments")
        for (assignment in records(result,"assignments")) {
            val role = assignment.optString("category").replaceFirstChar(Char::uppercase)
            label(pane,"$role · ${assignment.optString("task")} · ${assignment.optString("valid_from")}")
            if (assignment.isNull("revoked_at")) action(pane,"Revoke $role assignment",canWrite()) {
                confirm("Revoke field assignment?","The assigned person will lose access to this task.") {
                    mutate("$path/assignments/" + CompanyProtocol.id(assignment.getString("id")),"DELETE")
                }
            }
        }
        label(pane,"Use company administration to select people for new assignments.")
    }

    private fun command(kind: String, version: Int, reason: String, note: String = "") =
        JSONObject().put("request_id",requestId()).put("kind",kind).put("expected_version",version)
            .put("occurred_at",java.time.format.DateTimeFormatterBuilder().appendInstant(3).toFormatter()
                .format(Instant.now().truncatedTo(ChronoUnit.MILLIS))).put("reason",reason)
            .apply { if (note.isNotBlank()) put("note",note.trim()) }

    private fun completion(parent: LinearLayout, path: String): Unit = with(ui) {
        val status = data("$path/completion") ?: return@with
        val area = card(parent,"Completion")
        val closure = status.optJSONObject("closure")
        if (closure != null) {
            label(area,"${closure.optString("method")} · ${closure.optString("completed_at")}")
            label(area,closure.optString("reason"))
            label(area,"Telemetry corroboration · " + if (closure.optBoolean("telemetry_corroborated")) "reported" else "none")
            return@with
        }
        for (condition in records(status,"unmet_conditions")) label(area,condition.optString("code").replace('_',' '))
        if (status.optString("cargo_status") !in listOf("active","delivered")) return@with
        val exceptions = listOf("checkpoint_visits_unconfirmed","checkpoint_unconfirmed","handoff_unconfirmed","unresolved_incident")
        action(area,"Review completion",canWrite()) {
            form("Complete shipment","Record completion") { fields ->
                label(fields,"Gateway validates checkpoint and receipt requirements before closing the shipment.")
                val methods = listOf("manual","standard","exceptional")
                val method = choiceField(fields,"Completion method",methods.map { it.replaceFirstChar(Char::uppercase) })
                val category = choiceField(fields,"Exception category",listOf("None") + exceptions.map { it.replace('_',' ') })
                val reason = input(fields,"Completion reason",multi = true)
                ({
                    val selected = methods[method()]
                    require(selected == "standard" || reason.text.isNotBlank()) { "Enter a completion reason." }
                    require(selected != "exceptional" || category() > 0) { "Select an exception category." }
                    val body = JSONObject().put("request_id",requestId())
                        .put("expected_cargo_sequence",status.getString("cargo_sequence"))
                        .put("expected_operational_version",status.getInt("operational_version")).put("method",selected)
                    if (reason.text.isNotBlank()) body.put("reason",reason.text.toString())
                    if (selected == "exceptional") body.put("exception_category",exceptions[category()-1])
                    mutate("$path/completion","POST",body,true)
                })
            }
        }
    }

    fun device(parent: LinearLayout, path: String): Unit = with(ui) {
        val device = data(path) ?: return
        val id = CompanyProtocol.id(device.getString("id"))
        val info = card(parent,device.optString("label"))
        badge(info,if (device.optBoolean("enabled")) "Enabled" else "Disabled")
        val diagnostics = data("$path/diagnostics")
        label(info,listOfNotNull(device.optString("identity_kind",device.optString("mode")),
            diagnostics?.optString("packet_recency")?.replace('_',' ')).joinToString(" · "),14f)
        val enabled = device.optBoolean("enabled")
        val location = snapshot(device,data("$path/location")).put("history",data("$path/events?limit=30"))
        val observations = card(parent,"Position observations")
        val gnss = PhysicalPositions.current(location)
        label(observations,gnss?.let { "GNSS · ${it.latitude}, ${it.longitude}\nMeasured ${it.measured} · received ${it.received}" }
            ?: "No current GNSS fix.")
        for (fix in PhysicalPositions.history(location)) {
            label(observations,"GNSS history · ${fix.measured} · ${fix.latitude}, ${fix.longitude}" +
                if (fix.buffered) " · buffered" else "")
        }
        for (estimate in records(data("$path/radio-positions"),"positions")) {
            val point = estimate.optJSONObject("position")
            val source = point?.optString("source") ?: "radio"
            label(observations,"${source.uppercase()} estimate · ${estimate.optString("status")} · " +
                (point?.let { "±${it.optInt("accuracy_m")} m · unverified" } ?: "no position"))
            label(observations,"Measured ${estimate.optString("measured_at","unknown")} · received ${estimate.optString("received_at","unknown")}")
        }
        if (diagnostics != null) {
            val diagnosticsPane = card(parent,"Diagnostics")
            label(diagnosticsPane,"Binding · ${diagnostics.optString("binding","unknown")}")
            label(diagnosticsPane,"Packet freshness · ${diagnostics.optString("packet_recency","unknown").replace('_',' ')}")
            diagnostics.optJSONObject("packet")?.let { packet ->
                label(diagnosticsPane,"Last packet · ${packet.optString("received_at")}")
                label(diagnosticsPane,"Decode · ${packet.optString("decoding")} · ingestion ${packet.optString("ingestion")}")
                (packet.opt("failure_stage") as? String)?.let { failure ->
                    label(diagnosticsPane,"Failure stage · ${failure.replace('_',' ')}")
                }
            }
            diagnostics.optJSONObject("observation")?.let { observed ->
                label(diagnosticsPane,"Latest observation · ${observed.optString("received_at")}")
                label(diagnosticsPane,"GNSS fix · ${if (observed.optBoolean("fixed")) "present" else "unavailable"}")
            }
            label(diagnosticsPane,"Recent history entries · ${records(data("$path/events?limit=30"),"events").size}")
        }
        action(info,"Manage device",canWrite()) {
            choose("Manage device",listOf("Rename device",if (enabled) "Disable device" else "Enable device")) {
                if (it == 0) manageDevice("Rename device","/v1/account/rename-device",id)
                else confirm("Change device availability?","Existing observations remain in history.") {
                    mutate(path,"PATCH",JSONObject().put("enabled",!enabled))
                }
            }
        }
    }

    fun manageDevice(title: String, path: String, id: String?) = with(ui) {
        form(title,"Save device") { panel ->
            val field = input(panel,"Device name")
            ({
                require(field.text.isNotBlank()) { "Enter a device name." }
                val body = JSONObject().put("label",field.text.toString().trim())
                if (id != null) body.put("device_id",id)
                mutate(path,"POST",body)
            })
        }
    }

    fun activateDevice() = with(ui) {
        form("Activate company tracker","Activate") { pane ->
            val field = input(pane,"Tracker activation card")
            ({
                val parsed = OfficialDeviceAccess.card(field.text.toString().trim())
                require(parsed?.first == "claim") { "Enter a valid tracker activation card." }
                mutate("/v1/account/activate-device","POST",requireNotNull(parsed).second)
            })
        }
    }

    fun enrollDevice() = with(ui) {
        form("Enroll physical tracker","Confirm ownership and enroll") { pane ->
            val name = input(pane,"Tracker name")
            val tracker = input(pane,"Tracker identifier")
            label(pane,"Confirm that your company controls this physical tracker.")
            ({
                require(name.text.isNotBlank() && tracker.text.matches(Regex("[0-9]{12}"))) { "Enter the tracker name and 12-digit identifier." }
                mutate("/v1/account/aovx-enroll","POST",JSONObject().put("label",name.text.toString().trim())
                    .put("device_id_bcd",tracker.text.toString()).put("ownership","confirmed"))
            })
        }
    }

    fun evidence(parent: LinearLayout, path: String) = with(ui) {
        val items = records(data("$path/proofs?limit=50"),"proofs")
        if (items.isEmpty()) label(parent,"No proof records for the selected shipment.")
        for (proof in items) {
            val id = CompanyProtocol.id(proof.getString("id"))
            val pane = card(parent,proof.optString("event_type","Proof").replace('_',' '))
            val publication = proof.optString("state",proof.optString("status","unreported")).replace('_',' ')
            badge(pane,"Publication · $publication")
            if (proof.optString("mode") == "test") badge(pane,"TEST ONLY")
            val network = proof.optString("chain_id")
            val txpow = (proof.opt("txpow_id") as? String).orEmpty()
            if (network.isNotBlank()) label(pane,"Minima network · $network",13f)
            if (proof.opt("included_height") is Number) label(pane,"Reported block · ${proof.getLong("included_height")}",13f)
            if (proof.opt("confirmations") is Number)
                label(pane,"Reported confirmations · ${proof.getInt("confirmations")}",13f)
            val saved = localPublicationState(id)
            val fixture = saved?.optBoolean("private_fixture") == true
            if (fixture) badge(pane,"PRIVATE CHAIN FIXTURE")
            if (txpow.isNotBlank()) label(pane,"TxPoW ID\n$txpow",13f)
            val transaction = (proof.opt("transaction_id") as? String).orEmpty()
            if (transaction.isNotBlank()) label(pane,"Transaction · $transaction",13f)
            val wire = (proof.opt("wire") as? String).orEmpty()
            if (wire.isNotBlank()) label(pane,"Commitment · $wire",13f)
            val inclusion = saved?.optJSONObject("local_inclusion")
            if (inclusion?.optBoolean("found") == true) {
                label(pane,"Embedded block · ${inclusion.getLong("block")}",13f)
                label(pane,"Block ID · ${inclusion.getString("block_id")}",13f)
            }
            val confirmed = saved?.optJSONObject("verification")?.optBoolean("verified") == true
            if (confirmed) label(pane,"Gateway verification · verified",13f,true)
            ProofExplorer.mainnetUrl(proof.optString("mode"),network,txpow)?.takeUnless { fixture }?.let { url ->
                action(pane,"Copy TxPoW ID") { copyTransactionId(txpow) }
                action(pane,"Open in Minima Explorer") { openExplorer(url) }
            }
            val verification = proof.opt("verification") as? String
            item(pane,"Independent verification",when {
                proof.optString("mode") == "test" -> "Test evidence only"
                confirmed -> "Verified by Gateway against chain evidence"
                verification.isNullOrBlank() -> "No independent result reported"
                else -> verification.replace('_',' ')
            })
            label(pane,"Gateway source · ${proof.optString("source_trust")} · ${proof.optString("updated_at")}",13f)
            action(pane,"Verify evidence",canWrite()) {
                mutate("/v1/proofs/$id/verify","POST",JSONObject()) { result ->
                    form("Verification result","Done") { fields ->
                        val status = result.optString("status","unavailable").replace('_',' ')
                        badge(fields,if (result.optBoolean("verified")) "Verified by independent node"
                            else "Independent verification · $status")
                        if (result.opt("included_height") is Number)
                            label(fields,"Block · ${result.getLong("included_height")}")
                        if (result.opt("confirmations") is Number)
                            label(fields,"Confirmations · ${result.getInt("confirmations")}")
                        result.optString("reason").takeIf(String::isNotBlank)?.let {
                            label(fields,it.replace('_',' ').lowercase().replaceFirstChar(Char::uppercase))
                        }
                        ({})
                    }
                }
            }
            if (proof.optString("publisher_kind") == "local" &&
                proof.optString("publisher_transport") == "android_minimaapi" &&
                proof.opt("approved_at") is String) {
                val local = saved?.optString("phase")
                if (!local.isNullOrBlank()) label(pane,"Embedded wallet · ${local.replace('_',' ').lowercase()}",13f)
                if (publication != "confirmed" || (local != null && local != "CONFIRMED")) {
                    action(pane,"Review or resume Minima publication",canWrite()) {
                        reviewEmbeddedPublication(path.substringAfterLast('/'),proof.getString("event_id"),id,
                            proof.optString("event_type","Shipment evidence"))
                    }
                }
            }
            action(pane,"Export evidence bundle") { fetch("/v1/proofs/$id/bundle",::exportEvidence) }
        }
        val testProofs = data("/v1/integritas/proofs")
        if (testProofs != null) {
            val pane = card(parent,"Test-only evidence")
            val events = records(data("$path/events?limit=100"),"events")
            val eventIds = events.map { it.optString("id") }.toSet()
            action(pane,"Prepare test evidence",canWrite() && events.isNotEmpty()) {
                choose("Choose cargo event",events.map { it.optString("event_type").replace('_',' ') + " · " + it.optString("event_time") }) {
                    val body = JSONObject().put("event_id",CompanyProtocol.id(events[it].getString("id")))
                    mutate("/v1/integritas/proofs","POST",body)
                }
            }
            for (entry in records(testProofs,"proofs").filter { it.optString("event_id") in eventIds }) {
                val id = CompanyProtocol.id(entry.getString("id"))
                label(pane,"TEST_ONLY · ${entry.optString("status")}")
                action(pane,"Verify test evidence",canWrite()) {
                    mutate("/v1/integritas/proofs/$id/verify","POST",JSONObject())
                }
                action(pane,"Export test evidence") {
                    fetch("/v1/integritas/proofs/$id/bundle",::exportEvidence)
                }
            }
        }
        data("/v1/proof-publisher")?.let {
            val card = card(parent,"Publication")
            label(card,if (it.optBoolean("enabled")) "Gateway publication is configured." else "Gateway publication is unavailable.")
            val publisher = it.optJSONObject("policy")
            if (it.optBoolean("enabled") && publisher?.optString("publisher_kind") == "server") {
                val id = path.substringAfterLast('/')
                for (event in records(it,"pending_events").filter { event -> event.optString("shipment_id") == id }) {
                    val eventId = CompanyProtocol.id(event.getString("id"))
                    val description = event.optString("event_type").replace('_',' ') + " · " + event.optString("event_time")
                    action(card,"Review publication · $description",canWrite()) {
                        form("Approve Mainnet publication","Approve event") { fields ->
                            label(fields,"$description · ${event.optString("source_trust")}")
                            label(fields,"The configured Gateway publisher may submit this event to Minima Mainnet. Type PUBLISH MAINNET to approve only this event.")
                            val confirmation = input(fields,"Mainnet confirmation")
                            ({
                                require(confirmation.text.toString() == "PUBLISH MAINNET") { "Enter the confirmation exactly as shown." }
                                mutate("/v1/proof-publisher/events/$eventId/approve","POST",
                                    JSONObject().put("confirmation","PUBLISH MAINNET $eventId"))
                            })
                        }
                    }
                }
            }
            if (it.optBoolean("enabled") && publisher?.optString("publisher_kind") == "local" &&
                publisher.optString("publisher_transport") == "android_minimaapi") {
                val shipment = path.substringAfterLast('/')
                for (event in records(it,"pending_events").filter {
                    it.optString("shipment_id") == shipment && it.optString("source_trust") != "synthetic"
                }) {
                    val description = event.optString("event_type").replace('_',' ') + " · " + event.optString("event_time")
                    item(card,description,"Company approval required for the embedded wallet") {
                        form("Company approval","Open Trackium Lite") { fields ->
                            label(fields,description)
                            label(fields,"Approve this event under the local Core publisher policy in the company workspace. Return here to review the signed job and authorize the wallet.")
                            ({ openExplorer(OfficialDeviceAccess.origin + "/app/") })
                        }
                    }
                }
            }
            action(card,"Check publisher readiness",canWrite()) {
                mutate("/v1/proof-publisher/preflight","POST",JSONObject()) { result ->
                    form("Publisher readiness","Done") { fields ->
                        label(fields,if (result.optBoolean("ready")) "Gateway reports ready." else "Gateway does not report readiness.")
                        ({})
                    }
                }
            }
        }
    }
}
