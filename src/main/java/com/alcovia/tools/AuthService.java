package com.alcovia.tools;

import com.alcovia.tools.Models.CallerContext;
import com.alcovia.tools.Models.Coach;
import com.alcovia.tools.Models.Parent;
import com.alcovia.tools.Models.Role;
import com.alcovia.tools.Models.SessionRecord;
import com.alcovia.tools.Models.Student;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Single centralized enforcement point for authentication and privacy rules.
 * Every tool calls this service before reading or mutating any data.
 */
@Service
public class AuthService {

    private static final Pattern STUDENT_ID_PATTERN = Pattern.compile("^ST\\d+$");

    private final DataStore dataStore;

    public AuthService(DataStore dataStore) {
        this.dataStore = dataStore;
    }

    /**
     * Verifies that {@code caller_id} actually belongs to the declared {@code role}
     * and computes the exact set of student IDs this caller is permitted to access.
     * Prevents role spoofing (e.g. a parent claiming role="coach").
     */
    public CallerContext authenticate(String rawCallerId, String rawRole) {
        Role role = Role.parse(rawRole);
        if (rawCallerId == null || rawCallerId.isBlank()) {
            throw ToolException.invalidRequest("Missing required field 'caller_id'.");
        }
        String callerId = DataStore.normalizeId(rawCallerId);

        Set<String> allowed = switch (role) {
            case TEEN -> {
                Student s = dataStore.getStudent(callerId);
                if (s == null) {
                    throw ToolException.forbidden("Unknown or unauthorized caller for role 'teen'.");
                }
                yield Set.of(s.studentId());
            }
            case PARENT -> {
                Parent p = dataStore.getParent(callerId);
                if (p == null) {
                    throw ToolException.forbidden("Unknown or unauthorized caller for role 'parent'.");
                }
                yield Set.copyOf(new LinkedHashSet<>(p.studentIds()));
            }
            case COACH -> {
                Coach c = dataStore.getCoach(callerId);
                if (c == null) {
                    throw ToolException.forbidden("Unknown or unauthorized caller for role 'coach'.");
                }
                yield Set.copyOf(new LinkedHashSet<>(c.studentIds()));
            }
        };

        return new CallerContext(callerId, role, allowed);
    }

    /**
     * Authorizes access to a single student record.
     * If a non-ID name matches multiple students this caller is allowed to see
     * (e.g. coach C02 passing "Aarav"), returns {@code needs_clarification} instead of guessing.
     */
    public Student requireStudentAccess(CallerContext caller, String rawStudentId) {
        if (rawStudentId == null || rawStudentId.isBlank()) {
            throw ToolException.invalidRequest("Missing required argument 'student_id'.");
        }
        String normalized = DataStore.normalizeId(rawStudentId);

        if (!STUDENT_ID_PATTERN.matcher(normalized).matches()) {
            String query = rawStudentId.trim().toLowerCase(Locale.ROOT).replaceAll("\\s+", " ");
            List<Student> matches = new ArrayList<>();
            for (String allowedId : caller.allowedStudentIds()) {
                Student s = dataStore.getStudent(allowedId);
                if (s != null && s.name().toLowerCase(Locale.ROOT).contains(query)) {
                    matches.add(s);
                }
            }
            if (matches.size() > 1) {
                String candidates = matches.stream()
                        .map(s -> s.studentId() + " (" + s.name() + ", grade " + s.grade() + ")")
                        .reduce((a, b) -> a + ", " + b)
                        .orElse("");
                throw ToolException.needsClarification(
                        "Multiple students match '" + rawStudentId.trim() + "': " + candidates
                                + ". Ask the user which student they mean and retry with the exact student_id.");
            }
            throw ToolException.invalidRequest(
                    "Invalid student_id '" + rawStudentId.trim()
                            + "'. Expected an ID like ST001 (call list_students first to resolve a name).");
        }

        Student student = dataStore.getStudent(normalized);
        if (student == null) {
            throw ToolException.notFound("Student '" + normalized + "' was not found.");
        }
        if (!caller.allowedStudentIds().contains(student.studentId())) {
            throw ToolException.forbidden("You do not have permission to access student '" + student.studentId() + "'.");
        }
        return student;
    }

    /**
     * Authorizes access to a session BEFORE checking session status or dates,
     * so unauthorized callers cannot probe another student's session state.
     */
    public SessionRecord requireSessionAccess(CallerContext caller, String rawSessionId) {
        if (rawSessionId == null || rawSessionId.isBlank()) {
            throw ToolException.invalidRequest("Missing required argument 'session_id'.");
        }
        String sessionId = DataStore.normalizeId(rawSessionId);
        SessionRecord session = dataStore.getSession(sessionId);
        if (session == null) {
            throw ToolException.notFound("Session '" + sessionId + "' was not found.");
        }
        if (!caller.allowedStudentIds().contains(session.studentId())) {
            throw ToolException.forbidden("You do not have permission to access session '" + sessionId + "'.");
        }
        return session;
    }

    /** Internal FAQs (F020, F021) and internal session notes are strictly coach-only. */
    public boolean canViewInternalContent(CallerContext caller) {
        return caller.role() == Role.COACH;
    }
}
