package chess.config;

import org.springframework.boot.mongodb.autoconfigure.MongoClientSettingsBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.concurrent.TimeUnit;

/**
 * Áp dụng cho mọi truy vấn MongoDB và đè giá trị cùng loại trong MONGO_URI.
 */
@Configuration
public class MongoClientConfig {

    @Bean
    public MongoClientSettingsBuilderCustomizer mongoTimeoutCustomizer() {
        return builder -> builder
                .applyToClusterSettings(cluster ->
                        cluster.serverSelectionTimeout(5, TimeUnit.SECONDS))
                // Mặc định là vô hạn: MongoDB treo thì lời gọi không bao giờ lỗi.
                .applyToSocketSettings(socket ->
                        socket.readTimeout(5, TimeUnit.SECONDS));
    }
}
