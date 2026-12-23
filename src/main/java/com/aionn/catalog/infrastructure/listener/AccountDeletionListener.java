package com.aionn.catalog.infrastructure.listener;

import com.aionn.contracts.event.identity.AccountDeletedIntegrationEvent;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Erases catalog data owned by a deleted buyer: wishlist, stock alerts, browsing history,
 * followed merchants, product questions and product reviews.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class AccountDeletionListener {

    private final JdbcTemplate jdbcTemplate;

    @EventListener
    @Transactional
    public void onAccountDeleted(AccountDeletedIntegrationEvent event) {
        String userId = event.userId();
        int wishlist = jdbcTemplate.update("DELETE FROM wishlist_items WHERE user_id = ?", userId);
        int alerts = jdbcTemplate.update("DELETE FROM stock_alerts WHERE user_id = ?", userId);
        int history = jdbcTemplate.update("DELETE FROM user_browsing_history WHERE user_id = ?", userId);
        int follows = jdbcTemplate.update("DELETE FROM merchant_followers WHERE user_id = ?", userId);
        int questions = jdbcTemplate.update("DELETE FROM product_questions WHERE user_id = ?", userId);
        int reviews = jdbcTemplate.update("DELETE FROM product_reviews WHERE user_id = ?", userId);
        log.info("Account {} deleted: erased {} wishlist items, {} stock alerts, {} history rows, "
                        + "{} follows, {} questions, {} reviews",
                userId, wishlist, alerts, history, follows, questions, reviews);
    }
}
