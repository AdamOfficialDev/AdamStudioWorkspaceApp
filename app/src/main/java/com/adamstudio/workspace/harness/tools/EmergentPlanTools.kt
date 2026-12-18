package com.adamstudio.workspace.harness.tools

import com.adamstudio.workspace.data.model.EmergentClarification
import com.adamstudio.workspace.data.model.EmergentClarificationOption
import com.adamstudio.workspace.data.model.EmergentClarificationQuestion
import com.adamstudio.workspace.domain.WorkspaceEngine
import com.adamstudio.workspace.harness.automation.PlanReconciler
import com.adamstudio.workspace.harness.core.AgentToolResult
import com.adamstudio.workspace.harness.core.HarnessCapabilities
import com.adamstudio.workspace.harness.core.HarnessTool
import com.adamstudio.workspace.harness.core.HarnessToolContext
import com.adamstudio.workspace.harness.core.toolDecl
import org.json.JSONArray
import org.json.JSONObject

internal object EmergentAskClarificationTool : HarnessTool {
    override val name: String = "emergent_ask_clarification"

    override fun isExposed(caps: HarnessCapabilities): Boolean = caps.isEmergent

    override fun declaration(caps: HarnessCapabilities): JSONObject = toolDecl(
        "emergent_ask_clarification",
        "Tampilkan kartu pertanyaan interaktif + rekomendasi AI.",
        """{"type":"OBJECT","properties":{"title":{"type":"STRING"},"subtitle":{"type":"STRING"},"recommendation":{"type":"STRING"},"questions":{"type":"ARRAY","items":{"type":"OBJECT","properties":{"id":{"type":"STRING"},"question":{"type":"STRING"},"type":{"type":"STRING"},"placeholder":{"type":"STRING"},"allowCustomInput":{"type":"BOOLEAN"},"options":{"type":"ARRAY","items":{"type":"OBJECT","properties":{"id":{"type":"STRING"},"label":{"type":"STRING"},"description":{"type":"STRING"},"recommended":{"type":"BOOLEAN"}},"required":["id","label"]}}},"required":["id","question","type"]}}},"required":["title","questions"]}""",
    )

    override fun summarizeArgs(toolName: String, args: JSONObject): String =
        args.optString("title").ifBlank { toolName }

    override suspend fun execute(toolName: String, args: JSONObject, ctx: HarnessToolContext): AgentToolResult {
        val qArr = args.optJSONArray("questions") ?: JSONArray()
        val questions = (0 until minOf(qArr.length(), 5)).mapNotNull { qi ->
            val qObj = qArr.optJSONObject(qi) ?: return@mapNotNull null
            val qType = qObj.optString("type", "single").let { if (it == "multiple" || it == "input") it else "single" }
            val oArr = qObj.optJSONArray("options") ?: JSONArray()
            val opts = (0 until minOf(oArr.length(), 8)).mapNotNull { oi ->
                val o = oArr.optJSONObject(oi) ?: return@mapNotNull null
                EmergentClarificationOption(
                    id = o.optString("id", "opt-${qi + 1}-${oi + 1}"),
                    label = o.optString("label", "Opsi"),
                    description = o.optString("description").ifBlank { null },
                    recommended = o.optBoolean("recommended", false),
                )
            }
            EmergentClarificationQuestion(
                id = qObj.optString("id", "q-${qi + 1}"),
                question = qObj.optString("question", "Preferensi Anda?"),
                type = qType,
                placeholder = qObj.optString("placeholder").ifBlank { null },
                allowCustomInput = qObj.optBoolean("allowCustomInput", qType != "input"),
                options = opts,
            )
        }
        val clar = EmergentClarification(
            id = "clarify-${System.currentTimeMillis()}",
            title = args.optString("title", "Klarifikasi & Rekomendasi Fitur"),
            subtitle = args.optString("subtitle").ifBlank { null },
            recommendation = args.optString("recommendation").ifBlank { null },
            questions = questions,
        )
        ctx.onClarification(clar)
        return AgentToolResult(
            true,
            JSONObject()
                .put("ok", true)
                .put("awaitingUserInput", true)
                .put("summary", "Menanyakan ${questions.size} klarifikasi interaktif"),
        )
    }
}

internal object EmergentPlanTool : HarnessTool {
    override val name: String = "emergent_plan"
    override val aliases: Set<String> = setOf("emergent_set_plan", "emergent_update_task")

    override fun isExposed(caps: HarnessCapabilities): Boolean = caps.isEmergent

