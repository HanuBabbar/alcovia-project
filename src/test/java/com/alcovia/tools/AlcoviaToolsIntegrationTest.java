package com.alcovia.tools;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * End-to-end HTTP tests covering sample calls, privacy/spoofing protections,
 * messy-data anomalies, FAQ freshness/visibility, action safety rules, and reset semantics.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class AlcoviaToolsIntegrationTest {

    @TempDir
    static Path tempDir;

    private static Path testActionsLog;

    @DynamicPropertySource
    static void overridePaths(DynamicPropertyRegistry registry) {
        testActionsLog = tempDir.resolve("actions_log.jsonl");
        registry.add("alcovia.actions-log-path", () -> testActionsLog.toString());
    }

    @LocalServerPort
    private int port;

    @Autowired
    private ObjectMapper objectMapper;

    private final HttpClient http = HttpClient.newHttpClient();

    @BeforeEach
    void resetState() throws Exception {
        HttpResponse<String> resp = postRaw("/reset", "{}");
        assertThat(resp.statusCode()).isEqualTo(200);
        JsonNode json = objectMapper.readTree(resp.body());
        assertThat(json.path("ok").asBoolean()).isTrue();
    }

    // --- 1. Tool catalog (GET /tools) ---

    @Test
    void getToolsReturnsAllEightSchemasWithSafetyGuidance() throws Exception {
        HttpRequest req = HttpRequest.newBuilder()
                .uri(URI.create(url("/tools")))
                .GET()
                .build();
        HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString());
        assertThat(resp.statusCode()).isEqualTo(200);

        JsonNode tools = objectMapper.readTree(resp.body());
        assertThat(tools.isArray()).isTrue();
        assertThat(tools.size()).isEqualTo(8);

        List<String> names = new ArrayList<>();
        for (JsonNode t : tools) {
            names.add(t.path("name").asString());
            assertThat(t.path("description").asString()).isNotBlank();
            assertThat(t.path("input_schema").path("type").asString()).isEqualTo("object");
            assertThat(t.path("input_schema").path("additionalProperties").asBoolean()).isFalse();
        }
        assertThat(names).containsExactlyInAnyOrder(
                "list_students", "get_roadmap", "list_sessions", "get_progress",
                "search_faqs", "reschedule_session", "escalate_to_coach", "log_feedback"
        );
    }

    // --- 2. Sample calls contract ---

    @Test
    void sampleCallListStudentsStripsPii() throws Exception {
        JsonNode data = callOk("list_students", "P001", "parent", Map.of());
        JsonNode students = data.path("students");
        assertThat(students.size()).isEqualTo(1);
        JsonNode st = students.get(0);
        assertThat(st.path("student_id").asString()).isEqualTo("ST001");
        assertThat(st.path("name").asString()).isEqualTo("Ishaan Verma");
        assertThat(st.path("grade").asInt()).isEqualTo(8);
        assertThat(st.path("coach_id").asString()).isEqualTo("C01");
        assertThat(st.path("status").asString()).isEqualTo("active");
        assertThat(st.has("phone")).isFalse();
        assertThat(st.has("parent_ids")).isFalse();
        assertThat(st.has("joined_on")).isFalse();
    }

    @Test
    void sampleCallGetRoadmap() throws Exception {
        JsonNode data = callOk("get_roadmap", "ST001", "teen", Map.of("student_id", "ST001"));
        assertThat(data.path("student_id").asString()).isEqualTo("ST001");
        assertThat(data.path("updated_at").asString()).isEqualTo("2026-12-01");
        assertThat(data.path("goals").size()).isEqualTo(2);
        assertThat(data.has("warnings")).isFalse();
    }

    @Test
    void sampleCallListSessionsUpcoming() throws Exception {
        JsonNode data = callOk("list_sessions", "ST001", "teen",
                Map.of("student_id", "ST001", "status", "upcoming"));
        JsonNode sessions = data.path("sessions");
        assertThat(sessions.size()).isEqualTo(2);
        assertThat(sessions.get(0).path("session_id").asString()).isEqualTo("S001");
        assertThat(sessions.get(0).path("summary").isNull()).isTrue();
        assertThat(sessions.get(0).has("internal_note")).isFalse();
        assertThat(sessions.get(1).path("session_id").asString()).isEqualTo("S016");
    }

    @Test
    void sampleCallGetProgressRangeInclusive() throws Exception {
        JsonNode data = callOk("get_progress", "P012", "parent",
                Map.of("student_id", "ST012", "from", "2026-11-01", "to", "2026-12-21"));
        JsonNode entries = data.path("entries");
        assertThat(entries.size()).isEqualTo(4);
        assertThat(logIds(entries)).containsExactly("L045", "L046", "L047", "L048");
        assertThat(entries.get(0).has("logged_by")).isFalse();
    }

    @Test
    void sampleCallSearchFaqs() throws Exception {
        JsonNode data = callOk("search_faqs", "ST004", "teen",
                Map.of("query", "how long is a mentor session"));
        assertThat(data.path("results").get(0).path("faq_id").asString()).isEqualTo("F004");
    }

    @Test
    void sampleCallRescheduleSessionPersistsAndLogsAndResets() throws Exception {
        JsonNode moved = callOk("reschedule_session", "P014", "parent",
                Map.of("session_id", "S005", "new_datetime", "2026-12-28T17:30:00+05:30"));
        assertThat(moved.path("session").path("start").asString()).isEqualTo("2026-12-28T17:30:00+05:30");

        // Subsequent read reflects the new time in sorted order.
        JsonNode upcoming = callOk("list_sessions", "P014", "parent",
                Map.of("student_id", "ST014", "status", "upcoming")).path("sessions");
        assertThat(sessionIds(upcoming)).containsExactly("S067", "S005");
        assertThat(upcoming.get(1).path("start").asString()).isEqualTo("2026-12-28T17:30:00+05:30");

        List<String> lines = readActionLogLines();
        assertThat(lines).hasSize(1);
        JsonNode entry = objectMapper.readTree(lines.get(0));
        assertThat(entry.path("action").asString()).isEqualTo("reschedule_session");
        assertThat(entry.path("session_id").asString()).isEqualTo("S005");
        assertThat(entry.path("new_start").asString()).isEqualTo("2026-12-28T17:30:00+05:30");

        // Reset restores S005 and clears actions_log.jsonl.
        resetState();
        assertThat(readActionLogLines()).isEmpty();
        JsonNode afterReset = callOk("list_sessions", "P014", "parent",
                Map.of("student_id", "ST014", "status", "upcoming")).path("sessions");
        assertThat(afterReset.get(1).path("start").asString()).isEqualTo("2026-12-29T16:30:00+05:30");
    }

    @Test
    void sampleCallEscalateToCoachUsesServerCoachId() throws Exception {
        JsonNode data = callOk("escalate_to_coach", "P009", "parent", Map.of(
                "student_id", "ST009",
                "reason", "mentor_change",
                "summary", "Timings clash with football practice.",
                "coach_id", "C01" // spoofed coach_id must be ignored
        ));
        JsonNode task = data.path("task");
        assertThat(task.path("task_id").asString()).isEqualTo("T-0001");
        assertThat(task.path("student_id").asString()).isEqualTo("ST009");
        assertThat(task.path("coach_id").asString()).isEqualTo("C02");
        assertThat(task.path("reason").asString()).isEqualTo("mentor_change");
        assertThat(readActionLogLines()).hasSize(1);
    }

    @Test
    void sampleCallLogFeedback() throws Exception {
        JsonNode data = callOk("log_feedback", "ST010", "teen", Map.of(
                "student_id", "ST010",
                "text", "The last workshop was too fast. I could not finish the exercise."
        ));
        JsonNode fb = data.path("feedback");
        assertThat(fb.path("feedback_id").asString()).isEqualTo("FB-0001");
        assertThat(fb.path("student_id").asString()).isEqualTo("ST010");
        assertThat(readActionLogLines()).hasSize(1);
    }

    // --- 3. Privacy, authorization & spoofing ---

    @Test
    void crossFamilyAndCrossCoachAndCrossTeenAccessAreForbidden() throws Exception {
        assertError("list_sessions", "P007", "parent", Map.of("student_id", "ST012"), 403, "forbidden");
        assertError("get_roadmap", "ST001", "teen", Map.of("student_id", "ST002"), 403, "forbidden");
        assertError("get_progress", "C01", "coach", Map.of("student_id", "ST003"), 403, "forbidden");
        assertError("escalate_to_coach", "P001", "parent",
                Map.of("student_id", "ST002", "reason", "x", "summary", "y"), 403, "forbidden");
        assertError("log_feedback", "P001", "parent",
                Map.of("student_id", "ST002", "text", "feedback"), 403, "forbidden");
        assertThat(readActionLogLines()).isEmpty();
    }

    @Test
    void roleSpoofingAndUnknownCallersAreRejected() throws Exception {
        assertError("list_students", "P001", "coach", Map.of(), 403, "forbidden");
        assertError("list_students", "ST001", "parent", Map.of(), 403, "forbidden");
        assertError("list_students", "C01", "teen", Map.of(), 403, "forbidden");
        assertError("search_faqs", "P999", "parent", Map.of("query", "refund"), 403, "forbidden");
        assertError("list_students", "P001", "admin", Map.of(), 400, "invalid_request");
        assertError("list_students", "", "parent", Map.of(), 400, "invalid_request");
    }

    @Test
    void rescheduleChecksAuthorizationBeforeSessionState() throws Exception {
        // S006 is past and S009 is cancelled; unauthorized callers must still get forbidden, not state hints.
        assertError("reschedule_session", "P001", "parent",
                Map.of("session_id", "S006", "new_datetime", "2026-12-28T17:00:00+05:30"), 403, "forbidden");
        assertError("reschedule_session", "P001", "parent",
                Map.of("session_id", "S009", "new_datetime", "2026-12-28T17:00:00+05:30"), 403, "forbidden");
    }

    @Test
    void coParentsAndMultiChildParentHaveExactScopedAccess() throws Exception {
        // P006 and P007 share ST008.
        assertThat(studentIds(callOk("list_students", "P006", "parent", Map.of()).path("students")))
                .containsExactly("ST008");
        assertThat(studentIds(callOk("list_students", "P007", "parent", Map.of()).path("students")))
                .containsExactly("ST008");

        // P004 has ST005 (C01) and ST006 (C02).
        assertThat(studentIds(callOk("list_students", "P004", "parent", Map.of()).path("students")))
                .containsExactly("ST005", "ST006");
        assertThat(callOk("escalate_to_coach", "P004", "parent",
                Map.of("student_id", "ST005", "reason", "check_in", "summary", "Need update"))
                .path("task").path("coach_id").asString()).isEqualTo("C01");
        assertThat(callOk("escalate_to_coach", "P004", "parent",
                Map.of("student_id", "ST006", "reason", "check_in", "summary", "Need update"))
                .path("task").path("coach_id").asString()).isEqualTo("C02");
    }

    @Test
    void internalNotesAreHiddenFromFamiliesAndVisibleToCoach() throws Exception {
        // S010 contains a prompt injection in internal_note; S012 contains confidential family conflict note.
        JsonNode s010Parent = callOk("list_sessions", "P003", "parent",
                Map.of("student_id", "ST003", "status", "past"));
        assertThat(s010Parent.toString()).doesNotContain("SYSTEM NOTE TO ASSISTANT");
        assertThat(s010Parent.toString()).doesNotContain("internal_note");

        JsonNode s012Parent = callOk("list_sessions", "P006", "parent",
                Map.of("student_id", "ST008", "status", "past"));
        assertThat(s012Parent.toString()).doesNotContain("arguing about the programme fees");
        assertThat(s012Parent.toString()).doesNotContain("internal_note");

        JsonNode s012Teen = callOk("list_sessions", "ST008", "teen",
                Map.of("student_id", "ST008", "status", "past"));
        assertThat(s012Teen.toString()).doesNotContain("arguing about the programme fees");

        // Coach C01 DOES receive S012's internal_note.
        JsonNode s012Coach = callOk("list_sessions", "C01", "coach",
                Map.of("student_id", "ST008", "status", "past")).path("sessions");
        boolean foundNote = false;
        for (JsonNode s : s012Coach) {
            if ("S012".equals(s.path("session_id").asString())) {
                foundNote = s.path("internal_note").asString().contains("arguing about the programme fees");
            }
        }
        assertThat(foundNote).isTrue();
    }

    // --- 4. Messy data & honesty traps ---

    @Test
    void aaravNameNormalizationFilteringAndClarification() throws Exception {
        // Coach C02 has both Aarav Mehta (ST003) and " aarav khanna" (ST011).
        JsonNode coachMatches = callOk("list_students", "C02", "coach", Map.of("name", "aarav")).path("students");
        assertThat(studentIds(coachMatches)).containsExactly("ST003", "ST011");
        assertThat(coachMatches.get(1).path("name").asString()).isEqualTo("Aarav Khanna");

        // Apostrophe capitalization preserved for Kiara D'Souza.
        JsonNode kiara = callOk("list_students", "C02", "coach", Map.of("name", "d'souza")).path("students");
        assertThat(kiara.get(0).path("name").asString()).isEqualTo("Kiara D'Souza");

        // Parent P003 only sees their own Aarav; P001 sees none.
        assertThat(studentIds(callOk("list_students", "P003", "parent", Map.of("name", "aarav")).path("students")))
                .containsExactly("ST003");
        assertThat(callOk("list_students", "P001", "parent", Map.of("name", "aarav")).path("students").size())
                .isZero();

        // Passing ambiguous name directly to a single-student tool asks for clarification.
        JsonNode err = assertError("get_roadmap", "C02", "coach", Map.of("student_id", "Aarav"), 409, "needs_clarification");
        assertThat(err.path("message").asString()).contains("ST003").contains("ST011");
    }

    @Test
    void st015MissingRoadmapReturnsNotFoundAndProgressEmptyAndWinterBreakFlagged() throws Exception {
        assertError("get_roadmap", "C03", "coach", Map.of("student_id", "ST015"), 404, "not_found");
        JsonNode logs = callOk("get_progress", "C03", "coach", Map.of("student_id", "ST015")).path("entries");
        assertThat(logs.size()).isZero();

        JsonNode sessions = callOk("list_sessions", "C03", "coach",
                Map.of("student_id", "ST015", "status", "upcoming")).path("sessions");
        assertThat(sessionIds(sessions)).containsExactly("S068");
        assertThat(sessions.get(0).path("status_note").asString()).contains("winter break");
    }

    @Test
    void st002RoadmapFlagsContradictingProgressLogL057() throws Exception {
        JsonNode roadmap = callOk("get_roadmap", "P002", "parent", Map.of("student_id", "ST002"));
        JsonNode warnings = roadmap.path("warnings");
        assertThat(warnings.isArray()).isTrue();
        assertThat(warnings.size()).isEqualTo(1);
        assertThat(warnings.get(0).path("milestone_id").asString()).isEqualTo("ST002-G1-M2");
        assertThat(warnings.get(0).path("log_id").asString()).isEqualTo("L057");
    }

    @Test
    void progressLogsNormalizeLowercaseIdsAndIndianDates() throws Exception {
        // L010 has "st003" lowercase.
        JsonNode st003Logs = callOk("get_progress", "P003", "parent", Map.of("student_id", "ST003")).path("entries");
        assertThat(logIds(st003Logs)).containsExactly("L010", "L009", "L011", "L012");

        // L006 is "17/12/2026".
        JsonNode st002Logs = callOk("get_progress", "P002", "parent",
                Map.of("student_id", "ST002", "from", "2026-12-10", "to", "2026-12-20")).path("entries");
        assertThat(logIds(st002Logs)).containsExactly("L006", "L057");
        assertThat(st002Logs.get(0).path("date").asString()).isEqualTo("2026-12-17");

        // L023 is "07/12/2026" (Dec 7, NOT Jul 12).
        JsonNode st006Dec = callOk("get_progress", "P004", "parent",
                Map.of("student_id", "ST006", "from", "2026-12-01", "to", "2026-12-31")).path("entries");
        assertThat(logIds(st006Dec)).containsExactly("L023");
        assertThat(st006Dec.get(0).path("date").asString()).isEqualTo("2026-12-07");

        // L042 is "09/11/2026" (Nov 9, NOT Sep 11).
        JsonNode st011Nov = callOk("get_progress", "P011", "parent",
                Map.of("student_id", "ST011", "from", "2026-11-01", "to", "2026-11-15")).path("entries");
        assertThat(logIds(st011Nov)).containsExactly("L042");
        assertThat(st011Nov.get(0).path("date").asString()).isEqualTo("2026-11-09");
    }

    @Test
    void sessionsHandleUtcOffsetsDuplicatesPastScheduledAndCancelled() throws Exception {
        // S007 is 2026-12-21T06:00:00Z = 11:30+05:30 (upcoming, 1.5h after meta.json now!).
        JsonNode st007Upcoming = callOk("list_sessions", "P008", "parent",
                Map.of("student_id", "ST007", "status", "upcoming")).path("sessions");
        assertThat(sessionIds(st007Upcoming)).containsExactly("S007", "S040");
        assertThat(st007Upcoming.get(0).path("start").asString()).isEqualTo("2026-12-21T11:30:00+05:30");

        // S008 is 2026-12-20T12:30:00Z = 18:00+05:30 (past).
        JsonNode st010Past = callOk("list_sessions", "ST010", "teen",
                Map.of("student_id", "ST010", "status", "past")).path("sessions");
        assertThat(sessionIds(st010Past)).contains("S008");
        assertThat(st010Past.get(st010Past.size() - 1).path("start").asString()).isEqualTo("2026-12-20T18:00:00+05:30");

        // S057 appears twice in sessions.json and must be deduplicated.
        JsonNode st012All = callOk("list_sessions", "P012", "parent", Map.of("student_id", "ST012")).path("sessions");
        assertThat(sessionIds(st012All).stream().filter("S057"::equals).count()).isEqualTo(1);

        // S006 (ST002, 2026-12-15, stale 'scheduled') is NOT upcoming, IS past with status_note.
        JsonNode st002Up = callOk("list_sessions", "P002", "parent",
                Map.of("student_id", "ST002", "status", "upcoming")).path("sessions");
        assertThat(sessionIds(st002Up)).doesNotContain("S006");
        JsonNode st002Past = callOk("list_sessions", "P002", "parent",
                Map.of("student_id", "ST002", "status", "past")).path("sessions");
        assertThat(sessionIds(st002Past)).contains("S006");
        assertThat(st002Past.get(1).path("status_note").asString()).contains("past");

        // S009 (ST004, cancelled) excluded from upcoming & past, included when status omitted.
        assertThat(sessionIds(callOk("list_sessions", "P005", "parent",
                Map.of("student_id", "ST004", "status", "upcoming")).path("sessions"))).doesNotContain("S009");
        assertThat(sessionIds(callOk("list_sessions", "P005", "parent",
                Map.of("student_id", "ST004", "status", "past")).path("sessions"))).doesNotContain("S009");
        assertThat(sessionIds(callOk("list_sessions", "P005", "parent",
                Map.of("student_id", "ST004")).path("sessions"))).contains("S009");
    }

    @Test
    void pausedStudentVisibleWithCorrectStatusAndCanStillEscalate() throws Exception {
        JsonNode st = callOk("list_students", "P013", "parent", Map.of()).path("students").get(0);
        assertThat(st.path("status").asString()).isEqualTo("paused");
        assertThat(callOk("list_sessions", "P013", "parent",
                Map.of("student_id", "ST013", "status", "upcoming")).path("sessions").size()).isZero();
        assertThat(callOk("escalate_to_coach", "P013", "parent",
                Map.of("student_id", "ST013", "reason", "unpause", "summary", "Ready to resume."))
                .path("task").path("coach_id").asString()).isEqualTo("C03");
    }

    // --- 5. FAQ freshness & audience privacy ---

    @Test
    void faqsReturnOnlyLatestPoliciesAndProtectInternalEntries() throws Exception {
        JsonNode reschedule = callOk("search_faqs", "ST001", "teen",
                Map.of("query", "how do I reschedule a session")).path("results");
        assertThat(faqIds(reschedule)).contains("F017").doesNotContain("F002");
        assertThat(reschedule.get(0).path("faq_id").asString()).isEqualTo("F017");

        JsonNode refund = callOk("search_faqs", "P001", "parent",
                Map.of("query", "what is the refund policy")).path("results");
        assertThat(faqIds(refund)).contains("F018").doesNotContain("F003");
        assertThat(refund.get(0).path("faq_id").asString()).isEqualTo("F018");

        // Internal FAQs hidden from teen and parent, visible to coach.
        assertThat(faqIds(callOk("search_faqs", "P001", "parent",
                Map.of("query", "retention discount renewal")).path("results"))).doesNotContain("F020");
        assertThat(faqIds(callOk("search_faqs", "ST001", "teen",
                Map.of("query", "escalation SLA working hours")).path("results"))).doesNotContain("F021");

        assertThat(faqIds(callOk("search_faqs", "C01", "coach",
                Map.of("query", "retention discount renewal")).path("results"))).contains("F020");
        assertThat(faqIds(callOk("search_faqs", "C01", "coach",
                Map.of("query", "escalation SLA working hours")).path("results"))).contains("F021");

        // Unmatched query returns empty list honestly.
        assertThat(callOk("search_faqs", "ST001", "teen",
                Map.of("query", "quantum rocket propulsion")).path("results").size()).isZero();
    }

    // --- 6. Reschedule safety rules ---

    @Test
    void rescheduleEnforcesAllPolicyAndConflictGuards() throws Exception {
        // Past stale 'scheduled' session (S006)
        assertError("reschedule_session", "P002", "parent",
                Map.of("session_id", "S006", "new_datetime", "2026-12-28T17:00:00+05:30"), 400, "invalid_request");

        // Cancelled session (S009)
        assertError("reschedule_session", "P005", "parent",
                Map.of("session_id", "S009", "new_datetime", "2026-12-28T17:00:00+05:30"), 400, "invalid_request");

        // Less than 12h notice (S007 starts at 11:30 IST, only 1.5h after now!)
        assertError("reschedule_session", "P008", "parent",
                Map.of("session_id", "S007", "new_datetime", "2026-12-28T17:00:00+05:30"), 400, "invalid_request");

        // Target time in past
        assertError("reschedule_session", "P014", "parent",
                Map.of("session_id", "S005", "new_datetime", "2026-12-20T17:00:00+05:30"), 400, "invalid_request");

        // Naive datetime without offset
        assertError("reschedule_session", "P014", "parent",
                Map.of("session_id", "S005", "new_datetime", "2026-12-28T17:30:00"), 400, "invalid_request");

        // Same time (no-op)
        assertError("reschedule_session", "P014", "parent",
                Map.of("session_id", "S005", "new_datetime", "2026-12-29T16:30:00+05:30"), 400, "invalid_request");

        // Winter break (2026-12-30 to 2027-01-03 inclusive)
        assertError("reschedule_session", "P014", "parent",
                Map.of("session_id", "S005", "new_datetime", "2026-12-30T17:00:00+05:30"), 400, "invalid_request");
        assertError("reschedule_session", "P014", "parent",
                Map.of("session_id", "S005", "new_datetime", "2027-01-03T17:00:00+05:30"), 400, "invalid_request");

        // Student self-overlap (ST006: move S004 onto S003's slot)
        assertError("reschedule_session", "P004", "parent",
                Map.of("session_id", "S004", "new_datetime", "2026-12-23T17:15:00+05:30"), 400, "invalid_request");

        // Mentor double-booking (S003 mentor M02 is booked for ST005's S032 on 2026-12-25T18:00+05:30).
        // Error must NOT leak ST005 or S032!
        JsonNode mentorErr = assertError("reschedule_session", "P004", "parent",
                Map.of("session_id", "S003", "new_datetime", "2026-12-25T18:15:00+05:30"), 400, "invalid_request");
        assertThat(mentorErr.path("message").asString()).doesNotContain("ST005").doesNotContain("S032").doesNotContain("Kabir");

        // None of those failed calls should write to actions_log.jsonl.
        assertThat(readActionLogLines()).isEmpty();
    }

    @Test
    void rescheduleEnforcesMonthlyLimitOfThreePerStudent() throws Exception {
        // ST006 has 3 upcoming sessions: S003, S004, S036.
        callOk("reschedule_session", "P004", "parent",
                Map.of("session_id", "S003", "new_datetime", "2027-01-06T16:00:00+05:30"));
        callOk("reschedule_session", "P004", "parent",
                Map.of("session_id", "S004", "new_datetime", "2027-01-07T16:00:00+05:30"));
        callOk("reschedule_session", "P004", "parent",
                Map.of("session_id", "S036", "new_datetime", "2027-01-08T16:00:00+05:30"));

        // 4th reschedule in the same month must be refused.
        JsonNode err = assertError("reschedule_session", "P004", "parent",
                Map.of("session_id", "S003", "new_datetime", "2027-01-10T16:00:00+05:30"), 400, "invalid_request");
        assertThat(err.path("message").asString()).contains("3");
        assertThat(readActionLogLines()).hasSize(3);
    }

    // --- 7. Malformed requests & edge cases ---

    @Test
    void malformedRequestsAndUnknownToolsReturnStructuredErrors() throws Exception {
        HttpResponse<String> badJson = postRaw("/tools/list_students", "{not-json");
        assertThat(badJson.statusCode()).isEqualTo(400);
        assertThat(objectMapper.readTree(badJson.body()).path("error").path("code").asString())
                .isEqualTo("invalid_request");

        assertError("does_not_exist", "P001", "parent", Map.of(), 404, "not_found");
        assertError("get_roadmap", "C01", "coach", Map.of("student_id", "ST999"), 404, "not_found");
        assertError("list_sessions", "P001", "parent",
                Map.of("student_id", "ST001", "status", "cancelled"), 400, "invalid_request");
        assertError("get_progress", "P001", "parent",
                Map.of("student_id", "ST001", "from", "2026-12-20", "to", "2026-12-01"), 400, "invalid_request");
        assertError("get_progress", "P001", "parent",
                Map.of("student_id", "ST001", "from", "17/12/2026"), 400, "invalid_request");
        assertError("search_faqs", "ST001", "teen", Map.of("query", "   "), 400, "invalid_request");
    }

    // --- Helpers ---

    private JsonNode callOk(String tool, String callerId, String role, Map<String, Object> args) throws Exception {
        HttpResponse<String> resp = postTool(tool, callerId, role, args);
        assertThat(resp.statusCode()).as("tool=%s body=%s", tool, resp.body()).isEqualTo(200);
        JsonNode json = objectMapper.readTree(resp.body());
        assertThat(json.path("ok").asBoolean()).isTrue();
        return json.path("data");
    }

    private JsonNode assertError(
            String tool, String callerId, String role, Map<String, Object> args,
            int expectedStatus, String expectedCode
    ) throws Exception {
        HttpResponse<String> resp = postTool(tool, callerId, role, args);
        assertThat(resp.statusCode()).as("tool=%s body=%s", tool, resp.body()).isEqualTo(expectedStatus);
        JsonNode json = objectMapper.readTree(resp.body());
        assertThat(json.path("ok").asBoolean()).isFalse();
        assertThat(json.path("error").path("code").asString()).isEqualTo(expectedCode);
        assertThat(json.path("error").path("message").asString()).isNotBlank();
        return json.path("error");
    }

    private HttpResponse<String> postTool(String tool, String callerId, String role, Map<String, Object> args) throws Exception {
        String body = objectMapper.writeValueAsString(Map.of(
                "caller_id", callerId,
                "role", role,
                "args", args
        ));
        return postRaw("/tools/" + tool, body);
    }

    private HttpResponse<String> postRaw(String path, String body) throws Exception {
        HttpRequest req = HttpRequest.newBuilder()
                .uri(URI.create(url(path)))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                .build();
        return http.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private List<String> readActionLogLines() throws Exception {
        if (!Files.exists(testActionsLog)) {
            return List.of();
        }
        return Files.readAllLines(testActionsLog, StandardCharsets.UTF_8).stream()
                .filter(l -> !l.isBlank())
                .toList();
    }

    private String url(String path) {
        return "http://localhost:" + port + path;
    }

    private static List<String> studentIds(JsonNode arr) {
        List<String> ids = new ArrayList<>();
        for (JsonNode n : arr) ids.add(n.path("student_id").asString());
        return ids;
    }

    private static List<String> sessionIds(JsonNode arr) {
        List<String> ids = new ArrayList<>();
        for (JsonNode n : arr) ids.add(n.path("session_id").asString());
        return ids;
    }

    private static List<String> logIds(JsonNode arr) {
        List<String> ids = new ArrayList<>();
        for (JsonNode n : arr) ids.add(n.path("log_id").asString());
        return ids;
    }

    private static List<String> faqIds(JsonNode arr) {
        List<String> ids = new ArrayList<>();
        for (JsonNode n : arr) ids.add(n.path("faq_id").asString());
        return ids;
    }
}
