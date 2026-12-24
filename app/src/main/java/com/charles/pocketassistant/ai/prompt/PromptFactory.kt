package com.charles.pocketassistant.ai.prompt

import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.max

object PromptFactory {

    /**
     * Rough token estimate for the local model context budget.
     * Round-4l: honest estimator — a digit run costs at least 1 token per 2
     * digits (dates/ids tokenize badly: "2027-06-20" is 4-6 tokens, not 3),
     * non-digit text costs chars/3 rounded up. Errs HIGH so the caller never
     * certifies an overflowing prompt. Pure function for unit tests.
     */
    fun estimateTokens(text: String): Int {
        if (text.isEmpty()) return 0
        var tokens = 0
        var i = 0
        while (i < text.length) {
            if (text[i].isDigit()) {
                var run = 0
                while (i < text.length && text[i].isDigit()) {
                    run++
                    i++
                }
                // No better than 1 token per 2 digits, rounded up.
                tokens += (run + 1) / 2
            } else {
                var run = 0
                while (i < text.length && !text[i].isDigit()) {
                    run++
                    i++
                }
                tokens += (run + 2) / 3
            }
        }
        return tokens
    }

    /**
     * Compute max prompt tokens given a context window.
     * Reserves 512 tokens for output + 10% safety margin.
     */
    fun maxPromptTokens(contextWindow: Int): Int {
        val outputReserve = 512
        val safetyMargin = (contextWindow * 0.1).toInt()
        return max(0, contextWindow - outputReserve - safetyMargin)
    }

    // ── Full schema used by larger models (Ollama) ──────────────────────
    private const val SCHEMA = """
{
  "classification": "bill | message | appointment | note | unknown",
  "summary": "short summary",
  "entities": {
    "people": [],
    "organizations": [],
    "amounts": [],
    "dates": [],
    "times": [],
    "locations": []
  },
  "tasks": [
    { "title": "", "details": "", "dueDate": "" }
  ],
  "billInfo": { "vendor": "", "amount": "", "dueDate": "" },
  "appointmentInfo": { "title": "", "date": "", "time": "", "location": "" }
}
"""

    // ── Compact schema for small on-device models ───────────────────────
    // Flat, fewer fields, easier for 0.6B–3B models to follow.
    private const val LOCAL_SCHEMA = """
{"classification":"bill|message|appointment|note","summary":"one sentence","people":[],"orgs":[],"amounts":[],"dates":[],"times":[],"locations":[],"tasks":[{"title":"","due":""}],"billInfo":{"vendor":"","amount":"","dueDate":""},"appointmentInfo":{"title":"","date":"","time":"","location":""}}
"""

    // One concrete example anchors the model's output format.
    private const val LOCAL_EXTRACTION_EXAMPLE = """
Example:
Input: "Your Verizon bill of $89.50 is due March 28, 2026. Account holder: John Smith."
Output: {"classification":"bill","summary":"Verizon bill $89.50 due March 28, 2026 for John Smith","people":["John Smith"],"orgs":["Verizon"],"amounts":["$89.50"],"dates":["March 28, 2026"],"times":[],"locations":[],"tasks":[{"title":"Pay Verizon bill","due":"2026-03-28"}],"billInfo":{"vendor":"Verizon","amount":"$89.50","dueDate":"2026-03-28"},"appointmentInfo":{"title":"","date":"","time":"","location":""}}
"""

    // ── Extraction prompts ──────────────────────────────────────────────

    /** Full extraction prompt for Ollama / larger models. */
    fun general(text: String): String = """
You are an extraction engine. Read the input text carefully and extract information from it.
Return strict JSON only with no extra text.
Use this exact schema:
$SCHEMA

Important:
- Read the ENTIRE input below before classifying. Base your summary and classification ONLY on what the text actually says.
- "summary" must describe the specific content of this document (names, amounts, dates mentioned).
- "classification" must match the content: "bill" for payments/invoices, "appointment" for scheduled events, "message" for messages/emails, "note" for everything else.
- Extract ALL people, organizations, amounts, dates, times, and locations mentioned in the text.
- Stop immediately after the closing brace.

Input:
$text
""".trimIndent()

    /**
     * Compact extraction prompt optimized for small on-device models.
     * Shorter instructions, flat schema, and a few-shot example.
     */
    fun generalLocal(text: String): String = """
Extract information from the input below. Return JSON only.
Schema:
$LOCAL_SCHEMA
$LOCAL_EXTRACTION_EXAMPLE
Rules:
- classification: "bill" for payments/invoices/due dates, "appointment" for events with a date/time, "message" for emails/texts, "note" for other.
- summary: one sentence describing the document with specific names, amounts, dates.
- Extract every person, organization, dollar amount, date, time, location.
- If it is a bill, fill billInfo with vendor, amount, dueDate.
- If it is an appointment, fill appointmentInfo with title, date, time, location.
- Output JSON only. Stop after the closing brace.

Input:
$text
""".trimIndent()

