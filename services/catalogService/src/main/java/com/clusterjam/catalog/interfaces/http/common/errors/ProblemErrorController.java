package com.clusterjam.catalog.interfaces.http.common.errors;

import java.util.List;

import jakarta.servlet.RequestDispatcher;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.boot.webmvc.error.ErrorController;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.RequestMapping;

@Controller
public class ProblemErrorController implements ErrorController {

    private static final int MIN_ERROR_STATUS = 400;
    private static final int MAX_ERROR_STATUS = 599;
    private static final int DEFAULT_ERROR_STATUS = HttpStatus.NOT_FOUND.value();

    private final ProblemDetailsMapper mapper;

    public ProblemErrorController(ProblemDetailsMapper mapper) {
        this.mapper = mapper;
    }

    @RequestMapping("/error")
    public ResponseEntity<ProblemDetail> error(HttpServletRequest request) {
        Object attribute = request.getAttribute(RequestDispatcher.ERROR_STATUS_CODE);
        int status = attribute instanceof Integer number
            && number >= MIN_ERROR_STATUS && number <= MAX_ERROR_STATUS
            ? number : DEFAULT_ERROR_STATUS;
        return mapper.response(HttpStatusCode.valueOf(status), HttpHeaders.EMPTY, request, List.of());
    }
}
