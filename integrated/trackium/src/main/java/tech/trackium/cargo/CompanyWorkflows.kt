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
        val summary = card(parent,item.optString("name"))
        label(summary,status.replaceFirstChar(Char::uppercase))
        label(summary,"Observation source · ${item.optString("source_trust")}")
        action(summary,"Show on Fleet") { shipment(item.getString("id"),"Fleet") }
        action(summary,"Activity") { open("Activity") }
        action(summary,"Evidence and proofs") { open("Evidence") }
        val points = records(item,"checkpoints")
        val checkpointPanel = card(parent,"Checkpoints")
        for (point in points) {
            label(checkpointPanel,point.optString("name"),16f,true)
            val visit = point.opt("visited_at") as? String
            label(checkpointPanel,visit?.let { "Gateway observation · $it" } ?: "No telemetry visit recorded")
        }
        val actions = card(parent,"Shipment actions")
        if (status == "draft") action(actions,"Edit draft",canWrite()) { shipmentForm(path,item) }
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
        routes(parent,path,item)
        operations(parent,path,points,item.getString("event_sequence"))
        assignments(parent,path)
        completion(parent,path)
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
            label(content,"Add checkpoints in order. Use one line per stop: name, latitude, longitude, radius in metres.")
            val initial = existing.joinToString("\n") {
                "${it.getString("name")}, ${it.getDouble("latitude")}, ${it.getDouble("longitude")}, ${it.optInt("radius_m",200)}"
            }
            val route = input(content,"Checkpoint rows",initial,true)
            val conditions = item?.optJSONObject("conditions")
            val minimum = input(content,"Minimum temperature °C",conditions?.optString("temperature_min_c") ?: "0")
            val maximum = input(content,"Maximum temperature °C",conditions?.optString("temperature_max_c") ?: "8")
            val tolerance = input(content,"Temperature tolerance °C",conditions?.optString("tolerance_c") ?: "0")
            val deviation = input(content,"Maximum route deviation (m)",conditions?.optString("max_deviation_m") ?: "1000")
            ({
                val stops = route.text.lineSequence().filter(String::isNotBlank).map { line ->
                    val columns = line.split(',').map(String::trim)
                    require(columns.size in 3..4 && columns[0].isNotBlank()) { "Enter a name, latitude and longitude for each checkpoint." }
                    JSONObject().put("name",columns[0]).put("latitude",number(columns[1]))
                        .put("longitude",number(columns[2])).put("radius_m",columns.getOrNull(3)?.let(::number) ?: 200)
                }.toList()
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
        val current = data("$path/road-routes") ?: return
        val cards = card(parent,"Road routes")
        val generation = current.optInt("generation")
        val points = records(shipment,"route").map {
            JSONObject().put("latitude",it.getDouble("latitude")).put("longitude",it.getDouble("longitude"))
        }
        action(cards,"Calculate and propose road route",canWrite() && points.size >= 2) {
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
            label(cards,"Revision ${revision.optInt("version")} · $state",16f,true)
            label(cards,"${revision.optInt("distance_m")} m · ${revision.optInt("estimated_duration_s") / 60} min")
            action(cards,"View revision") {
                fetch(revisionPath) { result ->
                    val details = result.optJSONObject("revision") ?: result
                    form("Revision ${details.optInt("version")}","Done") { panel ->
                        label(panel,"${details.optString("state")} · ${details.optString("calculated_at")}")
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
        val state = data("$path/operations?limit=50") ?: return
        val area = card(parent,"Operational reports")
        label(area,"Manual reports are recorded separately from telemetry observations.")
        val version = state.optInt("version")
        val kinds = listOf("arrival","departure","handoff","issue")
        val reasons = listOf("checkpoint_activity","handoff","delay","damage","access","discrepancy","correction","other")
        for (kind in kinds) action(area,"Report $kind",canWrite() && (kind == "issue" || points.isNotEmpty())) {
            val report: (String?) -> Unit = { checkpoint ->
                choose("Reason",reasons.map { it.replace('_',' ') }) { index ->
                    form("Report $kind","Submit report") { fields ->
                        val note = input(fields,"Notes",multi = true)
                        ({
                            val command = command(kind,version,reasons[index],note.text.toString())
                            if (checkpoint != null) command.put("checkpoint_id",checkpoint)
                            mutate("$path/operations","POST",command,true)
                        })
                    }
                }
            }
            if (kind == "issue") report(null) else choose("Select checkpoint",points.map { it.optString("name") }) {
                report(points[it].getString("id"))
            }
        }
        for (event in records(state,"events").asReversed()) {
            val kind = event.optString("kind")
            val id = event.getString("id")
            label(area,"${kind.replace('_',' ')} · ${event.optString("outcome")} · ${event.optString("occurred_at")}")
            if (kind in kinds) {
                action(area,"Review $kind",canWrite()) {
                    val options = if (kind == "issue") listOf("accept","reject","resolve") else listOf("accept","reject")
                    choose("Review decision",options.map { it.replaceFirstChar(Char::uppercase) }) { index ->
                        confirm("Record review decision?","This action is audited.") {
                            mutate("$path/operations","POST",command("review",version,"checkpoint_activity")
                                .put("report_id",id).put("decision",options[index]),true)
                        }
                    }
                }
                if (kind == "handoff") action(area,"Confirm receipt",canWrite()) {
                    confirm("Confirm handoff receipt?","Gateway requires an independent account for this action.") {
                        mutate("$path/operations","POST",command("confirm_receipt",version,"handoff").put("report_id",id),true)
                    }
                }
            }
            if (kind in listOf("review","confirm_receipt") && data("$path/completion")?.optJSONObject("closure") == null)
                action(area,"Invalidate decision",canWrite()) {
                    form("Invalidate decision","Record correction") { fields ->
                        val note = input(fields,"Correction note",multi = true)
                        ({
                            require(note.text.isNotBlank()) { "Add a correction note." }
                            mutate("$path/operations","POST",command("invalidate",version,"correction",note.text.toString())
                                .put("report_id",id).put("expected_cargo_sequence",sequence),true)
                        })
                    }
                }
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

    private fun completion(parent: LinearLayout, path: String) = with(ui) {
        val status = data("$path/completion") ?: return
        val area = card(parent,"Completion")
        val closure = status.optJSONObject("closure")
        if (closure != null) {
            label(area,"${closure.optString("method")} · ${closure.optString("completed_at")}")
            label(area,closure.optString("reason"))
            label(area,"Telemetry corroboration · " + if (closure.optBoolean("telemetry_corroborated")) "reported" else "none")
            return
        }
        for (condition in records(status,"unmet_conditions")) label(area,condition.optString("code").replace('_',' '))
        if (status.optString("cargo_status") !in listOf("active","delivered")) return
        val exceptions = listOf("checkpoint_visits_unconfirmed","checkpoint_unconfirmed","handoff_unconfirmed","unresolved_incident")
        for (method in listOf("standard","manual","exceptional")) action(area,"${method.replaceFirstChar(Char::uppercase)} completion",canWrite()) {
            fun submit(category: String?) = form("Confirm $method completion","Complete shipment") { fields ->
                label(fields,"Gateway validates checkpoint and receipt requirements and records the completion.")
                val reason = input(fields,"Completion reason",multi = true)
                ({
                    require(method == "standard" || reason.text.isNotBlank()) { "Enter a completion reason." }
                    val body = JSONObject().put("request_id",requestId())
                        .put("expected_cargo_sequence",status.getString("cargo_sequence"))
                        .put("expected_operational_version",status.getInt("operational_version")).put("method",method)
                    if (reason.text.isNotBlank()) body.put("reason",reason.text.toString())
                    if (category != null) body.put("exception_category",category)
                    mutate("$path/completion","POST",body,true)
                })
            }
            if (method == "exceptional") choose("Exception category",exceptions.map { it.replace('_',' ') }) {
                submit(exceptions[it])
            } else submit(null)
        }
    }

    fun device(parent: LinearLayout, path: String) = with(ui) {
        val device = data(path) ?: return
        val id = CompanyProtocol.id(device.getString("id"))
        val info = card(parent,device.optString("label"))
        label(info,"${device.optString("identity_kind",device.optString("mode"))} · ${if (device.optBoolean("enabled")) "Enabled" else "Disabled"}")
        action(info,"Rename",canWrite()) { manageDevice("Rename device","/v1/account/rename-device",id) }
        val enabled = device.optBoolean("enabled")
        action(info,if (enabled) "Disable device" else "Enable device",canWrite()) {
            confirm("Change device availability?","Existing observations remain in history.") {
                mutate(path,"PATCH",JSONObject().put("enabled",!enabled))
            }
        }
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
        val diagnostics = data("$path/diagnostics")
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
            label(pane,"${proof.optString("mode")} · ${proof.optString("state",proof.optString("status"))}")
            label(pane,"Gateway record · ${proof.optString("source_trust")} · ${proof.optString("updated_at")}")
            action(pane,"Verify evidence",canWrite()) {
                mutate("/v1/proofs/$id/verify","POST",JSONObject()) { result ->
                    form("Verification result","Done") { fields ->
                        label(fields,"State · ${result.optString("state",result.optString("status","See Gateway record"))}")
                        val verification = result.opt("verification")
                        label(fields,"Independent verification · " + (verification as? String ?: "Not reported"))
                        ({})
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
