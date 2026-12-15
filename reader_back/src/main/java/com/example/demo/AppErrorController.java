package com.example.demo;

import jakarta.servlet.RequestDispatcher;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.boot.webmvc.error.ErrorController;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.Resource;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.RequestMapping;

@Controller
public class AppErrorController implements ErrorController {

    private final Resource indexHtml = new ClassPathResource("static/index.html");

    @RequestMapping("/error")
    public ResponseEntity<Resource> handleError(HttpServletRequest request) {
        Object code = request.getAttribute(RequestDispatcher.ERROR_STATUS_CODE);
        int status = (code instanceof Integer i) ? i : 500;

        String uri = (String) request.getAttribute(RequestDispatcher.ERROR_REQUEST_URI);

        if (status == 404 && isSpaRoute(request.getMethod(), uri)) {
            return ResponseEntity.ok()
                    .contentType(MediaType.TEXT_HTML)
                    .body(indexHtml);
        }
        return ResponseEntity.status(status).build();
    }

    /** GET page paths only: not the API, and not a missing file (last segment has an extension). */
    private static boolean isSpaRoute(String method, String uri) {
        if (!"GET".equals(method) || uri == null || uri.startsWith("/api/")) return false;
        String last = uri.substring(uri.lastIndexOf('/') + 1);
        return !last.contains(".");
    }
}