package com.scnu.interview_guide.config;

import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Redis 简单连接测试
 * 不依赖完整的 Spring 容器,只测试 Redis 连接
 */
class RedisConnectionTest {

    @Test
    void testRedisConnection() {
        // 创建 Redis 配置
        RedisStandaloneConfiguration config = new RedisStandaloneConfiguration();
        config.setHostName("localhost");
        config.setPort(Integer.getInteger("resume.test.redis-port", 6379));
        config.setDatabase(0);

        // 创建连接工厂
        LettuceConnectionFactory factory = new LettuceConnectionFactory(config);
        factory.afterPropertiesSet();

        try {
            // 创建 RedisTemplate
            StringRedisTemplate template = new StringRedisTemplate(factory);
            template.afterPropertiesSet();

            // 测试 1: Ping
            String pong = template.getConnectionFactory()
                    .getConnection()
                    .commands()
                    .ping();
            assertEquals("PONG", pong);
            System.out.println("✅ Redis Ping 成功");

            // 测试 2: 设置和获取字符串
            String key = "test:simple";
            String value = "Hello Redis";
            template.opsForValue().set(key, value);
            String retrieved = template.opsForValue().get(key);
            assertEquals(value, retrieved);
            System.out.println("✅ Redis 字符串操作成功");

            // 测试 3: 过期时间
            String keyExp = "test:expire";
            template.opsForValue().set(keyExp, "Will expire", Duration.ofSeconds(1));
            assertTrue(template.hasKey(keyExp));
            System.out.println("✅ Redis 过期时间设置成功");

            // 清理
            template.delete(key);
            System.out.println("✅ Redis 所有测试通过!");

        } finally {
            // 关闭连接
            factory.destroy();
        }
    }

    @Test
    void testRedisDataTypes() {
        RedisStandaloneConfiguration config = new RedisStandaloneConfiguration();
        config.setHostName("localhost");
        config.setPort(Integer.getInteger("resume.test.redis-port", 6379));

        LettuceConnectionFactory factory = new LettuceConnectionFactory(config);
        factory.afterPropertiesSet();

        try {
            StringRedisTemplate template = new StringRedisTemplate(factory);
            template.afterPropertiesSet();

            // Hash 操作
            String hashKey = "test:hash";
            template.opsForHash().put(hashKey, "field1", "value1");
            assertEquals("value1", template.opsForHash().get(hashKey, "field1"));
            template.delete(hashKey);
            System.out.println("✅ Hash 操作成功");

            // List 操作
            String listKey = "test:list";
            template.opsForList().rightPush(listKey, "item1");
            template.opsForList().rightPush(listKey, "item2");
            assertEquals(2, template.opsForList().size(listKey));
            template.delete(listKey);
            System.out.println("✅ List 操作成功");

            // Set 操作
            String setKey = "test:set";
            template.opsForSet().add(setKey, "member1", "member2");
            assertEquals(2, template.opsForSet().size(setKey));
            template.delete(setKey);
            System.out.println("✅ Set 操作成功");

        } finally {
            factory.destroy();
        }
    }
}