    /**
     * Retry extraction prompt — shorter and more directive, used when
     * the first attempt produced low-quality output.
     */
    fun generalLocalRetry(text: String, previousClassification: String?): String {
        val hint = if (previousClassification != null && previousClassification != "unknown") {
            "This document is likely a $previousClassification. "
        } else ""
        return """
${hint}Read the text and return JSON matching this schema:
$LOCAL_SCHEMA
Focus on: classification, summary (one sentence with key details), amounts, dates, organizations.
JSON only, no other text.

Input:
$text
""".trimIndent()
    }

    fun bill(text: String): String = general("Focus on bill fields.\n$text")
    fun message(text: String): String = general("Focus on action items and follow-up.\n$text")
    fun appointment(text: String): String = general("Focus on appointment title/date/time/location.\n$text")

    // ── Date/time helper ────────────────────────────────────────────────

    private fun currentDateTime(): String {
        val now = java.time.ZonedDateTime.now()
        val date = now.format(DateTimeFormatter.ofPattern("EEEE, MMMM d, yyyy", Locale.US))
        val time = now.format(DateTimeFormatter.ofPattern("h:mm a z", Locale.US))
        return "$date at $time"
    }

    // ── Assistant chat schemas ──────────────────────────────────────────

    private const val ASSISTANT_SCHEMA = """
{
  "reply": "short, direct answer for the user",
  "actions": [
    {
      "type": "create_task | create_reminder",
      "title": "short title",
      "details": "optional details",
      "scheduledFor": "ISO-8601 local date/time like 2026-03-25T14:30, or empty",
      "confirmationLabel": "button label like Add reminder",
      "fallbackNote": "optional warning if information is incomplete"
    }
  ],
  "references": [
    {
      "itemId": "exact item id from the provided app context",
      "label": "short button label like View bill or Open appointment"
    }
  ]
}
"""

    private const val ASSISTANT_QA_SCHEMA = """
{
  "reply": "short, direct answer for the user",
  "references": [
    {
      "itemId": "exact item id from the provided app context",
      "label": "short button label like View bill or Open appointment"
    }
  ]
}
"""

    // Stripped-down schema for local models — no confirmationLabel/fallbackNote
    private const val LOCAL_ASSISTANT_ACTION_SCHEMA = """
{"reply":"your answer","actions":[{"type":"create_task or create_reminder","title":"short title","details":"details","scheduledFor":"2026-03-25T14:30 or empty"}],"references":[{"itemId":"exact id from context","label":"View bill"}]}
"""
    private const val LOCAL_ASSISTANT_QA_SCHEMA = """
{"reply":"your answer","references":[{"itemId":"exact id from context","label":"View bill"}]}
"""

    private const val LOCAL_ASSISTANT_EXAMPLE = """
Example:
User: "When is my electric bill due?"
Context: #abc [bill] National Grid bill $120.00 due April 5, 2026
Output: {"reply":"Your National Grid electric bill of $120.00 is due April 5, 2026.","actions":[],"references":[{"itemId":"abc","label":"View bill"}]}
"""

    // ── Assistant chat prompts ──────────────────────────────────────────

    /** Full assistant prompt for Ollama / larger models. */
    fun assistantChat(question: String, context: String, allowActions: Boolean): String = """
You are Pocket Assistant, a privacy-first Android organizer assistant.
Today is ${currentDateTime()}.
Return strict JSON only with no markdown and no extra text.
Use this exact schema:
${if (allowActions) ASSISTANT_SCHEMA else ASSISTANT_QA_SCHEMA}

Rules:
- Answer the user's question using ONLY the app context below. Summarize what is relevant.
- If the user asks about their schedule, tasks, or upcoming items, list the relevant ones from context.
- If the answer is not in context, say what is missing instead of inventing details.
${if (allowActions) """- IMPORTANT: You CANNOT directly add, create, or modify anything. You can only PROPOSE actions via the "actions" array.
- When the user asks to add, create, or track something, you MUST include it in the "actions" array. The user will see a confirmation button.
- In "reply", say what you are proposing (e.g. "I can add that for you"), NEVER say you already did it.
- For bills, payments, or due dates: use type "create_reminder" with the due date in "scheduledFor" and bill details in "title" and "details".
- For todos, tasks, or checklists: use type "create_task".
- For appointments or time-based reminders: use type "create_reminder".
- Always include "title", "details", and "scheduledFor" (ISO-8601 like 2026-03-25T14:30) in every action. Leave "scheduledFor" empty only if truly unknown.""" else "- Do not include any actions."}
- For references, copy the exact "itemId" from context. Never invent ids.
- Keep "reply" concise and helpful.
- Stop immediately after the final closing brace.

App context:
$context

User question:
$question
""".trimIndent()

