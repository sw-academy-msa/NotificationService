package com.msa.notification.domain.notification.dto.response;

import lombok.Builder;

import java.time.Instant;
import java.util.*;

/** 공개 DTO만 반환하며 구독 비밀과 JPA 엔티티는 포함하지 않습니다. */
public final class NotificationResponses {
    private NotificationResponses() {}

    @Builder
    public record Message(
            UUID id,
            String type,
            @io.swagger.v3.oas.annotations.media.Schema(description = "SIMILAR_DROP은 상품 승인 후 공개 안내이며 판매 시작 전일 수 있습니다. 제목은 (광고) 비슷한 한정판 새 상품, 본문은 품절로 놓친 상품과 비슷한 {상품명}이 공개됐어요.입니다. COUPON은 기존 쿠폰 안내를 덧붙이며 과거 알림은 저장된 문구를 유지합니다.")
            String title,
            @io.swagger.v3.oas.annotations.media.Schema(description = "SIMILAR_DROP은 상품 승인 후 공개 안내이며 판매 시작 전일 수 있습니다. 제목은 (광고) 비슷한 한정판 새 상품, 본문은 품절로 놓친 상품과 비슷한 {상품명}이 공개됐어요.입니다. COUPON은 기존 쿠폰 안내를 덧붙이며 과거 알림은 저장된 문구를 유지합니다.")
            String body,
            String targetType,
            UUID targetId,
            UUID relatedId,
            String campaignCode,
            Instant deadline,
            Instant occurredAt,
            Instant createdAt,
            Instant readAt) {}

    @Builder
    public record Messages(List<Message> content, int page, int size, long totalElements) {}

    @Builder
    public record Count(long count) {}

    /** 상품 알림 신청 상태입니다. 신청하지 않았으면 createdAt은 null입니다. */
    @Builder
    public record ProductAlert(UUID productId, boolean subscribed, Instant createdAt) {}

    @Builder
    public record Subscription(UUID id, boolean active, Instant expiresAt, Instant createdAt) {}

    @Builder
    public record Configuration(boolean enabled, String publicKey) {}

    @Builder
    public record Changed(int changed) {}

    /** 내부 작업 반환 DTO이며 HTTP 응답에 노출하지 않습니다. */
    public record Lease(
            UUID id,
            UUID token,
            String kind,
            UUID subscriptionId,
            long generation,
            String payload,
            Instant expiresAt,
            int attempts) {}

    /** 내부 전송 결과이며 HTTP 응답에 노출하지 않습니다. */
    public record PushResult(int status, long retryAfterSeconds) {}
}
