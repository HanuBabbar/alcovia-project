package com.alcovia.tools;

import com.alcovia.tools.Models.Coach;
import com.alcovia.tools.Models.Faq;
import com.alcovia.tools.Models.Goal;
import com.alcovia.tools.Models.Milestone;
import com.alcovia.tools.Models.Parent;
import com.alcovia.tools.Models.ProgressLog;
import com.alcovia.tools.Models.Roadmap;
import com.alcovia.tools.Models.SessionRecord;
import com.alcovia.tools.Models.Student;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.YearMonth;
import java.time.ZoneId;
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

/**
 * Loads, cleans, normalizes, and holds the dataset in memory.
 * All time logic uses {@code meta.json}'s {@code now}, never the system clock.
 * All mutating operations and {@link #reset()} are synchronized on this store.
 */
@Component
public class DataStore {

    public static final int RESCHEDULE_NOTICE_HOURS = 12;
    public static final int MAX_RESCHEDULES_PER_MONTH = 3;
    public static final LocalDate WINTER_BREAK_START = LocalDate.of(2026, 12, 30);
    public static final LocalDate WINTER_BREAK_END = LocalDate.of(2027, 1, 3);

    private static final DateTimeFormatter DMY_STRICT =
            DateTimeFormatter.ofPattern("dd/MM/uuuu").withResolverStyle(ResolverStyle.STRICT);
    private static final DateTimeFormatter ISO_STRICT =
            DateTimeFormatter.ofPattern("uuuu-MM-dd").withResolverStyle(ResolverStyle.STRICT);

    private final ObjectMapper objectMapper;
    private final Path dataDir;
    private final Path actionsLogPath;

    private OffsetDateTime now;
    private ZoneId zoneId;

    private Map<String, Student> students = new LinkedHashMap<>();
    private Map<String, Parent> parents = new LinkedHashMap<>();
    private Map<String, Coach> coaches = new LinkedHashMap<>();
    private Map<String, Roadmap> roadmaps = new LinkedHashMap<>();
    private Map<String, SessionRecord> sessions = new LinkedHashMap<>();
    private Map<String, List<ProgressLog>> progressByStudent = new LinkedHashMap<>();
    private List<Faq> activeFaqs = new ArrayList<>();

    private Map<String, Integer> rescheduleCounts = new HashMap<>();
    private int nextTaskNumber = 1;
    private int nextFeedbackNumber = 1;

    public DataStore(
            ObjectMapper objectMapper,
            @Value("${alcovia.data-dir:data}") String dataDir,
            @Value("${alcovia.actions-log-path:actions_log.jsonl}") String actionsLogPath
    ) {
        this.objectMapper = objectMapper;
        this.dataDir = Path.of(dataDir);
        this.actionsLogPath = Path.of(actionsLogPath);
        loadFromDisk();
    }

    public synchronized void reset() {
        loadFromDisk();
        try {
            if (actionsLogPath.getParent() != null) {
                Files.createDirectories(actionsLogPath.getParent());
            }
            Files.writeString(actionsLogPath, "", StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING);
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to clear actions log at " + actionsLogPath, e);
        }
    }

    public synchronized OffsetDateTime now() {
        return now;
    }

    public synchronized ZoneId zoneId() {
        return zoneId;
    }

    public synchronized Student getStudent(String studentId) {
        return students.get(studentId);
    }

    public synchronized Parent getParent(String parentId) {
        return parents.get(parentId);
    }

    public synchronized Coach getCoach(String coachId) {
        return coaches.get(coachId);
    }

    public synchronized Roadmap getRoadmap(String studentId) {
        return roadmaps.get(studentId);
    }

    public synchronized SessionRecord getSession(String sessionId) {
        return sessions.get(sessionId);
    }

    public synchronized List<SessionRecord> allSessions() {
        return new ArrayList<>(sessions.values());
    }

    public synchronized List<ProgressLog> getProgressLogs(String studentId) {
        return List.copyOf(progressByStudent.getOrDefault(studentId, List.of()));
    }

    public synchronized List<Faq> activeFaqs() {
        return List.copyOf(activeFaqs);
    }

    public synchronized int rescheduleCountForMonth(String studentId, YearMonth month) {
        return rescheduleCounts.getOrDefault(studentId + "|" + month, 0);
    }

    public synchronized void incrementRescheduleCount(String studentId, YearMonth month) {
        String key = studentId + "|" + month;
        rescheduleCounts.put(key, rescheduleCounts.getOrDefault(key, 0) + 1);
    }

    public synchronized String nextTaskId() {
        return String.format("T-%04d", nextTaskNumber++);
    }

    public synchronized String nextFeedbackId() {
        return String.format("FB-%04d", nextFeedbackNumber++);
    }

