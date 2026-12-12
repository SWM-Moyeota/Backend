package team.codingforest.moyeota._config;

import org.redisson.Redisson;
import org.redisson.api.RedissonClient;
import org.redisson.config.Config;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class RedissonConfig {

	@Bean(destroyMethod = "shutdown")
	public RedissonClient redissonClient(
			@Value("${spring.data.redis.host}") String host,
			@Value("${spring.data.redis.port}") int port,
			@Value("${spring.data.redis.ssl.enabled:false}") boolean ssl) {
		Config config = new Config();
		config.setLazyInitialization(true);
		config.useSingleServer()
				.setAddress((ssl ? "rediss://" : "redis://") + host + ":" + port)
				.setConnectionMinimumIdleSize(2)
				.setConnectionPoolSize(16)
				.setConnectTimeout(1000)
				.setTimeout(1000)
				.setRetryAttempts(1);
		return Redisson.create(config);
	}
}
