package com.hbue.ordering.user.service.impl;

import com.hbue.ordering.common.redis.RedisOperationsService;
import com.hbue.ordering.user.mapper.UserDataScopeMapper;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 按档口反查商家收件人的服务约定。
 *
 * <p>收件人必须同时命中角色与范围，SQL 由 Mapper 承担；这里守住两件事：
 * 参数完整透传到 SQL，以及无效参数不触发任何查询（避免全表扫描）。</p>
 */
class UserDataScopeManagerLookupTest {

    @Test
    void shouldPassWindowAndRestaurantToMapper() {
        var service = new UserDataScopeServiceImpl(mock(RedisOperationsService.class));
        var mapper = mock(UserDataScopeMapper.class);
        ReflectionTestUtils.setField(service, "baseMapper", mapper);
        when(mapper.selectManagerIdsByWindow(7L, 3L)).thenReturn(List.of(11L, 12L));

        assertEquals(List.of(11L, 12L), service.listManagerIdsByWindow(7L, 3L));
    }

    @Test
    void shouldNotQueryWhenEitherIdIsMissing() {
        var service = new UserDataScopeServiceImpl(mock(RedisOperationsService.class));
        var mapper = mock(UserDataScopeMapper.class);
        ReflectionTestUtils.setField(service, "baseMapper", mapper);

        assertTrue(service.listManagerIdsByWindow(null, 3L).isEmpty());
        assertTrue(service.listManagerIdsByWindow(7L, null).isEmpty());
        assertTrue(service.listManagerIdsByWindow(0L, 3L).isEmpty());
        verifyNoInteractions(mapper);
    }
}
