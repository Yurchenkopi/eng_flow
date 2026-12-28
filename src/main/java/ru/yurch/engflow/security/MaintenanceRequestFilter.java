package ru.yurch.engflow.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import java.io.IOException;
import org.springframework.web.filter.OncePerRequestFilter;
import ru.yurch.engflow.service.MaintenanceGate;

/** Covers full request lifetime, not just individual database transactions. */
public class MaintenanceRequestFilter extends OncePerRequestFilter {

    private static final String GENERATION = MaintenanceRequestFilter.class.getName() + ".generation";
    private final MaintenanceGate gate;

    public MaintenanceRequestFilter(MaintenanceGate gate) {
        this.gate = gate;
    }

    static boolean exclusiveRequest(HttpServletRequest request) {
        if (!"POST".equals(request.getMethod())) {
            return false;
        }
        String path = request.getRequestURI().substring(request.getContextPath().length());
        return path.equals("/system-settings/backups/create") || path.equals("/system-settings/maintenance/clear")
                || path.matches("/system-settings/units(?:/[0-9]+(?:/delete)?)?");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if (exclusiveRequest(request)) {
            // The authorized service acquires the exclusive permit, before opening
            // any write transaction. The security and CSRF filters still run.
            gate.beginExclusiveRequest(gate.generation());
            try {
                dispatch(request, response, chain);
            } finally {
                gate.endExclusiveRequest();
            }
            return;
        }
        try (MaintenanceGate.Permit permit = gate.tryShared()) {
            if (permit == null) {
                response.setStatus(HttpServletResponse.SC_SERVICE_UNAVAILABLE);
                response.setHeader("Retry-After", "5");
                response.setContentType("text/plain;charset=UTF-8");
                response.getWriter().write(MaintenanceGate.BUSY);
                return;
            }
            dispatch(request, response, chain);
        }
    }

    private void dispatch(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws IOException, ServletException {
        long version = gate.generation();
        HttpSession session = request.getSession(false);
        if (session != null) {
            Object previous = session.getAttribute(GENERATION);
            if ((previous != null && !Long.valueOf(version).equals(previous))
                    || (previous == null && version != 0)) {
                session.invalidate();
                session = null;
            }
            if (session != null) {
                session.setAttribute(GENERATION, version);
            }
        }
        try {
            chain.doFilter(request, response);
        } finally {
            // Do not bless stale sessions after a cleanup performed by this
            // request. All old forms, previews and sessions must log in again.
            if (version == gate.generation()) {
                HttpSession result = request.getSession(false);
                if (result != null) {
                    result.setAttribute(GENERATION, version);
                }
            }
        }
    }
}
