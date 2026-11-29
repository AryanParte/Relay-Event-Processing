package org.relay.app.operations;

import org.relay.app.intake.ApiException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
public class AdmissionGuard {
    private final JdbcTemplate jdbc;
    public final long maximum;
    public AdmissionGuard(JdbcTemplate jdbc,@Value("${relay.admission.max-active-deliveries:10000}") long maximum) {
        if(maximum<2 || maximum>10000000) throw new IllegalArgumentException("Invalid admission limit");
        this.jdbc=jdbc;this.maximum=maximum;
    }
    public void requireCapacity(int additional) {
        long active=jdbc.queryForObject("SELECT count(*) FROM relay.deliveries WHERE status IN ('PENDING','RETRY_WAIT','IN_FLIGHT')",Long.class);
        if(active>maximum-additional) throw new ApiException(503,"CAPACITY_EXCEEDED",
            "Active delivery capacity reached. Retry the event later with the same source and id");
    }
}