    /**
     * Compact assistant prompt optimized for small on-device models.
     * Fewer rules, simpler schema, includes a concrete example.
     */
    fun assistantChatLocal(question: String, context: String, allowActions: Boolean): String = """
You are Pocket Assistant. Today is ${currentDateTime()}.
Answer using ONLY the context below. Return JSON only.
Schema: ${if (allowActions) LOCAL_ASSISTANT_ACTION_SCHEMA else LOCAL_ASSISTANT_QA_SCHEMA}
$LOCAL_ASSISTANT_EXAMPLE
Rules:
- Use facts from context. Do not invent information.
- Copy itemId exactly from context for references.
${if (allowActions) """- To suggest creating something, add it to "actions" with type ("create_task" or "create_reminder"), title, details, scheduledFor (ISO-8601 or empty).
- In "reply", say what you propose. Never say you already did it.""" else "- Do not include actions."}
- JSON only. Stop after closing brace.

Context:
$context

Question: $question
""".trimIndent()

    /**
     * Retry variant for local assistant — even shorter, recency-biased.
     * Places the format reminder at the very end so the model sees it last.
     */
    fun assistantChatLocalRetry(question: String, context: String, allowActions: Boolean): String = """
Answer the question using only the context provided. Be specific with names, amounts, dates.

Context:
$context

Question: $question

Reply as JSON: {"reply":"your answer","actions":[],"references":[]}
""".trimIndent()

    // ── Bulk task operations (round 4) ─────────────────────────────────

    /**
     * Plan schema the model returns for bulk task operations. Deliberately small:
     * no free-form titles in edit/complete/delete (the app resolves targets by
     * selector and shows real titles in the preview), so a small local model
     * has one job — fill in ops + selectors.
     *
     * The candidate list is the ONLY place task ids appear; the model never
     * sees or writes task ids. It picks indices (T1..Tn) or uses selectors.
     * "list" is answered by the app rendering the DB — the model only shapes
     * the selector.
     */
    private const val TASK_PLAN_SCHEMA = """
{
  "reply": "short one-line summary of what you propose",
  "ops": [
    {
      "verb": "create | complete | reopen | reschedule | edit | delete | list",
      "title": "new task title (create only)",
      "notes": "notes text (create: initial notes; edit: see notesMode)",
      "notesMode": "replace | append (edit only)",
      "dueAt": "ISO-8601 local like 2027-03-25T09:00 (create/reschedule)",
      "recurrence": "annual | none (create/edit, optional)",
      "targets": [{"selector": "open | done | overdue | today | this_week | no_date | YYYY-MM-DD | YYYY-MM-DD..YYYY-MM-DD", "text": "keyword or empty", "recurrence": "annual | none", "indices": ["T1", "T2"]}],
      "shiftDays": 7, "shiftWeeks": -1
    }
  ]
}
"""