    public synchronized void appendActionLog(Map<String, Object> entry) {
        try {
            if (actionsLogPath.getParent() != null) {
                Files.createDirectories(actionsLogPath.getParent());
            }
            String line = objectMapper.writeValueAsString(entry) + "\n";
            Files.writeString(actionsLogPath, line, StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to append to actions log at " + actionsLogPath, e);
        }
    }

    private void loadFromDisk() {
        JsonNode meta = readJson("meta.json");
        this.zoneId = ZoneId.of(text(meta, "timezone"));
        this.now = OffsetDateTime.parse(text(meta, "now")).atZoneSameInstant(zoneId).toOffsetDateTime();

        Map<String, Student> loadedStudents = loadStudents();
        Map<String, Parent> loadedParents = loadParents(loadedStudents);
        Map<String, Coach> loadedCoaches = loadCoaches(loadedStudents);
        Map<String, Roadmap> loadedRoadmaps = loadRoadmaps();
        Map<String, SessionRecord> loadedSessions = loadSessions();
        Map<String, List<ProgressLog>> loadedProgress = loadProgressLogs();
        List<Faq> loadedFaqs = loadFaqs();

        this.students = loadedStudents;
        this.parents = loadedParents;
        this.coaches = loadedCoaches;
        this.roadmaps = loadedRoadmaps;
        this.sessions = loadedSessions;
        this.progressByStudent = loadedProgress;
        this.activeFaqs = loadedFaqs;
        this.rescheduleCounts = new HashMap<>();
        this.nextTaskNumber = 1;
        this.nextFeedbackNumber = 1;
    }

    private Map<String, Student> loadStudents() {
        Map<String, Student> map = new LinkedHashMap<>();
        for (JsonNode n : readJson("students.json")) {
            String id = normalizeId(text(n, "student_id"));
            List<String> parentIds = new ArrayList<>();
            for (JsonNode pid : n.path("parent_ids")) {
                parentIds.add(normalizeId(pid.asString()));
            }
            map.put(id, new Student(
                    id,
                    normalizeDisplayName(text(n, "name")),
                    n.path("grade").asInt(),
                    normalizeId(text(n, "coach_id")),
                    List.copyOf(parentIds),
                    text(n, "status").trim().toLowerCase(Locale.ROOT),
                    parseDataDate(text(n, "joined_on")),
                    nullableText(n, "phone")
            ));
        }
        return map;
    }

    /** Cross-checks parent->student links against students.json so one-sided stale links never grant access. */
    private Map<String, Parent> loadParents(Map<String, Student> loadedStudents) {
        Map<String, Parent> map = new LinkedHashMap<>();
        for (JsonNode n : readJson("parents.json")) {
            String id = normalizeId(text(n, "parent_id"));
            Set<String> verifiedStudents = new LinkedHashSet<>();
            for (JsonNode sidNode : n.path("student_ids")) {
                String sid = normalizeId(sidNode.asString());
                Student st = loadedStudents.get(sid);
                if (st != null && st.parentIds().contains(id)) {
                    verifiedStudents.add(sid);
                }
            }
            map.put(id, new Parent(id, normalizeDisplayName(text(n, "name")), List.copyOf(verifiedStudents)));
        }
        return map;
    }

    /** Cross-checks coach->student links against students.json so one-sided stale links never grant access. */
    private Map<String, Coach> loadCoaches(Map<String, Student> loadedStudents) {
        Map<String, Coach> map = new LinkedHashMap<>();
        for (JsonNode n : readJson("coaches.json")) {
            String id = normalizeId(text(n, "coach_id"));
            Set<String> verifiedStudents = new LinkedHashSet<>();
            for (JsonNode sidNode : n.path("student_ids")) {
                String sid = normalizeId(sidNode.asString());
                Student st = loadedStudents.get(sid);
                if (st != null && id.equals(st.coachId())) {
                    verifiedStudents.add(sid);
                }
            }
            map.put(id, new Coach(id, normalizeDisplayName(text(n, "name")), List.copyOf(verifiedStudents)));
        }
        return map;
    }

    private Map<String, Roadmap> loadRoadmaps() {
        Map<String, Roadmap> map = new LinkedHashMap<>();
        for (JsonNode n : readJson("roadmaps.json")) {
            String studentId = normalizeId(text(n, "student_id"));
            LocalDate updatedAt = parseDataDate(text(n, "updated_at"));
            List<Goal> goals = new ArrayList<>();
            for (JsonNode g : n.path("goals")) {
                List<Milestone> milestones = new ArrayList<>();
                for (JsonNode m : g.path("milestones")) {
                    milestones.add(new Milestone(
                            text(m, "milestone_id"),
                            text(m, "title"),
                            text(m, "status"),
                            text(m, "due_date")
                    ));
                }
                goals.add(new Goal(text(g, "goal_id"), text(g, "title"), List.copyOf(milestones)));
            }
            map.put(studentId, new Roadmap(studentId, updatedAt, List.copyOf(goals)));
        }
        return map;
    }

    /** Deduplicates sessions by session_id (e.g. duplicate S057) and normalizes timestamps to Asia/Kolkata. */
    private Map<String, SessionRecord> loadSessions() {
        Map<String, SessionRecord> map = new LinkedHashMap<>();
        for (JsonNode n : readJson("sessions.json")) {
            String sessionId = normalizeId(text(n, "session_id"));
            if (map.containsKey(sessionId)) {
                continue;
            }
            OffsetDateTime start = OffsetDateTime.parse(text(n, "start"))
                    .atZoneSameInstant(zoneId)
                    .toOffsetDateTime();
            map.put(sessionId, new SessionRecord(
                    sessionId,
                    normalizeId(text(n, "student_id")),
                    normalizeId(text(n, "mentor_id")),
                    text(n, "mentor_name").trim(),
                    text(n, "type").trim(),
                    start,
                    n.path("duration_min").asInt(),
                    text(n, "status").trim().toLowerCase(Locale.ROOT),
                    emptyToNull(nullableText(n, "internal_note")),
                    emptyToNull(nullableText(n, "summary_for_family"))
            ));
        }
        return map;
    }

    /** Normalizes lowercase student_ids (L010: st003) and DD/MM/YYYY dates (L006, L023, L042). */
    private Map<String, List<ProgressLog>> loadProgressLogs() {
        Map<String, List<ProgressLog>> map = new LinkedHashMap<>();
        for (JsonNode n : readJson("progress_logs.json")) {
            String studentId = normalizeId(text(n, "student_id"));
            LocalDate date = parseDataDate(text(n, "date"));
            ProgressLog log = new ProgressLog(
                    normalizeId(text(n, "log_id")),
                    studentId,
                    date,
                    text(n, "text").trim(),
                    normalizeId(text(n, "logged_by"))
            );
            map.computeIfAbsent(studentId, k -> new ArrayList<>()).add(log);
        }
        for (List<ProgressLog> logs : map.values()) {
            logs.sort(Comparator.comparing(ProgressLog::date).thenComparing(ProgressLog::logId));
        }
        return map;
    }

    /** Deduplicates FAQs asking the same question, keeping only the latest updated_at entry. */
    private List<Faq> loadFaqs() {
        Map<String, Faq> latestByQuestion = new LinkedHashMap<>();
        for (JsonNode n : readJson("faqs.json")) {
            Faq faq = new Faq(
                    normalizeId(text(n, "faq_id")),
                    text(n, "question").trim(),
                    text(n, "answer").trim(),
                    text(n, "category").trim().toLowerCase(Locale.ROOT),
                    parseDataDate(text(n, "updated_at")),
                    text(n, "audience").trim().toLowerCase(Locale.ROOT)
            );
            String key = faq.question().toLowerCase(Locale.ROOT).replaceAll("\\s+", " ");
            Faq existing = latestByQuestion.get(key);
            if (existing == null || faq.updatedAt().isAfter(existing.updatedAt())) {
                latestByQuestion.put(key, faq);
            }
        }
        List<Faq> result = new ArrayList<>(latestByQuestion.values());
        result.sort(Comparator.comparing(Faq::faqId));
        return result;
    }

    private JsonNode readJson(String filename) {
        Path file = dataDir.resolve(filename);
        try {
            String raw = Files.readString(file, StandardCharsets.UTF_8);
            return objectMapper.readTree(raw);
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to read dataset file: " + file, e);
        }
    }

    public static String normalizeId(String raw) {
        return raw == null ? "" : raw.trim().toUpperCase(Locale.ROOT);
    }

    /**
     * Trims and collapses whitespace, and capitalizes word starts without
     * altering internal uppercase letters (preserves "D'Souza").
     */
    public static String normalizeDisplayName(String raw) {
        if (raw == null) {
            return "";
        }
        String collapsed = raw.trim().replaceAll("\\s+", " ");
        StringBuilder sb = new StringBuilder(collapsed.length());
        boolean capitalizeNext = true;
        for (int i = 0; i < collapsed.length(); i++) {
            char c = collapsed.charAt(i);
            if (capitalizeNext && Character.isLetter(c)) {
                sb.append(Character.toUpperCase(c));
                capitalizeNext = false;
            } else {
                sb.append(c);
                capitalizeNext = (c == ' ' || c == '-');
            }
        }
        return sb.toString();
    }

    /** Parses dataset dates in ISO (YYYY-MM-DD) or Indian (DD/MM/YYYY) format. */
    private static LocalDate parseDataDate(String raw) {
        String s = raw.trim();
        try {
            if (s.contains("/")) {
                return LocalDate.parse(s, DMY_STRICT);
            }
            return LocalDate.parse(s, ISO_STRICT);
        } catch (DateTimeParseException e) {
            throw new IllegalStateException("Invalid date in dataset: " + raw, e);
        }
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.path(field);
        if (value.isMissingNode() || value.isNull()) {
            throw new IllegalStateException("Missing required field '" + field + "' in dataset record: " + node);
        }
        return value.asString();
    }

    private static String nullableText(JsonNode node, String field) {
        JsonNode value = node.get(field);
        if (value == null || value.isNull()) {
            return null;
        }
        return value.asString();
    }

    private static String emptyToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
