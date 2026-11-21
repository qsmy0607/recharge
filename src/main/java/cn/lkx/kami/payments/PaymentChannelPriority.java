package cn.lkx.kami.payments;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

@Component
public class PaymentChannelPriority {
    private final JdbcTemplate jdbc;

    public PaymentChannelPriority(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public View view() {
        try {
            List<Map<String, Object>> rows = jdbc.queryForList(
                    "SELECT provider_order FROM payment_channel_priority ORDER BY sort_index ASC LIMIT 10");
            if (rows.isEmpty()) return new View(false, List.of());
            List<String> providers = rows.stream()
                    .map(r -> (String) r.get("provider_order"))
                    .filter(p -> p != null && !p.isBlank())
                    .toList();
            return new View(true, providers);
        } catch (Exception e) {
            return new View(false, List.of());
        }
    }

    public record View(boolean enabled, List<String> providers) {}
}
