package com.aionn.catalog.infrastructure.listener;

import com.aionn.catalog.infrastructure.search.ProductSearchIndexUpdater;
import com.aionn.contracts.event.identity.AccountDeletedIntegrationEvent;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AccountDeletionListenerTest {

    @Mock
    private JdbcTemplate jdbcTemplate;
    @Mock
    private ProductSearchIndexUpdater searchIndexUpdater;
    @InjectMocks
    private AccountDeletionListener listener;

    @Test
    void erasesAllBuyerOwnedCatalogRows() {
        when(jdbcTemplate.update(anyString(), any(Object[].class))).thenReturn(1);
        when(jdbcTemplate.queryForList(anyString(), eq(String.class), any(Object[].class)))
                .thenReturn(List.of("product-1", "product-2"));

        listener.onAccountDeleted(new AccountDeletedIntegrationEvent(
                "evt-1", "user-1", Instant.parse("2026-12-23T10:00:00Z")));

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<Object[]> args = ArgumentCaptor.forClass(Object[].class);
        verify(jdbcTemplate, times(6)).update(sql.capture(), args.capture());
        assertThat(sql.getAllValues()).containsExactly(
                "DELETE FROM wishlist_items WHERE user_id = ?",
                "DELETE FROM stock_alerts WHERE user_id = ?",
                "DELETE FROM user_browsing_history WHERE user_id = ?",
                "DELETE FROM merchant_followers WHERE user_id = ?",
                "DELETE FROM product_questions WHERE user_id = ?",
                "DELETE FROM product_reviews WHERE user_id = ?");
        for (Object[] argument : args.getAllValues()) {
            assertThat(argument).containsExactly("user-1");
        }
        verify(searchIndexUpdater).reindexProduct("product-1");
        verify(searchIndexUpdater).reindexProduct("product-2");
    }
}
