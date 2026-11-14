package com.scnu.interview_guide.config;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.time.Duration;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Redis 集成测试
 * 验证 Redis 连接和基本操作
 */
@SpringBootTest(classes = RedisIntegrationTest.TestConfig.class)
@org.springframework.test.context.ActiveProfiles("test")
class RedisIntegrationTest {

    @org.springframework.context.annotation.Configuration(proxyBeanMethods = false)
    @org.springframework.boot.autoconfigure.EnableAutoConfiguration
    @org.springframework.context.annotation.Import(RedisConfig.class)
    static class TestConfig {
    }

    @Autowired
    private RedisTemplate<String, Object> redisTemplate;

    @Autowired
    private StringRedisTemplate stringRedisTemplate;

    @Test
    void testRedisConnection() {
        // 测试 Ping
        String result = stringRedisTemplate.getConnectionFactory()
                .getConnection()
                .commands()
                .ping();
        assertEquals("PONG", result);
    }

    @Test
    void testStringOperations() {
        String key = "test:string";
        String value = "Hello Redis";

        // 设置值
        stringRedisTemplate.opsForValue().set(key, value);

        // 获取值
        String retrieved = stringRedisTemplate.opsForValue().get(key);
        assertEquals(value, retrieved);

        // 删除
        stringRedisTemplate.delete(key);
        assertNull(stringRedisTemplate.opsForValue().get(key));
    }

    @Test
    void testStringWithExpiration() {
        String key = "test:expiring";
        String value = "This will expire";

        // 设置带过期时间的值
        stringRedisTemplate.opsForValue().set(key, value, Duration.ofSeconds(2));

        // 立即读取应该存在
        assertEquals(value, stringRedisTemplate.opsForValue().get(key));

        // 等待过期
        try {
            Thread.sleep(2100);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }

        // 过期后应该为 null
        assertNull(stringRedisTemplate.opsForValue().get(key));
    }

    @Test
    void testObjectSerialization() {
        String key = "test:object";
        TestObject obj = new TestObject("Alice", 25);

        // 存储对象
        redisTemplate.opsForValue().set(key, obj);

        // 读取对象
        Object retrieved = redisTemplate.opsForValue().get(key);
        assertNotNull(retrieved);

        // 清理
        redisTemplate.delete(key);
    }

    @Test
    void testHashOperations() {
        String key = "test:hash";

        // 存储 Hash
        stringRedisTemplate.opsForHash().put(key, "field1", "value1");
        stringRedisTemplate.opsForHash().put(key, "field2", "value2");

        // 读取 Hash
        assertEquals("value1", stringRedisTemplate.opsForHash().get(key, "field1"));
        assertEquals("value2", stringRedisTemplate.opsForHash().get(key, "field2"));

        // 清理
        stringRedisTemplate.delete(key);
    }

    @Test
    void testListOperations() {
        String key = "test:list";

        // 添加元素
        stringRedisTemplate.opsForList().rightPush(key, "item1");
        stringRedisTemplate.opsForList().rightPush(key, "item2");
        stringRedisTemplate.opsForList().rightPush(key, "item3");

        // 获取列表长度
        Long size = stringRedisTemplate.opsForList().size(key);
        assertEquals(3, size);

        // 获取范围
        var items = stringRedisTemplate.opsForList().range(key, 0, -1);
        assertNotNull(items);
        assertEquals(3, items.size());

        // 清理
        stringRedisTemplate.delete(key);
    }

    @Test
    void testSetOperations() {
        String key = "test:set";

        // 添加元素
        stringRedisTemplate.opsForSet().add(key, "member1", "member2", "member3");

        // 获取大小
        Long size = stringRedisTemplate.opsForSet().size(key);
        assertEquals(3, size);

        // 检查成员
        assertTrue(stringRedisTemplate.opsForSet().isMember(key, "member1"));
        assertFalse(stringRedisTemplate.opsForSet().isMember(key, "member4"));

        // 清理
        stringRedisTemplate.delete(key);
    }

    /**
     * 测试用的简单对象
     */
    static class TestObject {
        private String name;
        private int age;

        public TestObject() {
        }

        public TestObject(String name, int age) {
            this.name = name;
            this.age = age;
        }

        public String getName() {
            return name;
        }

        public void setName(String name) {
            this.name = name;
        }

        public int getAge() {
            return age;
        }

        public void setAge(int age) {
            this.age = age;
        }
    }
}
