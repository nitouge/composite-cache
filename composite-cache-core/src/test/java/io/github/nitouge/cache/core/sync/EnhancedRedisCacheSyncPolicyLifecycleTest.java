package io.github.nitouge.cache.core.sync;

import io.github.nitouge.cache.core.config.CacheConfig;
import io.github.nitouge.cache.core.consts.enums.CacheMsgTypeEnum;
import io.github.nitouge.cache.core.consts.enums.CacheSyncTypeEnum;
import io.github.nitouge.cache.core.sync.listener.CacheMessageListener;
import io.github.nitouge.cache.core.sync.listener.CacheSyncMessage;
import org.junit.jupiter.api.Test;
import org.redisson.api.RTopic;
import org.redisson.api.RedissonClient;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link EnhancedRedisCacheSyncPolicy} 生命周期与消息过滤的回归测试（C8-10）。
 *
 * <p>覆盖：
 * <ul>
 *   <li>run() 注册 RTopic 监听；close() 移除监听并复位 start，可再次 run()（避免重建泄漏）</li>
 *   <li>enableAck 时 ACK topic 的监听同样被清理</li>
 *   <li>onMessage 过滤本实例自发消息 + 按 messageId 去重</li>
 * </ul>
 */
public class EnhancedRedisCacheSyncPolicyLifecycleTest {

    private CacheConfig config() {
        CacheConfig config = new CacheConfig();
        config.setInstanceId("me");
        config.getCacheSyncPolicy().setMsgType(CacheMsgTypeEnum.REDIS);
        config.getCacheSyncPolicy().setTopic("cache:topic");
        return config;
    }

    private EnhancedRedisCacheSyncPolicy policy(RedissonClient client, CacheMessageListener listener) {
        EnhancedRedisCacheSyncPolicy policy = new EnhancedRedisCacheSyncPolicy();
        policy.setCacheConfig(config());
        policy.setActualClient(client);
        policy.setCacheMessageListener(listener);
        return policy;
    }

    @Test
    public void run_close_shouldRemoveTopicListenerAndBeRestartable() {
        RedissonClient client = mock(RedissonClient.class);
        RTopic topic = mock(RTopic.class);
        when(client.getTopic("cache:topic")).thenReturn(topic);

        EnhancedRedisCacheSyncPolicy policy = policy(client, mock(CacheMessageListener.class));

        policy.run();
        verify(topic).addListenerAsync(eq(CacheSyncMessage.class), any());

        policy.close();
        verify(topic).removeAllListeners();

        // start 已复位：再次 run() 应重新注册（旧实现关闭后无法重启）
        policy.run();
        verify(topic, times(2)).addListenerAsync(eq(CacheSyncMessage.class), any());
        policy.close();
        verify(topic, times(2)).removeAllListeners();
    }

    @Test
    public void close_whenAckEnabled_shouldRemoveAckListenerToo() {
        RedissonClient client = mock(RedissonClient.class);
        RTopic topic = mock(RTopic.class);
        RTopic ackTopic = mock(RTopic.class);
        when(client.getTopic("cache:topic")).thenReturn(topic);
        when(client.getTopic("cache:topic:ack")).thenReturn(ackTopic);

        EnhancedRedisCacheSyncPolicy policy = policy(client, mock(CacheMessageListener.class));
        policy.setEnableAck(true);

        policy.run();
        verify(ackTopic).addListenerAsync(eq(String.class), any());

        policy.close();
        verify(topic).removeAllListeners();
        verify(ackTopic).removeAllListeners();
    }

    @Test
    public void onMessage_shouldFilterSelfMessage_andDeduplicate() throws Exception {
        CacheMessageListener listener = mock(CacheMessageListener.class);
        EnhancedRedisCacheSyncPolicy policy = policy(mock(RedissonClient.class), listener);

        Field instanceIdField = EnhancedRedisCacheSyncPolicy.class.getDeclaredField("instanceId");
        instanceIdField.setAccessible(true);
        instanceIdField.set(policy, "me");

        Method onMessage = EnhancedRedisCacheSyncPolicy.class.getDeclaredMethod("onMessage", CacheSyncMessage.class);
        onMessage.setAccessible(true);

        // 1) 本实例发出的消息：直接忽略
        CacheSyncMessage self = message("me", "m-self");
        onMessage.invoke(policy, self);
        verify(listener, never()).onMessage(any());

        // 2) 其它实例的消息：处理一次
        CacheSyncMessage other = message("other", "m-1");
        onMessage.invoke(policy, other);
        verify(listener, times(1)).onMessage(any());

        // 3) 同 messageId 重复投递：被去重
        onMessage.invoke(policy, message("other", "m-1"));
        verify(listener, times(1)).onMessage(any());
    }

    private CacheSyncMessage message(String instanceId, String messageId) {
        return new CacheSyncMessage()
                .setInstanceId(instanceId)
                .setMessageId(messageId)
                .setCacheName("user")
                .setKey(null) // 全局消息：不做版本门控，便于聚焦"自发/去重"逻辑
                .setCacheSyncType(CacheSyncTypeEnum.CLEAR)
                .setCreateTime(System.currentTimeMillis())
                .setVersion(1L);
    }

    /**
     * C8-10 补偿路径：超过 1 小时的失败消息应被放弃且不再重新入队（避免无限补偿）。
     */
    @Test
    @SuppressWarnings("unchecked")
    public void compensate_shouldDropExpiredMessageWithoutRequeue() throws Exception {
        EnhancedRedisCacheSyncPolicy policy = policy(mock(RedissonClient.class), mock(CacheMessageListener.class));

        Field failedField = EnhancedRedisCacheSyncPolicy.class.getDeclaredField("failedMessages");
        failedField.setAccessible(true);
        java.util.Map<String, CacheSyncMessage> failedMessages =
                (java.util.Map<String, CacheSyncMessage>) failedField.get(policy);
        failedMessages.put("m-old", message("other", "m-old")
                .setCreateTime(System.currentTimeMillis() - 2 * 3600_000L));

        Method compensate = EnhancedRedisCacheSyncPolicy.class.getDeclaredMethod("compensateFailedMessages");
        compensate.setAccessible(true);
        compensate.invoke(policy);

        // 快照被清空；过期消息被放弃而不是重新入队
        assertThat(failedMessages).isEmpty();
    }
}
