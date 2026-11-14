package com.scnu.interview_guide.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.scnu.interview_guide.common.config.JacksonConfig;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.time.Duration;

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
    @org.springframework.context.annotation.Import(JacksonConfig.class)
    static class TestConfig {
    }

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private StringRedisTemplate stringRedisTemplate;

    @Test
    void testRedisConnection() {
        // 测试 Ping
        try (var connection = stringRedisTemplate.getConnectionFactory().getConnection()) {
            assertEquals("PONG", connection.commands().ping());
        }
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
    void testObjectSerialization() throws Exception {
        String key = "test:object";
        TestObject obj = new TestObject("Alice", 25);

        // 与业务缓存一致：显式转换 JSON，通过 StringRedisTemplate 存取。
        try {
            stringRedisTemplate.opsForValue().set(key, objectMapper.writeValueAsString(obj));
            String json = stringRedisTemplate.opsForValue().get(key);
            assertNotNull(json);
            TestObject retrieved = objectMapper.readValue(json, TestObject.class);
            assertEquals(obj.getName(), retrieved.getName());
            assertEquals(obj.getAge(), retrieved.getAge());
        } finally {
            stringRedisTemplate.delete(key);
        }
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