    override fun declaration(caps: HarnessCapabilities): JSONObject = toolDecl(
        "emergent_plan",
        "Kelola Emergent Plan Card: `action='set'` untuk menetapkan Blueprint Plan + kontrak arsitektur (`filesContract`, `architectureNotes`, `designContract`, `apiContract`) dan daftar task (gunakan `mode='merge'` agar progres completed aman); `action='update_task'` untuk memperbarui status satu `taskId`.",
        """{"type":"OBJECT","properties":{"action":{"type":"STRING","enum":["set","update_task"],"description":"'set' untuk membuat/merge blueprint plan; 'update_task' untuk update progres task."},"title":{"type":"STRING"},"summary":{"type":"STRING"},"mode":{"type":"STRING","enum":["merge","replace"]},"stack":{"type":"ARRAY","items":{"type":"STRING"}},"filesContract":{"type":"ARRAY","items":{"type":"STRING"},"description":"Daftar path file target yang akan dibuat/diubah agar konsisten antar putaran."},"architectureNotes":{"type":"STRING","description":"Kontrak tipe data bersama, struktur state/rute, & struktur modul."},"designContract":{"type":"STRING","description":"Kontrak visual unik domain: arketipe desain, palet Light & Dark Mode + gradien 2-warna halus (bila cocok), font pairing & icon set, strategi komponen custom vs package, serta signature animasi & transisi Light/Dark toggle."},"apiContract":{"type":"STRING","description":"Kontrak endpoint REST/API, skema request/response JSON, & model data backend-frontend."},"status":{"type":"STRING","description":"Untuk action='set': 'planning'|'building'|'verifying'|'ready'|'error'. Untuk action='update_task': 'pending'|'in_progress'|'completed'|'failed'."},"tasks":{"type":"ARRAY","items":{"type":"OBJECT","properties":{"id":{"type":"STRING"},"title":{"type":"STRING"},"status":{"type":"STRING","enum":["pending","in_progress","completed","failed"]},"detail":{"type":"STRING"}},"required":["id","title","status"]}},"taskId":{"type":"STRING","description":"Untuk action='update_task': ID task target."},"planStatus":{"type":"STRING","enum":["planning","building","verifying","ready","error"]},"detail":{"type":"STRING"}},"required":["action"]}""",
    )

    override fun summarizeArgs(toolName: String, args: JSONObject): String = when (toolName) {
        "emergent_update_task" -> "${args.optString("taskId")}:${args.optString("status")}"
        else -> {
            val act = args.optString("action").trim().lowercase().ifBlank {
                if (args.optString("taskId").isNotBlank()) "update_task" else "set"
            }
            if (act == "update_task") {
                "${args.optString("taskId")}:${args.optString("status")}"
            } else {
                args.optString("title", "Emergent Plan").take(40)
            }
        }
    }

    override suspend fun execute(toolName: String, args: JSONObject, ctx: HarnessToolContext): AgentToolResult {
        val ws = ctx.workspace ?: WorkspaceEngine.createEmptyWorkspace()
        return when (toolName) {
            "emergent_set_plan" -> PlanReconciler.handleEmergentSetPlan(
                args = args,
                ws = ws,
                isResumeTurn = ctx.isResumeTurn,
                explicitResetRequested = ctx.explicitResetRequested,
                onPlan = ctx.onPlan,
                onWorkspaceUpdate = ctx.onWorkspaceUpdate,
            )
            "emergent_update_task" -> PlanReconciler.handleEmergentUpdateTask(
                args = args,
                ws = ws,
                onPlan = ctx.onPlan,
                onWorkspaceUpdate = ctx.onWorkspaceUpdate,
            )
            else -> {
                val act = args.optString("action").trim().lowercase().ifBlank {
                    if (args.optString("taskId").isNotBlank()) "update_task" else "set"
                }
                when (act) {
                    "update_task" -> PlanReconciler.handleEmergentUpdateTask(
                        args = args,
                        ws = ws,
                        onPlan = ctx.onPlan,
                        onWorkspaceUpdate = ctx.onWorkspaceUpdate,
                    )
                    "set" -> PlanReconciler.handleEmergentSetPlan(
                        args = args,
                        ws = ws,
                        isResumeTurn = ctx.isResumeTurn,
                        explicitResetRequested = ctx.explicitResetRequested,
                        onPlan = ctx.onPlan,
                        onWorkspaceUpdate = ctx.onWorkspaceUpdate,
                    )
                    else -> AgentToolResult(
                        false,
                        JSONObject().put("error", "Action emergent_plan tidak dikenal: '$act'. Gunakan 'set' atau 'update_task'."),
                    )
                }
            }
        }
    }
}
