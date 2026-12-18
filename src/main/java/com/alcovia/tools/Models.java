package com.alcovia.tools;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Domain records and strict role enum used across the tool layer.
 */
public final class Models {

    private Models() {
    }

    public enum Role {
        TEEN("teen"),
        PARENT("parent"),
        COACH("coach");

        private final String wireName;

        Role(String wireName) {
            this.wireName = wireName;
        }

        public String wireName() {
            return wireName;
        }

        public static Role parse(String raw) {
            if (raw == null || raw.isBlank()) {
                throw ToolException.invalidRequest("Missing required field 'role'. Expected one of: teen, parent, coach.");
            }
            String normalized = raw.trim().toLowerCase(Locale.ROOT);
            for (Role r : values()) {
                if (r.wireName.equals(normalized)) {
                    return r;
                }
            }
            throw ToolException.invalidRequest("Invalid role '" + raw + "'. Expected one of: teen, parent, coach.");
        }
    }

    public record Student(
            String studentId,
            String name,
            int grade,
            String coachId,
            List<String> parentIds,
            String status,
            LocalDate joinedOn,
            String phone
    ) {
    }

    public record Parent(
            String parentId,
            String name,
            List<String> studentIds
    ) {
    }

    public record Coach(
            String coachId,
            String name,
            List<String> studentIds
    ) {
    }

    public record Milestone(
            String milestoneId,
            String title,
            String status,
            String dueDate
    ) {
    }

    public record Goal(
            String goalId,
            String title,
            List<Milestone> milestones
    ) {
    }

    public record Roadmap(
            String studentId,
            LocalDate updatedAt,
            List<Goal> goals
    ) {
    }

    public static final class SessionRecord {
        private final String sessionId;
        private final String studentId;
        private final String mentorId;
        private final String mentorName;
        private final String type;
        private OffsetDateTime start;
        private final int durationMin;
        private final String status;
        private final String internalNote;
        private final String summaryForFamily;

        public SessionRecord(
                String sessionId,
                String studentId,
                String mentorId,
                String mentorName,
                String type,
                OffsetDateTime start,
                int durationMin,
                String status,
                String internalNote,
                String summaryForFamily
        ) {
            this.sessionId = sessionId;
            this.studentId = studentId;
            this.mentorId = mentorId;
            this.mentorName = mentorName;
            this.type = type;
            this.start = start;
            this.durationMin = durationMin;
            this.status = status;
            this.internalNote = internalNote;
            this.summaryForFamily = summaryForFamily;
        }

        public String sessionId() { return sessionId; }
        public String studentId() { return studentId; }
        public String mentorId() { return mentorId; }
        public String mentorName() { return mentorName; }
        public String type() { return type; }
        public OffsetDateTime start() { return start; }
        public void setStart(OffsetDateTime start) { this.start = start; }
        public int durationMin() { return durationMin; }
        public String status() { return status; }
        public String internalNote() { return internalNote; }
        public String summaryForFamily() { return summaryForFamily; }
    }

    public record ProgressLog(
            String logId,
            String studentId,
            LocalDate date,
            String text,
            String loggedBy
    ) {
    }

    public record Faq(
            String faqId,
            String question,
            String answer,
            String category,
            LocalDate updatedAt,
            String audience
    ) {
    }

    public record CallerContext(
            String callerId,
            Role role,
            Set<String> allowedStudentIds
    ) {
    }
}
