package com.msa.notification.domain.notification.service.impl;

import static org.assertj.core.api.Assertions.*;

import com.msa.notification.domain.notification.dto.response.BusinessNotice;
import com.msa.notification.global.config.push.BusinessNoticeProperties;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.UUID;

/** 상품 알림의 판매 시작 10분 전과 판매 시작 문구, 푸시 기한을 검사합니다. */
class ProductAlertNoticePolicyTest {
    private final BusinessNoticePolicyImpl policy =
            new BusinessNoticePolicyImpl(new BusinessNoticeProperties(Duration.ofDays(7)));
    private final Instant occurred = Instant.parse("2030-01-10T00:00:00Z");

    private BusinessNotice notice(String type, Instant deadline) {
        UUID account = UUID.randomUUID(), product = UUID.randomUUID();
        String identity = "PRODUCT_ALERT:" + type + ":" + product + ":1:" + account;
        return BusinessNotice.builder()
                .eventId(UUID.nameUUIDFromBytes(identity.getBytes(StandardCharsets.UTF_8)))
                .schemaVersion(1)
                .type("BUSINESS_NOTIFICATION")
                .source("PRODUCT_ALERT")
                .accountId(account)
                .notificationType(type)
                .aggregateId(product)
                .aggregateVersion(1)
                .targetType("PRODUCT")
                .targetId(product)
                .deadline(deadline)
                .occurredAt(occurred)
                .build();
    }

    @Test
    void saleStartingAndSaleStartedUseServerText() {
        var starting = notice("SALE_STARTING", occurred.plus(Duration.ofMinutes(10)));
        assertThatCode(() -> policy.validate(starting)).doesNotThrowAnyException();
        assertThat(policy.content(starting).title()).isEqualTo("10분도 안 남았어요!");
        assertThat(policy.content(starting).body()).isEqualTo("알림을 신청한 상품의 선착순 판매가 곧 시작돼요.");

        var started = notice("SALE_STARTED", occurred.plus(Duration.ofMinutes(30)));
        assertThatCode(() -> policy.validate(started)).doesNotThrowAnyException();
        assertThat(policy.content(started).title()).isEqualTo("판매 시작");
        assertThat(policy.content(started).body()).isEqualTo("알림을 신청한 상품의 선착순 판매가 시작되었습니다.");
        // 시작 알림 푸시는 기한(시작 뒤 30분 또는 판매 종료) 뒤에 보내지 않습니다.
        assertThat(policy.pushDeadline(started)).isEqualTo(occurred.plus(Duration.ofMinutes(30)));
    }

    @Test
    void saleStartedRequiresProductTargetAndDeadline() {
        var noDeadline = notice("SALE_STARTED", null);
        assertThatThrownBy(() -> policy.validate(noDeadline)).isNotNull();
    }
}
