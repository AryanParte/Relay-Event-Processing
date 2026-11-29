package org.relay.demo;

import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.http.HttpStatus;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@Service
public class ReceiverStore {
    private final JdbcTemplate jdbc;
    private final JsonMapper json;
    public ReceiverStore(JdbcTemplate jdbc,JsonMapper json) { this.jdbc=jdbc;this.json=json; }
    @Transactional
    public Accepted accept(String key,byte[] fingerprint,String payload) {
        UUID effect=UUID.randomUUID();
        String result=json.writeValueAsString(java.util.Map.of("effectId",effect,"status","ACCEPTED"));
        int inserted=jdbc.update("INSERT INTO receiver_inbox(idempotency_key,fingerprint,result) VALUES (?,?,CAST(? AS jsonb)) ON CONFLICT DO NOTHING",key,fingerprint,result);
        if(inserted==1) {
            jdbc.update("INSERT INTO receiver_effects(id,idempotency_key,payload) VALUES (?,?,CAST(? AS jsonb))",effect,key,payload);
            return new Accepted(json.readTree(result),true);
        }
        return jdbc.queryForObject("SELECT fingerprint,result FROM receiver_inbox WHERE idempotency_key=?",(rs,n)-> {
            if(!java.util.Arrays.equals(fingerprint,rs.getBytes(1))) throw new ResponseStatusException(HttpStatus.CONFLICT,"Key identifies a different request");
            return new Accepted(json.readTree(rs.getString(2)),false);
        },key);
    }
    public record Accepted(JsonNode result,boolean inserted) {}
    public long effectCount() {return jdbc.queryForObject("SELECT count(*) FROM receiver_effects",Long.class);}
    public Object effects() {
        return jdbc.query("SELECT id,idempotency_key,payload FROM receiver_effects ORDER BY created_at DESC LIMIT 100",
            (rs,n)->java.util.Map.of("effectId",rs.getString(1),"idempotencyKey",rs.getString(2),"payload",json.readTree(rs.getString(3))));
    }
}
