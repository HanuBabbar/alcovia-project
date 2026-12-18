package com.alcovia.tools;

import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Thin HTTP layer exposing:
 * <ul>
 *   <li>{@code GET /tools} — tool catalog with descriptions and JSON schemas</li>
 *   <li>{@code POST /tools/{toolName}} — execute a tool call</li>
 *   <li>{@code POST /reset} — restore original dataset and clear actions_log.jsonl</li>
 * </ul>
 */
@RestController
public class ToolController {

    private final ToolRegistry toolRegistry;
    private final ToolService toolService;
    private final DataStore dataStore;

    public ToolController(ToolRegistry toolRegistry, ToolService toolService, DataStore dataStore) {
        this.toolRegistry = toolRegistry;
        this.toolService = toolService;
        this.dataStore = dataStore;
    }

    @GetMapping("/tools")
    public List<Map<String, Object>> getTools() {
        return toolRegistry.listTools();
    }

    @PostMapping("/tools/{toolName}")
    public ResponseEntity<Map<String, Object>> callTool(
            @PathVariable String toolName,
            @RequestBody(required = false) JsonNode body
    ) {
        if (body == null || body.isNull() || !body.isObject()) {
            throw ToolException.invalidRequest("Request body must be a JSON object with caller_id, role, and args.");
        }
        String callerId = stringOrNull(body, "caller_id");
        String role = stringOrNull(body, "role");
        JsonNode args = body.get("args");

        Object data = toolService.dispatch(toolName, callerId, role, args);
        return ResponseEntity.ok(ok(data));
    }

    @PostMapping("/reset")
    public ResponseEntity<Map<String, Object>> reset() {
        dataStore.reset();
        return ResponseEntity.ok(ok(Map.of("reset", true)));
    }

    @ExceptionHandler(ToolException.class)
    public ResponseEntity<Map<String, Object>> handleToolException(ToolException ex) {
        return ResponseEntity
                .status(ex.code().httpStatus())
                .body(error(ex.code().wireName(), ex.getMessage()));
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<Map<String, Object>> handleUnreadableBody() {
        return ResponseEntity
                .badRequest()
                .body(error("invalid_request", "Malformed JSON request body."));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<Map<String, Object>> handleUnexpected() {
        return ResponseEntity
                .internalServerError()
                .body(error("invalid_request", "Unable to process request."));
    }

    private static String stringOrNull(JsonNode body, String field) {
        JsonNode node = body.get(field);
        if (node == null || node.isNull()) {
            return null;
        }
        if (!node.isString()) {
            throw ToolException.invalidRequest("Field '" + field + "' must be a string.");
        }
        return node.asString();
    }

    private static Map<String, Object> ok(Object data) {
        Map<String, Object> resp = new LinkedHashMap<>();
        resp.put("ok", true);
        resp.put("data", data);
        return resp;
    }

    private static Map<String, Object> error(String code, String message) {
        Map<String, Object> err = new LinkedHashMap<>();
        err.put("code", code);
        err.put("message", message);
        Map<String, Object> resp = new LinkedHashMap<>();
        resp.put("ok", false);
        resp.put("error", err);
        return resp;
    }
}