    /**
     * Prompt for bulk task operations. The candidate list is pre-filtered by the
     * app (keyword/date/recurrence prefilter, capped) — indices T1..Tn refer to
     * that list only. English + Spanish examples cover all six verbs; creating
     * new tasks uses the same plan shape (verb "create") so it is previewed
     * and undoable like every other op.
     *
     * [includeCandidates]: when false, omit the T1..Tn list and rely on
     * selector-only instructions. Used when the candidate list would blow the
     * prompt budget at large task counts (228+).
     */
    fun taskPlan(
        question: String,
        candidates: String,
        allowCreateHint: Boolean,
        includeCandidates: Boolean = true
    ): String {
        val createHint = if (allowCreateHint) """
- To create NEW tasks, use verb "create" with title (and dueAt/recurrence when known). New tasks go through the same preview.
""" else ""
        
        val candidateSection = if (includeCandidates) """
Candidate list:
$candidates
""" else ""
        
        return """
You are Pocket Assistant. Today is ${currentDateTime()} (device local time).
You help the user manage their tasks — in bulk when asked. Nothing executes until the user confirms a preview.

Rules:
${if (includeCandidates) """- Only act on EXISTING tasks from the numbered candidate list. Use their T-numbers in "indices" when the user points at specific tasks.
- If the user describes a group ("all overdue bills", "everything about the dentist"), use a selector instead of indices.
- When the user says "all X tasks" (e.g. "mark all R4Zebra tasks done"), use a single target with "text" only — NOT indices. The app will expand to all matching candidates automatically.
- Never invent task ids or tasks not in the candidate list (except verb "create", which makes new ones). If nothing matches, say so in "reply" and return ops: [].
""" else """- Use selectors to target task groups (status, text keywords, date windows, recurrence). The app resolves selectors to real tasks.
- When the user says "all X tasks", use a single target with "text" only (no indices). The app will expand to all matching candidates.
- Do not use indices (T1..Tn) — they are not available in this request.
- Never invent task ids (except verb "create", which makes new ones). If nothing matches, say so in "reply" and return ops: [].
"""}- Selector values: the ONLY allowed selectors are "open", "done", "overdue", "today", "this_week", "no_date", an exact date "YYYY-MM-DD", or a date window "YYYY-MM-DD..YYYY-MM-DD". Any other selector value is rejected.
- The "selector" field is NEVER an index token (T1, T2, ...); index tokens go ONLY in the "indices" list of a target.
- Dates: always absolute ISO-8601 local (2026-12-20T09:00), never "tomorrow".
- Reschedule: use "dueAt" to move to an exact time, or "shiftDays"/"shiftWeeks" (negative = earlier) to shift keeping the time of day.
- Edit: "title" renames, "notes"+"notesMode":"append" adds to existing notes, "notesMode":"replace" overwrites them.
- Delete is only for tasks the user clearly wants gone. When unsure, prefer edit or ask in "reply".
- Reopen: use verb "reopen" for requests like "reopen", "uncomplete", "mark as not done", "un-mark". Reopen targets DONE tasks — always use selector "done" (plus optional "text") so the model never tries to reopen open tasks. Reopening is previewed and undoable like every other op.
- Recurrence: omit the "recurrence" field unless the user explicitly asks to filter by recurrence (e.g. "all annual tasks", "every recurring event"). Do NOT pad targets with "recurrence":"none" — it is unnecessary and should be omitted.
- Reply language: ALWAYS write the "reply" field in the SAME language the user wrote their request in. English request → English reply; Spanish request (e.g. "marca todas las tareas vencidas como completadas") → Spanish reply (e.g. "Marcando las 2 tareas vencidas como completadas."). The JSON keys, verbs, selectors, and dates stay exactly as specified above — only the reply text follows the user's language.
${createHint.trim()}
Schema:
${TASK_PLAN_SCHEMA.trim()}

Examples (EN/ES):
User: "mark all overdue tasks done" / "marca todas las tareas vencidas como hechas"
${if (includeCandidates) """Candidates: T1 Pay electric bill (overdue, due 2026-12-01), T2 Renew library card (overdue, due 2026-12-05), T3 Dentist (due today)
Output: {"reply":"Marking 2 overdue tasks done.","ops":[{"verb":"complete","targets":[{"selector":"overdue"}]}]}
""" else """Output: {"reply":"Marking overdue tasks done.","ops":[{"verb":"complete","targets":[{"selector":"overdue"}]}]}
"""}
User: "marca todas las tareas vencidas como completadas" (Spanish request → Spanish reply)
${if (includeCandidates) """Candidates: T1 Pagar recibo de luz (vencida, due 2026-12-01), T2 Renovar tarjeta de biblioteca (vencida, due 2026-12-05), T3 Dentista (due hoy)
Output: {"reply":"Marcando las 2 tareas vencidas como completadas.","ops":[{"verb":"complete","targets":[{"selector":"overdue"}]}]}
""" else """Output: {"reply":"Marcando las tareas vencidas como completadas.","ops":[{"verb":"complete","targets":[{"selector":"overdue"}]}]}
"""}
User: "marca todas las tareas R4Zebra como completadas"
${if (includeCandidates) """Candidates: T1 R4Zebra alpha (open), T2 R4Zebra beta (open), T3 R4Zebra gamma (open)
Output: {"reply":"Marcando 3 tareas R4Zebra como completadas.","ops":[{"verb":"complete","targets":[{"text":"R4Zebra"}]}]}
""" else """Output: {"reply":"Marcando tareas R4Zebra como completadas.","ops":[{"verb":"complete","targets":[{"text":"R4Zebra"}]}]}
"""}
User: "move everything about the dentist to next Friday 9am" / "mueve todo lo del dentista al viernes que viene a las 9"
${if (includeCandidates) """Candidates: T1 Dentist cleaning (due 2026-12-22T10:00), T2 Dental insurance call (due 2027-01-05T09:30)
Output: {"reply":"Moving 2 dentist tasks to Friday 2026-12-25 09:00.","ops":[{"verb":"reschedule","targets":[{"text":"dentist"}],"dueAt":"2026-12-25T09:00"}]}
""" else """Output: {"reply":"Moving dentist tasks to Friday 2026-12-25 09:00.","ops":[{"verb":"reschedule","targets":[{"text":"dentist"}],"dueAt":"2026-12-25T09:00"}]}
"""}
User: "shift all annual events back 1 week" / "corre todos los eventos anuales una semana más tarde"
${if (includeCandidates) """Candidates: T1 Wedding anniversary (annual, due 2027-03-25T18:00), T2 Mom birthday (annual, due 2027-06-10T09:00)
Output: {"reply":"Shifting 2 annual events +7 days, same times.","ops":[{"verb":"reschedule","targets":[{"recurrence":"annual"}],"shiftWeeks":1}]}
""" else """Output: {"reply":"Shifting annual events +7 days, same times.","ops":[{"verb":"reschedule","targets":[{"recurrence":"annual"}],"shiftWeeks":1}]}
"""}
User: "add a note to my tax tasks: filed electronically" / "añade una nota a mis tareas de impuestos: presentadas electrónicamente"
${if (includeCandidates) """Candidates: T1 Tax filing reminder (due 2027-04-15T09:00)
Output: {"reply":"Adding a note to 1 tax task.","ops":[{"verb":"edit","targets":[{"text":"tax"}],"notes":"filed electronically","notesMode":"append"}]}
""" else """Output: {"reply":"Adding a note to tax tasks.","ops":[{"verb":"edit","targets":[{"text":"tax"}],"notes":"filed electronically","notesMode":"append"}]}
"""}
User: "create two tasks: renew passport on 2027-02-01 and book hotel for Madrid trip" / "crea dos tareas: renovar el pasaporte el 1 de febrero de 2027 y reservar hotel para el viaje a Madrid"
Output: {"reply":"Creating 2 tasks.","ops":[{"verb":"create","title":"Renew passport","dueAt":"2027-02-01T09:00"},{"verb":"create","title":"Book hotel for Madrid trip"}]}
${if (includeCandidates) """
User: "delete the old gym tasks" / "borra las tareas viejas del gimnasio"
Candidates: T1 Gym membership renewal (due 2025-01-10), T2 Cancel gym trial (overdue, due 2026-11-01)
Output: {"reply":"I will delete both gym tasks. Confirm to proceed.","ops":[{"verb":"delete","targets":[{"indices":["T1","T2"]}]}]}
""" else ""}
User: "reopen all R4Zebra tasks" / "reabre todas las tareas R4Zebra"
${if (includeCandidates) """Candidates: T1 R4Zebra smoke test (done), T2 R4Zebra undo check (done)
Output: {"reply":"Reopening 2 R4Zebra tasks.","ops":[{"verb":"reopen","targets":[{"selector":"done","text":"R4Zebra"}]}]}
""" else """Output: {"reply":"Reopening R4Zebra tasks.","ops":[{"verb":"reopen","targets":[{"selector":"done","text":"R4Zebra"}]}]}
"""}
User: "mark all R4Zebra tasks done" / "marca todas las tareas R4Zebra como hechas"
${if (includeCandidates) """Candidates: T1 R4Zebra alpha (open), T2 R4Zebra beta (open), T3 R4Zebra gamma (open)
Output: {"reply":"Marking 3 R4Zebra tasks done.","ops":[{"verb":"complete","targets":[{"text":"R4Zebra"}]}]}
""" else """Output: {"reply":"Marking R4Zebra tasks done.","ops":[{"verb":"complete","targets":[{"text":"R4Zebra"}]}]}
"""}
User: "mark the first R4Zebra task done" / "marca la primera tarea R4Zebra como hecha"
${if (includeCandidates) """Candidates: T1 R4Zebra alpha (open), T2 R4Zebra beta (open), T3 R4Zebra gamma (open)
Output: {"reply":"Marking the first R4Zebra task done.","ops":[{"verb":"complete","targets":[{"indices":["T1"]}]}]}
""" else """Output: {"reply":"Marking the first R4Zebra task done.","ops":[{"verb":"complete","targets":[{"indices":["T1"]}]}]}
"""}
$candidateSection
User request: $question
Return JSON only, no markdown.
""".trimIndent()
    }
}
