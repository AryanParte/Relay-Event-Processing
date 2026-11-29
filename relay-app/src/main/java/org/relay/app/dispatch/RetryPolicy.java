package org.relay.app.dispatch;

import java.math.BigInteger;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.DoubleSupplier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class RetryPolicy {
    private final long baseMs,capMs;
    public final int maxAttempts;
    public final long cycleMs;
    public RetryPolicy(@Value("${relay.retry.base-ms:1000}") long baseMs,
            @Value("${relay.retry.cap-ms:8000}") long capMs,
            @Value("${relay.retry.max-attempts:5}") int maxAttempts,
            @Value("${relay.retry.cycle-ms:600000}") long cycleMs) {
        if(baseMs<1 || capMs<baseMs || capMs>3600000 || maxAttempts<1 || maxAttempts>100 || cycleMs<3000 || cycleMs>86400000)
            throw new IllegalArgumentException("Invalid retry bounds");
        this.baseMs=baseMs;this.capMs=capMs;this.maxAttempts=maxAttempts;this.cycleMs=cycleMs;
    }
    public Decision decide(String outcome,int reserved,int maximum,Instant now,Instant deadline,String retryAfter) {
        return decide(outcome,reserved,maximum,now,deadline,retryAfter,()->ThreadLocalRandom.current().nextDouble());
    }
    Decision decide(String outcome,int reserved,int maximum,Instant now,Instant deadline,String retryAfter,DoubleSupplier random) {
        if(!deadline.isAfter(now)) return new Decision("DEAD_LETTER","CYCLE_EXPIRED",now);
        if("ACKNOWLEDGED".equals(outcome)) return new Decision("DELIVERED","COMPLETED",now);
        if(!"RETRYABLE".equals(outcome) && !"UNKNOWN".equals(outcome)) return new Decision("DEAD_LETTER","PERMANENT_FAILURE",now);
        if(reserved>=maximum) return new Decision("DEAD_LETTER","ATTEMPTS_EXHAUSTED",now);
        long ceiling=baseMs;
        for(int i=1;i<reserved && ceiling<capMs;i++) ceiling=Math.min(capMs,ceiling*2);
        long jitter=(long)(random.getAsDouble()*(ceiling+1));
        Instant due=now.plusMillis(jitter);
        Instant requested=retryAfter(retryAfter,now);
        if(requested!=null && requested.isAfter(due)) due=requested;
        if(!due.plusSeconds(2).isBefore(deadline)) return new Decision("DEAD_LETTER","RETRY_EXCEEDS_DEADLINE",due);
        return new Decision("RETRY_WAIT","RETRY_SCHEDULED",due);
    }
    static Instant retryAfter(String value,Instant now) {
        if(value==null) return null;
        String text=value.trim();
        try {
            if(text.matches("[0-9]+")) {
                String digits=text.replaceFirst("^0+(?!$)","");
                if(digits.length()>10) return now.plusSeconds(3153600000L);
                var seconds=new BigInteger(digits);
                // Saturate far beyond any supported cycle, never shorten a valid long server delay.
                if(seconds.compareTo(BigInteger.valueOf(3153600000L))>0) seconds=BigInteger.valueOf(3153600000L);
                return now.plusSeconds(seconds.longValueExact());
            }
            Instant date=ZonedDateTime.parse(text,DateTimeFormatter.RFC_1123_DATE_TIME).toInstant();
            return date.isBefore(now)?now:date;
        } catch(RuntimeException invalid) { return null; }
    }
    public record Decision(String status,String reason,Instant due) {}
}
