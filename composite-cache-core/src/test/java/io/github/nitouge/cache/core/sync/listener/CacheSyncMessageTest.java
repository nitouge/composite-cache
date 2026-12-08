package io.github.nitouge.cache.core.sync.listener;

import io.github.nitouge.cache.core.consts.enums.CacheSyncTypeEnum;
import io.github.nitouge.cache.core.util.SyncMessageSerializer;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.Collections;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link CacheSyncMessage} 与 {@link SyncMessageSerializer} 回归测试。
 *
 * <p>覆盖：
 * <ul>
 *   <li>来源标识只有一个事实来源：{@code msgSrc} 与 {@code instanceId} 互相同步</li>
 *   <li>同步消息JSON往返序列化</li>
 *   <li>含java.time值可被序列化（findAndRegisterModules + jsr310依赖）</li>
 * </ul>
 */
public class CacheSyncMessageTest {

    @Test
    public void setters_shouldKeepMsgSrcAndInstanceIdInSync() {
        CacheSyncMessage byMsgSrc = new CacheSyncMessage().setMsgSrc("instance-1");
        assertThat(byMsgSrc.getMsgSrc()).isEqualTo("instance-1");
        assertThat(byMsgSrc.getInstanceId()).isEqualTo("instance-1");

        CacheSyncMessage byInstanceId = new CacheSyncMessage().setInstanceId("instance-2");
        assertThat(byInstanceId.getInstanceId()).isEqualTo("instance-2");
        assertThat(byInstanceId.getMsgSrc()).isEqualTo("instance-2");

        // 后设置的一方覆盖另一方，始终保持一致
        byMsgSrc.setInstanceId("instance-3");
        assertThat(byMsgSrc.getMsgSrc()).isEqualTo("instance-3");
    }

    @Test
    public void constructor_shouldKeepMsgSrcAndInstanceIdInSync() {
        CacheSyncMessage message = new CacheSyncMessage("instance-4", "REDIS", "user",
                CacheSyncTypeEnum.EVICT, "u:1", "test");

        assertThat(message.getMsgSrc()).isEqualTo("instance-4");
        assertThat(message.getInstanceId()).isEqualTo("instance-4");
    }

    @Test
    public void describe_shouldCarryCacheNameAndKey() {
        assertThat(CacheSyncMessage.describe("evict", "user", 1))
                .isEqualTo("evict(cacheName=user, key=1)");
        assertThat(CacheSyncMessage.describe("put", "product", "p:9"))
                .isEqualTo("put(cacheName=product, key=p:9)");
        // 全局操作（clear）没有 key，desc 只带缓存名
        assertThat(CacheSyncMessage.describe("clear", "user", null))
                .isEqualTo("clear(cacheName=user)");
    }

    @Test
    public void serializer_shouldRoundTripMessage() {
        CacheSyncMessage message = new CacheSyncMessage()
                .setMsgSrc("instance")
                .setCacheType("REDIS")
                .setCacheName("user")
                .setKey("u:1")
                .setCacheSyncType(CacheSyncTypeEnum.EVICT)
                .setMsgDesc("desc")
                .setVersion(123L)
                .setMessageId("m-1")
                .setCreateTime(456L);

        String json = SyncMessageSerializer.toJson(message);
        CacheSyncMessage back = SyncMessageSerializer.toObject(json, CacheSyncMessage.class);

        assertThat(back).isNotNull();
        assertThat(back.getMsgSrc()).isEqualTo("instance");
        assertThat(back.getCacheName()).isEqualTo("user");
        assertThat(back.getKey()).isEqualTo("u:1");
        assertThat(back.getCacheSyncType()).isEqualTo(CacheSyncTypeEnum.EVICT);
        assertThat(back.getVersion()).isEqualTo(123L);
        assertThat(back.getMessageId()).isEqualTo("m-1");
        assertThat(back.getCreateTime()).isEqualTo(456L);
    }

    @Test
    public void serializer_shouldSupportJavaTimeValues() {
        //缺jsr310时Jackson会抛InvalidDefinitionException；现在的依赖 + findAndRegisterModules应可序列化
        String json = SyncMessageSerializer.toJson(
                Collections.singletonMap("time", LocalDateTime.of(2024, 1, 1, 10, 0)));

        assertThat(json).isNotBlank();
        assertThat(json).contains("2024");
    }

    @Test
    public void serializer_nullOrBlank_shouldFollowDocumentedConvention() {
        assertThat(SyncMessageSerializer.toJson(null)).isEmpty();
        assertThat(SyncMessageSerializer.toObject("", CacheSyncMessage.class)).isNull();
        assertThat(SyncMessageSerializer.toObject("   ", CacheSyncMessage.class)).isNull();
    }
}
