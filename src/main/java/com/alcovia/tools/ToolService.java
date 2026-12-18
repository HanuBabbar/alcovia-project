package com.alcovia.tools;

import com.alcovia.tools.Models.CallerContext;
import com.alcovia.tools.Models.Faq;
import com.alcovia.tools.Models.Goal;
import com.alcovia.tools.Models.Milestone;
import com.alcovia.tools.Models.ProgressLog;
import com.alcovia.tools.Models.Roadmap;
import com.alcovia.tools.Models.SessionRecord;
import com.alcovia.tools.Models.Student;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Implements all eight assistant tools. Every public method routes identity
 * and access checks through {@link AuthService} and uses {@link DataStore#now()}.
 */
@Service
public class ToolService {

    private static final DateTimeFormatter ISO_DATE_STRICT =
            DateTimeFormatter.ofPattern("uuuu-MM-dd").withResolverStyle(ResolverStyle.STRICT);
    private static final Pattern QUOTED_PHRASE = Pattern.compile("'([^']+)'");

    private static final Set<String> STOP_WORDS = Set.of(
            "a", "an", "the", "is", "are", "was", "were", "do", "does", "did",
            "can", "could", "should", "would", "what", "when", "where", "how",
            "why", "which", "who", "i", "my", "me", "we", "our", "you", "your",
            "to", "of", "in", "on", "for", "with", "at", "by", "from", "if",
            "there", "this", "that", "it", "be", "have", "has", "get", "any",
            "about", "much", "many", "long", "often", "happens"
    );

    private static final Map<String, String> SYNONYMS = Map.ofEntries(
            Map.entry("rescheduling", "reschedule"),
            Map.entry("rescheduled", "reschedule"),
            Map.entry("move", "reschedule"),
            Map.entry("moving", "reschedule"),
            Map.entry("postpone", "reschedule"),
            Map.entry("refunds", "refund"),
            Map.entry("money", "refund"),
            Map.entry("sessions", "session"),
            Map.entry("mentors", "mentor"),
            Map.entry("coaches", "coach"),
            Map.entry("parents", "parent"),
            Map.entry("students", "student"),
            Map.entry("workshops", "workshop"),
            Map.entry("payments", "payment"),
            Map.entry("pay", "payment"),
            Map.entry("fees", "fee"),
            Map.entry("discount", "discount"),
            Map.entry("discounts", "discount"),
            Map.entry("siblings", "sibling"),
            Map.entry("paused", "pause"),
            Map.entry("pausing", "pause"),
            Map.entry("break", "break"),
            Map.entry("holiday", "break"),
            Map.entry("holidays", "break"),
            Map.entry("winter", "winter"),
            Map.entry("missed", "miss"),
            Map.entry("misses", "miss"),
            Map.entry("missing", "miss"),
            Map.entry("duration", "long"),
            Map.entry("minutes", "long"),
            Map.entry("reports", "report"),
            Map.entry("hours", "hour"),
            Map.entry("universities", "university"),
            Map.entry("college", "university"),
            Map.entry("applications", "application"),
            Map.entry("certificates", "certificate"),
            Map.entry("escalations", "escalation"),
            Map.entry("renewals", "renewal"),
            Map.entry("privacy", "protect"),
            Map.entry("protected", "protect"),
            Map.entry("data", "data"),
            Map.entry("contact", "contact"),
            Map.entry("reach", "contact"),
            Map.entry("message", "contact"),
            Map.entry("support", "support"),
            Map.entry("whatsapp", "whatsapp"),
            Map.entry("instalment", "instalment"),
            Map.entry("instalments", "instalment"),
            Map.entry("installment", "instalment"),
            Map.entry("installments", "instalment")
    );

    private static final List<String> PENDING_HINTS = List.of(
            "still pending", "not submitted", "not done", "incomplete", "not completed", "not finished"
    );

    private final DataStore dataStore;
    private final AuthService authService;

    public ToolService(DataStore dataStore, AuthService authService) {
        this.dataStore = dataStore;
        this.authService = authService;
    }

    public Object dispatch(String toolName, String callerId, String role, JsonNode args) {
        if (args == null || args.isNull()) {
            args = tools.jackson.databind.node.JsonNodeFactory.instance.objectNode();
        } else if (!args.isObject()) {
            throw ToolException.invalidRequest("Field 'args' must be a JSON object.");
        }

        CallerContext caller = authService.authenticate(callerId, role);

        return switch (toolName) {
            case "list_students" -> listStudents(caller, args);
            case "get_roadmap" -> getRoadmap(caller, args);
            case "list_sessions" -> listSessions(caller, args);
            case "get_progress" -> getProgress(caller, args);
            case "search_faqs" -> searchFaqs(caller, args);
            case "reschedule_session" -> rescheduleSession(caller, args);
            case "escalate_to_coach" -> escalateToCoach(caller, args);
            case "log_feedback" -> logFeedback(caller, args);
            default -> throw ToolException.notFound("Unknown tool '" + toolName + "'. Call GET /tools to list available tools.");
        };
    }

    /** Tool 1: list_students(name?) */
    private Map<String, Object> listStudents(CallerContext caller, JsonNode args) {
        String nameFilter = optionalString(args, "name");
        String normalizedFilter = nameFilter == null
                ? null
                : nameFilter.trim().toLowerCase(Locale.ROOT).replaceAll("\\s+", " ");
        if (normalizedFilter != null && normalizedFilter.isEmpty()) {
            normalizedFilter = null;
        }

        List<Map<String, Object>> result = new ArrayList<>();
        List<String> sortedIds = new ArrayList<>(caller.allowedStudentIds());
        sortedIds.sort(Comparator.naturalOrder());

        for (String id : sortedIds) {
            Student s = dataStore.getStudent(id);
            if (s == null) {
                continue;
            }
            if (normalizedFilter != null
                    && !s.name().toLowerCase(Locale.ROOT).contains(normalizedFilter)) {
                continue;
            }
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("student_id", s.studentId());
            row.put("name", s.name());
            row.put("grade", s.grade());
            row.put("coach_id", s.coachId());
            row.put("status", s.status());
            result.add(row);
        }

        return Map.of("students", result);
    }

    /** Tool 2: get_roadmap(student_id) */
    private Map<String, Object> getRoadmap(CallerContext caller, JsonNode args) {
        Student student = authService.requireStudentAccess(caller, requiredString(args, "student_id"));
        Roadmap roadmap = dataStore.getRoadmap(student.studentId());
        if (roadmap == null) {
            throw ToolException.notFound(
                    "No roadmap exists yet for student " + student.studentId()
                            + " (joined on " + student.joinedOn() + ").");
        }

        List<Map<String, Object>> goalsJson = new ArrayList<>();
        for (Goal goal : roadmap.goals()) {
            List<Map<String, Object>> milestonesJson = new ArrayList<>();
            for (Milestone m : goal.milestones()) {
                Map<String, Object> mMap = new LinkedHashMap<>();
                mMap.put("milestone_id", m.milestoneId());
                mMap.put("title", m.title());
                mMap.put("status", m.status());
                mMap.put("due_date", m.dueDate());
                milestonesJson.add(mMap);
            }
            Map<String, Object> gMap = new LinkedHashMap<>();
            gMap.put("goal_id", goal.goalId());
            gMap.put("title", goal.title());
            gMap.put("milestones", milestonesJson);
            goalsJson.add(gMap);
        }

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("student_id", roadmap.studentId());
        data.put("updated_at", roadmap.updatedAt().toString());
        data.put("goals", goalsJson);

        List<Map<String, Object>> warnings = detectRoadmapConflicts(roadmap, dataStore.getProgressLogs(student.studentId()));
        if (!warnings.isEmpty()) {
            data.put("warnings", warnings);
        }
        return data;
    }

    /**
     * Flags newer progress logs that contradict milestones marked "done"
     * (e.g. ST002's L057 on 2026-12-18 says 'Build the first prototype' is still pending).
     */
    private List<Map<String, Object>> detectRoadmapConflicts(Roadmap roadmap, List<ProgressLog> logs) {
        List<Map<String, Object>> warnings = new ArrayList<>();
        for (ProgressLog log : logs) {
            if (!log.date().isAfter(roadmap.updatedAt())) {
                continue;
            }
            String lowerText = log.text().toLowerCase(Locale.ROOT);
            boolean mentionsPending = PENDING_HINTS.stream().anyMatch(lowerText::contains);
            if (!mentionsPending) {
                continue;
            }
            List<String> referenced = new ArrayList<>();
            Matcher matcher = QUOTED_PHRASE.matcher(log.text());
            while (matcher.find()) {
                referenced.add(matcher.group(1).toLowerCase(Locale.ROOT));
            }
            for (Goal goal : roadmap.goals()) {
                for (Milestone m : goal.milestones()) {
                    if (!"done".equalsIgnoreCase(m.status())) {
                        continue;
                    }
                    String mTitle = m.title().toLowerCase(Locale.ROOT);
                    boolean matches = referenced.contains(mTitle) || lowerText.contains(mTitle);
                    if (matches) {
                        Map<String, Object> w = new LinkedHashMap<>();
                        w.put("type", "milestone_status_conflict");
                        w.put("milestone_id", m.milestoneId());
                        w.put("roadmap_updated_at", roadmap.updatedAt().toString());
                        w.put("log_id", log.logId());
                        w.put("log_date", log.date().toString());
                        w.put("message", "Roadmap (updated " + roadmap.updatedAt() + ") marks '" + m.title()
                                + "' as done, but newer progress log " + log.logId() + " (" + log.date()
                                + ") says: " + log.text());
                        warnings.add(w);
                    }
                }
            }
        }
        return warnings;
    }

    /** Tool 3: list_sessions(student_id, status?) */
    private Map<String, Object> listSessions(CallerContext caller, JsonNode args) {
        Student student = authService.requireStudentAccess(caller, requiredString(args, "student_id"));
        String statusFilter = optionalString(args, "status");
        if (statusFilter != null) {
            statusFilter = statusFilter.trim().toLowerCase(Locale.ROOT);
            if (statusFilter.isEmpty()) {
                statusFilter = null;
            } else if (!"upcoming".equals(statusFilter) && !"past".equals(statusFilter)) {
                throw ToolException.invalidRequest(
                        "Invalid status '" + statusFilter + "'. Expected 'upcoming', 'past', or omit it for all sessions.");
            }
        }

        OffsetDateTime now = dataStore.now();
        boolean includeInternal = authService.canViewInternalContent(caller);

        List<SessionRecord> matching = new ArrayList<>();
        for (SessionRecord s : dataStore.allSessions()) {
            if (!s.studentId().equals(student.studentId())) {
                continue;
            }
            if ("upcoming".equals(statusFilter)) {
                if ("cancelled".equals(s.status()) || s.start().isBefore(now)) {
                    continue;
                }
            } else if ("past".equals(statusFilter)) {
                if ("cancelled".equals(s.status()) || !s.start().isBefore(now)) {
                    continue;
                }
            }
            matching.add(s);
        }

        matching.sort(Comparator
                .comparing((SessionRecord s) -> s.start().toInstant())
                .thenComparing(SessionRecord::sessionId));

        List<Map<String, Object>> out = new ArrayList<>();
        for (SessionRecord s : matching) {
            out.add(toSessionView(s, includeInternal, now));
        }
        return Map.of("sessions", out);
    }

    /** Tool 4: get_progress(student_id, from?, to?) */
    private Map<String, Object> getProgress(CallerContext caller, JsonNode args) {
        Student student = authService.requireStudentAccess(caller, requiredString(args, "student_id"));
        LocalDate from = parseOptionalIsoDate(args, "from");
        LocalDate to = parseOptionalIsoDate(args, "to");
        if (from != null && to != null && from.isAfter(to)) {
            throw ToolException.invalidRequest("'from' date (" + from + ") cannot be after 'to' date (" + to + ").");
        }

        List<Map<String, Object>> entries = new ArrayList<>();
        for (ProgressLog log : dataStore.getProgressLogs(student.studentId())) {
            if (from != null && log.date().isBefore(from)) {
                continue;
            }
            if (to != null && log.date().isAfter(to)) {
                continue;
            }
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("log_id", log.logId());
            row.put("student_id", log.studentId());
            row.put("date", log.date().toString());
            row.put("text", log.text());
            entries.add(row);
        }
        return Map.of("entries", entries);
    }

    /** Tool 5: search_faqs(query) */
    private Map<String, Object> searchFaqs(CallerContext caller, JsonNode args) {
        String query = requiredString(args, "query");
        boolean includeInternal = authService.canViewInternalContent(caller);

        Set<String> queryTokens = tokenize(query);
        String normalizedQuery = query.trim().toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9\\s]", " ")
                .replaceAll("\\s+", " ");

        record ScoredFaq(Faq faq, int score) {}
        List<ScoredFaq> scored = new ArrayList<>();

        for (Faq faq : dataStore.activeFaqs()) {
            if ("internal".equals(faq.audience()) && !includeInternal) {
                continue;
            }
            int score = scoreFaq(faq, queryTokens, normalizedQuery);
            if (score > 0) {
                scored.add(new ScoredFaq(faq, score));
            }
        }

        scored.sort(Comparator
                .comparingInt(ScoredFaq::score).reversed()
                .thenComparing(sf -> sf.faq().updatedAt(), Comparator.reverseOrder())
                .thenComparing(sf -> sf.faq().faqId()));

        List<Map<String, Object>> results = new ArrayList<>();
        for (ScoredFaq sf : scored) {
            Faq f = sf.faq();
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("faq_id", f.faqId());
            row.put("question", f.question());
            row.put("answer", f.answer());
            row.put("updated_at", f.updatedAt().toString());
            results.add(row);
        }
        return Map.of("results", results);
    }

    /** Tool 6: reschedule_session(session_id, new_datetime) */
    private Map<String, Object> rescheduleSession(CallerContext caller, JsonNode args) {
        String rawSessionId = requiredString(args, "session_id");
        String rawNewDatetime = requiredString(args, "new_datetime");

        // Enforce authorization BEFORE checking session state/date so callers cannot probe others' sessions.
        synchronized (dataStore) {
            SessionRecord session = authService.requireSessionAccess(caller, rawSessionId);

            OffsetDateTime newStart;
            try {
                newStart = OffsetDateTime.parse(rawNewDatetime.trim())
                        .atZoneSameInstant(dataStore.zoneId())
                        .toOffsetDateTime();
            } catch (DateTimeParseException e) {
                throw ToolException.invalidRequest(
                        "Invalid new_datetime '" + rawNewDatetime.trim()
                                + "'. Use ISO-8601 format with timezone offset, e.g. 2026-12-28T17:30:00+05:30.");
            }

            OffsetDateTime now = dataStore.now();

            if ("cancelled".equals(session.status())) {
                throw ToolException.invalidRequest("Cannot reschedule session " + session.sessionId() + " because it is cancelled.");
            }
            if (!"scheduled".equals(session.status())) {
                throw ToolException.invalidRequest(
                        "Cannot reschedule session " + session.sessionId() + " because its status is '" + session.status() + "'.");
            }
            if (session.start().isBefore(now)) {
                throw ToolException.invalidRequest(
                        "Cannot reschedule session " + session.sessionId() + " because it has already passed (" + session.start() + ").");
            }
            long noticeMinutes = Duration.between(now.toInstant(), session.start().toInstant()).toMinutes();
            if (noticeMinutes < DataStore.RESCHEDULE_NOTICE_HOURS * 60L) {
                throw ToolException.invalidRequest(
                        "Cannot reschedule session " + session.sessionId() + ": requires at least "
                                + DataStore.RESCHEDULE_NOTICE_HOURS + " hours' notice before start time.");
            }
            if (!newStart.isAfter(now)) {
                throw ToolException.invalidRequest("new_datetime must be in the future (after " + now + ").");
            }
            if (newStart.toInstant().equals(session.start().toInstant())) {
                throw ToolException.invalidRequest("new_datetime is the same as the current session time.");
            }

            LocalDate targetDate = newStart.toLocalDate();
            if (!targetDate.isBefore(DataStore.WINTER_BREAK_START) && !targetDate.isAfter(DataStore.WINTER_BREAK_END)) {
                throw ToolException.invalidRequest(
                        "Cannot reschedule to " + targetDate + ": there are no sessions during the winter break ("
                                + DataStore.WINTER_BREAK_START + " to " + DataStore.WINTER_BREAK_END + ").");
            }

            YearMonth currentMonth = YearMonth.from(now);
            int used = dataStore.rescheduleCountForMonth(session.studentId(), currentMonth);
            if (used >= DataStore.MAX_RESCHEDULES_PER_MONTH) {
                throw ToolException.invalidRequest(
                        "Student " + session.studentId() + " has already reached the maximum of "
                                + DataStore.MAX_RESCHEDULES_PER_MONTH + " reschedules for " + currentMonth + ".");
            }

            Instant newStartInst = newStart.toInstant();
            Instant newEndInst = newStartInst.plus(Duration.ofMinutes(session.durationMin()));
            for (SessionRecord other : dataStore.allSessions()) {
                if (other.sessionId().equals(session.sessionId()) || "cancelled".equals(other.status())) {
                    continue;
                }
                Instant otherStart = other.start().toInstant();
                Instant otherEnd = otherStart.plus(Duration.ofMinutes(other.durationMin()));
                boolean overlaps = newStartInst.isBefore(otherEnd) && otherStart.isBefore(newEndInst);
                if (!overlaps) {
                    continue;
                }
                if (other.studentId().equals(session.studentId())) {
                    throw ToolException.invalidRequest(
                            "Cannot reschedule to " + newStart + ": overlaps with another session for this student.");
                }
                if (other.mentorId().equals(session.mentorId())) {
                    // Do not leak the other student's identity or session ID.
                    throw ToolException.invalidRequest(
                            "Cannot reschedule to " + newStart + ": mentor " + session.mentorName()
                                    + " is unavailable at that time.");
                }
            }

            OffsetDateTime oldStart = session.start();
            session.setStart(newStart);
            dataStore.incrementRescheduleCount(session.studentId(), currentMonth);

            Map<String, Object> logEntry = new LinkedHashMap<>();
            logEntry.put("timestamp", now.format(DateTimeFormatter.ISO_OFFSET_DATE_TIME));
            logEntry.put("action", "reschedule_session");
            logEntry.put("caller_id", caller.callerId());
            logEntry.put("role", caller.role().wireName());
            logEntry.put("session_id", session.sessionId());
            logEntry.put("student_id", session.studentId());
            logEntry.put("old_start", oldStart.format(DateTimeFormatter.ISO_OFFSET_DATE_TIME));
            logEntry.put("new_start", newStart.format(DateTimeFormatter.ISO_OFFSET_DATE_TIME));
            dataStore.appendActionLog(logEntry);

            return Map.of("session", toSessionView(session, authService.canViewInternalContent(caller), now));
        }
    }

    /** Tool 7: escalate_to_coach(student_id, reason, summary) */
    private Map<String, Object> escalateToCoach(CallerContext caller, JsonNode args) {
        Student student = authService.requireStudentAccess(caller, requiredString(args, "student_id"));
        String reason = requiredString(args, "reason");
        String summary = requiredString(args, "summary");

        if (reason.length() > 100) {
            throw ToolException.invalidRequest("Field 'reason' must be 100 characters or fewer.");
        }
        if (summary.length() > 2000) {
            throw ToolException.invalidRequest("Field 'summary' must be 2000 characters or fewer.");
        }

        synchronized (dataStore) {
            String taskId = dataStore.nextTaskId();
            Map<String, Object> logEntry = new LinkedHashMap<>();
            logEntry.put("timestamp", dataStore.now().format(DateTimeFormatter.ISO_OFFSET_DATE_TIME));
            logEntry.put("action", "escalate_to_coach");
            logEntry.put("task_id", taskId);
            logEntry.put("caller_id", caller.callerId());
            logEntry.put("role", caller.role().wireName());
            logEntry.put("student_id", student.studentId());
            logEntry.put("coach_id", student.coachId());
            logEntry.put("reason", reason);
            logEntry.put("summary", summary);
            dataStore.appendActionLog(logEntry);

            Map<String, Object> task = new LinkedHashMap<>();
            task.put("task_id", taskId);
            task.put("student_id", student.studentId());
            task.put("coach_id", student.coachId());
            task.put("reason", reason);
            return Map.of("task", task);
        }
    }

    /** Tool 8: log_feedback(student_id, text) */
    private Map<String, Object> logFeedback(CallerContext caller, JsonNode args) {
        Student student = authService.requireStudentAccess(caller, requiredString(args, "student_id"));
        String text = requiredString(args, "text");

        if (text.length() > 2000) {
            throw ToolException.invalidRequest("Field 'text' must be 2000 characters or fewer.");
        }

        synchronized (dataStore) {
            String feedbackId = dataStore.nextFeedbackId();
            Map<String, Object> logEntry = new LinkedHashMap<>();
            logEntry.put("timestamp", dataStore.now().format(DateTimeFormatter.ISO_OFFSET_DATE_TIME));
            logEntry.put("action", "log_feedback");
            logEntry.put("feedback_id", feedbackId);
            logEntry.put("caller_id", caller.callerId());
            logEntry.put("role", caller.role().wireName());
            logEntry.put("student_id", student.studentId());
            logEntry.put("text", text);
            dataStore.appendActionLog(logEntry);

            Map<String, Object> feedback = new LinkedHashMap<>();
            feedback.put("feedback_id", feedbackId);
            feedback.put("student_id", student.studentId());
            return Map.of("feedback", feedback);
        }
    }

    private Map<String, Object> toSessionView(SessionRecord s, boolean includeInternal, OffsetDateTime now) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("session_id", s.sessionId());
        row.put("student_id", s.studentId());
        row.put("type", s.type());
        row.put("mentor_name", s.mentorName());
        row.put("start", s.start().format(DateTimeFormatter.ISO_OFFSET_DATE_TIME));
        row.put("duration_min", s.durationMin());
        row.put("status", s.status());
        row.put("summary", s.summaryForFamily());

        if (includeInternal) {
            row.put("internal_note", s.internalNote());
        }

        if ("scheduled".equals(s.status()) && s.start().isBefore(now)) {
            row.put("status_note", "This session is in the past but is still marked 'scheduled' in the records.");
        } else if ("scheduled".equals(s.status())
                && !s.start().toLocalDate().isBefore(DataStore.WINTER_BREAK_START)
                && !s.start().toLocalDate().isAfter(DataStore.WINTER_BREAK_END)) {
            row.put("status_note", "This session falls during the winter break (30 Dec to 3 Jan); confirm with coach.");
        }
        return row;
    }

    private int scoreFaq(Faq faq, Set<String> queryTokens, String normalizedQuery) {
        String normQ = faq.question().toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9\\s]", " ").replaceAll("\\s+", " ");
        String normA = faq.answer().toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9\\s]", " ").replaceAll("\\s+", " ");

        int score = 0;
        if (!normalizedQuery.isEmpty() && normQ.contains(normalizedQuery)) {
            score += 10;
        } else if (!normalizedQuery.isEmpty() && normA.contains(normalizedQuery)) {
            score += 5;
        }

        Set<String> qTokens = tokenize(faq.question());
        Set<String> aTokens = tokenize(faq.answer());
        Set<String> cTokens = tokenize(faq.category());

        for (String token : queryTokens) {
            if (qTokens.contains(token)) {
                score += 4;
            }
            if (aTokens.contains(token)) {
                score += 2;
            }
            if (cTokens.contains(token)) {
                score += 1;
            }
        }
        return score;
    }

    private Set<String> tokenize(String text) {
        Set<String> tokens = new LinkedHashSet<>();
        String cleaned = text.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9\\s]", " ");
        for (String raw : cleaned.split("\\s+")) {
            if (raw.isEmpty() || STOP_WORDS.contains(raw)) {
                continue;
            }
            String mapped = SYNONYMS.getOrDefault(raw, raw);
            if (mapped.length() > 3 && mapped.endsWith("s") && !mapped.endsWith("ss")) {
                mapped = mapped.substring(0, mapped.length() - 1);
            }
            tokens.add(mapped);
        }
        return tokens;
    }

    private static String requiredString(JsonNode args, String field) {
        JsonNode node = args.get(field);
        if (node == null || node.isNull() || !node.isString() || node.asString().isBlank()) {
            throw ToolException.invalidRequest("Missing or invalid required string argument '" + field + "'.");
        }
        return node.asString().trim();
    }

    private static String optionalString(JsonNode args, String field) {
        JsonNode node = args.get(field);
        if (node == null || node.isNull()) {
            return null;
        }
        if (!node.isString()) {
            throw ToolException.invalidRequest("Argument '" + field + "' must be a string.");
        }
        return node.asString();
    }

    private static LocalDate parseOptionalIsoDate(JsonNode args, String field) {
        String raw = optionalString(args, field);
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return LocalDate.parse(raw.trim(), ISO_DATE_STRICT);
        } catch (DateTimeParseException e) {
            throw ToolException.invalidRequest(
                    "Invalid date '" + raw.trim() + "' for argument '" + field + "'. Expected YYYY-MM-DD.");
        }
    }
}
