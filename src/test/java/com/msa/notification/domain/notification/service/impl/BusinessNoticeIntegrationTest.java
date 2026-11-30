package com.msa.notification.domain.notification.service.impl;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.msa.notification.domain.notification.client.*;
import com.msa.notification.domain.notification.dto.request.SubscriptionRequest;
import com.msa.notification.domain.notification.dto.response.*;
import com.msa.notification.domain.notification.dto.response.NotificationResponses.*;
import com.msa.notification.domain.notification.entity.*;
import com.msa.notification.domain.notification.exception.*;
import com.msa.notification.domain.notification.repository.*;
import com.msa.notification.domain.notification.service.*;
import com.msa.notification.global.config.database.NotificationDatabaseSupport;

import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.security.*;
import java.security.interfaces.ECPublicKey;
import java.time.*;
import java.util.*;

@SpringBootTest(
        properties = {
            "spring.profiles.active=test",
            "notification.campaign.enabled=true",
            "notification.claim-notification-enabled=true",
            "notification.push.enabled=true",
            "notification.push.public-key=BAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA",
            "notification.push.private-key=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAE",
            "notification.push.subject=mailto:test@example.com",
            "notification.push.encryption-key=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA="
        })
@AutoConfigureMockMvc
class BusinessNoticeIntegrationTest extends NotificationDatabaseSupport {
    @Autowired WorkStore store;
    @Autowired NotificationWorker worker;
    @Autowired NotificationService service;
    @Autowired WorkRepository work;
    @Autowired InboxRepository inbox;
    @Autowired SubscriptionRepository subscriptions;
    @Autowired GuardRepository guards;
    @Autowired NoticeCursorRepository cursors;
    @MockitoBean EligibilityClient eligibility;
    @MockitoBean PushSender sender;
    @MockitoBean Clock clock;
    Instant now = Instant.parse("2030-01-01T00:00:00Z");
    UUID account, aggregate;
    @Autowired ClaimCampaignFanout fanout;

    com.msa.notification.domain.notification.dto.response.ClaimCampaignNotice claimNotice() {
        return new com.msa.notification.domain.notification.dto.response.ClaimCampaignNotice(
                UUID.nameUUIDFromBytes(
                        ("CLAIM_CAMPAIGN:" + aggregate)
                                .getBytes(java.nio.charset.StandardCharsets.UTF_8)),
                1,
                "CLAIM_CAMPAIGN_NOTIFICATION",
                aggregate,
                "WELCOME",
                "웰컴 쿠폰",
                now.plusSeconds(3600),
                now);
    }

    @Test
    void claimBroadcastReplayedTwiceSendsOnceWithCodeAndAdvertisingText() throws Exception {
        service.subscribe(account, request("claim"));
        var e = claimNotice();
        when(eligibility.campaignContent(any()))
                .thenAnswer(inv -> CouponNoticeText.content(inv.getArgument(0), "", "", 0));
        fanout.accept(e, aggregate.toString());
        fanout.accept(e, aggregate.toString());
        for (int i = 0; i < 5; i++) worker.runNext();
        var messages = service.list(account, 0, 20).content();
        assertThat(messages).hasSize(1);
        assertThat(messages.getFirst().title()).isEqualTo("(광고) 쿠폰이 도착했어요");
        assertThat(messages.getFirst().body()).isEqualTo("웰컴 쿠폰을 받아 가세요.");
        assertThat(messages.getFirst().campaignCode()).isEqualTo("WELCOME");
        assertThat(messages.getFirst().targetType()).isEqualTo("CLAIM_CAMPAIGN");
        var bytes = org.mockito.ArgumentCaptor.forClass(byte[].class);
        verify(sender, times(1)).send(any(), bytes.capture(), anyInt(), anyString());
        assertThat(mapper.readTree(bytes.getValue()).path("campaignCode").asText())
                .isEqualTo("WELCOME");
    }

    @Test
    void claimConsentRevokedAfterInboxPreventsPush() throws Exception {
        service.subscribe(account, request("claim-revoke"));
        var e = claimNotice();
        when(eligibility.campaignContent(any()))
                .thenAnswer(inv -> CouponNoticeText.content(inv.getArgument(0), "", "", 0));
        fanout.accept(e, aggregate.toString());
        worker.runNext();
        doReturn(null).when(eligibility).campaignContent(any());
        worker.runNext();
        verify(sender, never()).send(any(), any(), anyInt(), anyString());
    }

    @Test
    void claimNightDefersAndDemoAllowListUsesExistingException() throws Exception {
        now = Instant.parse("2030-01-01T13:00:00Z");
        when(clock.instant()).thenReturn(now);
        service.subscribe(account, request("claim-night"));
        fanout.accept(claimNotice(), aggregate.toString());
        worker.runNext();
        assertThat(inbox.count()).isZero();
        verify(eligibility, never()).campaignContent(any());
        now = now.plusSeconds(60);
        when(clock.instant()).thenReturn(now);
        when(eligibility.campaignContent(any()))
                .thenAnswer(inv -> CouponNoticeText.content(inv.getArgument(0), "", "", 0));
        var demoWorker =
                new NotificationWorkerImpl(
                        store,
                        eligibility,
                        sender,
                        mapper,
                        clock,
                        pushSettings,
                        policy,
                        alerts,
                        new com.msa.notification.global.config.push.CampaignNoticeProperties(
                                "DEMO", account.toString(), true, true));
        for (int i = 0; i < 5; i++) demoWorker.runNext();
        assertThat(inbox.count()).isEqualTo(1);
        verify(sender, times(1)).send(any(), any(), anyInt(), anyString());
    }

    @BeforeEach
    void setup() {
        work.deleteAll();
        inbox.deleteAll();
        subscriptions.deleteAll();
        guards.deleteAll();
        cursors.deleteAll();
        reset(eligibility, sender);
        when(clock.instant()).thenReturn(now);
        account = UUID.randomUUID();
        aggregate = UUID.randomUUID();
        when(eligibility.transactionalAllowed(any())).thenReturn(true);
        when(sender.send(any(), any(), anyInt(), anyString())).thenReturn(new PushResult(201, 0));
    }

    BusinessNotice event(String kind, long version, Instant occurred) {
        String identity = "ORDER:" + kind + ":" + aggregate + ":" + version + ":" + account;
        return BusinessNotice.builder()
                .eventId(
                        UUID.nameUUIDFromBytes(
                                identity.getBytes(java.nio.charset.StandardCharsets.UTF_8)))
                .schemaVersion(1)
                .type("BUSINESS_NOTIFICATION")
                .source("ORDER")
                .accountId(account)
                .notificationType(kind)
                .aggregateId(aggregate)
                .aggregateVersion(version)
                .targetType("ORDER")
                .targetId(aggregate)
                .occurredAt(occurred)
                .build();
    }

    @Test
    void sameEventStoresOneGeneralInboxWithoutPersonalizationConsent() {
        var event = event("ORDER_CONFIRMED", 1, now);
        store.acceptBusiness(event);
        store.acceptBusiness(event);
        worker.runNext();
        var messages = service.list(account, 0, 20).content();
        assertThat(messages).hasSize(1);
        assertThat(messages.getFirst().type()).isEqualTo("ORDER_CONFIRMED");
        assertThat(messages.getFirst().targetType()).isEqualTo("ORDER");
        assertThat(messages.getFirst().targetId()).isEqualTo(aggregate);
        verify(eligibility, never()).eligibleProductName(any());
    }

    /** Kafka가 같은 문의 이벤트를 재전달해도 이동 정보와 알림함은 한 건만 보존합니다. */
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({
        "PRODUCT, CREATED, SELLER_PRODUCT_INQUIRY",
        "PRODUCT, ANSWERED, PRODUCT_INQUIRY",
        "ORDER, CREATED, SELLER_ORDER_INQUIRY",
        "ORDER, ANSWERED, ORDER_INQUIRY"
    })
    void inquiryRedeliveryStoresOneMessage(String source, String action, String target) {
        UUID related = UUID.randomUUID();
        var event = InquiryNoticePolicyTest.event(source, action, target, related);
        store.acceptBusiness(event);
        store.acceptBusiness(event);
        worker.runNext();
        var messages = service.list(event.accountId(), 0, 20).content();
        assertThat(messages).hasSize(1);
        assertThat(messages.getFirst().targetType()).isEqualTo(target);
        assertThat(messages.getFirst().targetId()).isEqualTo(event.aggregateId());
        assertThat(messages.getFirst().relatedId()).isEqualTo(related);
    }

    @Test
    void sameIdWithChangedBodyIsRejectedWithoutOverwriting() {
        var original = event("ORDER_CONFIRMED", 1, now);
        store.acceptBusiness(original);
        var changed = event("ORDER_CONFIRMED", 1, now.plusSeconds(1));
        assertThatThrownBy(() -> store.acceptBusiness(changed))
                .isInstanceOf(NotificationException.class);
        worker.runNext();
        assertThat(inbox.count()).isEqualTo(1);
    }

    @Test
    void reverseOrderKeepsHistoryButOnlyPushesLatest() throws Exception {
        service.subscribe(account, request("reverse"));
        var newer = event("ORDER_DELIVERED", 2, now);
        var older = event("ORDER_SHIPPED", 1, now.minusSeconds(1));
        store.acceptBusiness(newer);
        store.acceptBusiness(older);
        for (int i = 0; i < 6; i++) worker.runNext();
        assertThat(inbox.count()).isEqualTo(2);
        verify(sender, times(1)).send(any(), any(), anyInt(), anyString());
        assertThat(work.findAll().stream().filter(w -> "NOTICE_PUSH".equals(w.getKind())).count())
                .isEqualTo(1);
    }

    @Test
    void queuedOldPushIsSkippedAfterNewVersionArrives() throws Exception {
        service.subscribe(account, request("late"));
        store.acceptBusiness(event("ORDER_SHIPPED", 1, now));
        worker.runNext();
        store.acceptBusiness(event("ORDER_DELIVERED", 2, now));
        for (int i = 0; i < 6; i++) worker.runNext();
        verify(sender, times(1)).send(any(), any(), anyInt(), anyString());
        assertThat(inbox.count()).isEqualTo(2);
    }

    @Test
    void oldEventStillCreatesInboxButDoesNotSendExpiredPush() throws Exception {
        service.subscribe(account, request("old"));
        store.acceptBusiness(event("ORDER_CONFIRMED", 1, now.minus(Duration.ofDays(8))));
        worker.runNext();
        assertThat(inbox.count()).isEqualTo(1);
        assertThat(work.count()).isEqualTo(1);
        verifyNoInteractions(sender);
    }

    @Test
    void inactiveRecipientIsSkippedButUnavailableRecipientCheckRetries() {
        var first = event("ORDER_CONFIRMED", 1, now);
        when(eligibility.transactionalAllowed(any())).thenReturn(false);
        store.acceptBusiness(first);
        worker.runNext();
        assertThat(work.findById(first.eventId()).orElseThrow().getStatus()).isEqualTo("SKIPPED");
        var second = event("ORDER_SHIPPED", 2, now);
        when(eligibility.transactionalAllowed(any())).thenThrow(new RemoteUnavailable());
        store.acceptBusiness(second);
        worker.runNext();
        assertThat(work.findById(second.eventId()).orElseThrow().getStatus()).isEqualTo("RETRY");
        assertThat(inbox.count()).isZero();
    }

    @Test
    void receiptAndPushEachRecheckLatestAccountState() throws Exception {
        service.subscribe(account, request("revoked"));
        store.acceptBusiness(event("ORDER_CONFIRMED", 1, now));
        worker.runNext();
        when(eligibility.transactionalAllowed(any())).thenReturn(false);
        worker.runNext();
        assertThat(inbox.count()).isEqualTo(1);
        verifyNoInteractions(sender);
    }

    @Test
    void rollbackDoesNotLeavePartialGeneralInbox() {
        store.acceptBusiness(event("ORDER_CONFIRMED", 1, now));
        var lease = store.claim().orElseThrow();
        when(clock.instant()).thenReturn(now.plusSeconds(121));
        store.readyBusiness(lease);
        assertThat(inbox.count()).isZero();
        assertThat(store.claim()).isPresent();
    }

    @Test
    void sourceAndPartitionMismatchAreRejected() {
        var consumer =
                new com.msa.notification.domain.notification.consumer.BusinessNoticeConsumer(
                        store, tools.jackson.databind.json.JsonMapper.builder().build());
        byte[] payload =
                tools.jackson.databind.json.JsonMapper.builder()
                        .build()
                        .writeValueAsBytes(event("ORDER_CONFIRMED", 1, now));
        assertThatThrownBy(
                        () ->
                                consumer.consume(
                                        new org.apache.kafka.clients.consumer.ConsumerRecord<>(
                                                "stockdrop.notifications.account.v1",
                                                0,
                                                0L,
                                                aggregate.toString(),
                                                payload)))
                .isInstanceOf(IllegalStateException.class);
        assertThat(work.count()).isZero();
    }

    SubscriptionRequest request(String suffix) throws Exception {
        var generator = KeyPairGenerator.getInstance("EC");
        generator.initialize(new java.security.spec.ECGenParameterSpec("secp256r1"));
        var pub = (ECPublicKey) generator.generateKeyPair().getPublic();
        byte[] bytes = new byte[65];
        bytes[0] = 4;
        coordinate(pub.getW().getAffineX(), bytes, 1);
        coordinate(pub.getW().getAffineY(), bytes, 33);
        return new SubscriptionRequest(
                "https://web.push.apple.com/" + suffix,
                null,
                new SubscriptionRequest.Keys(
                        Base64.getUrlEncoder().withoutPadding().encodeToString(bytes),
                        Base64.getUrlEncoder().withoutPadding().encodeToString(new byte[16])));
    }

    void coordinate(java.math.BigInteger value, byte[] target, int offset) {
        byte[] data = value.toByteArray();
        System.arraycopy(
                data,
                Math.max(0, data.length - 32),
                target,
                offset + Math.max(0, 32 - data.length),
                Math.min(32, data.length));
    }

    @Test
    void correctionDeadlineAndReferenceArePreservedForFrontend() {
        UUID related = UUID.randomUUID();
        String identity = "ACCOUNT:SELLER_CORRECTION_REQUESTED:" + aggregate + ":1:" + account;
        var event =
                BusinessNotice.builder()
                        .eventId(
                                UUID.nameUUIDFromBytes(
                                        identity.getBytes(java.nio.charset.StandardCharsets.UTF_8)))
                        .schemaVersion(1)
                        .type("BUSINESS_NOTIFICATION")
                        .source("ACCOUNT")
                        .accountId(account)
                        .notificationType("SELLER_CORRECTION_REQUESTED")
                        .aggregateId(aggregate)
                        .aggregateVersion(1)
                        .targetType("SELLER_APPLICATION")
                        .targetId(aggregate)
                        .relatedId(related)
                        .deadline(now.plusSeconds(3600))
                        .occurredAt(now)
                        .build();
        store.acceptBusiness(event);
        worker.runNext();
        var response = service.get(account, event.eventId());
        assertThat(response.relatedId()).isEqualTo(related);
        assertThat(response.deadline()).isEqualTo(event.deadline());
        assertThat(response.body()).contains("2030.01.01 10:00", "한국 시간");
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"COUPON", "CAMPAIGN"})
    void similarDropStoresAndPushesPublicationCopy(String source) throws Exception {
        service.subscribe(account, request("similar-" + source));
        var old = inbox.save(InboxMessage.builder().id(UUID.randomUUID()).eventId(UUID.randomUUID())
                .accountId(account).targetId(aggregate).targetType("PRODUCT")
                .notificationType(source + "_SIMILAR_DROP")
                .title("(광고) 비슷한 한정판 오픈")
                .body("품절로 놓친 상품과 비슷한 상품이 오픈했어요.")
                .createdAt(now.minusSeconds(60)).build());
        String type = source + "_SIMILAR_DROP";
        var event = BusinessNotice.builder()
                .eventId(UUID.nameUUIDFromBytes((source + ":" + type + ":" + aggregate + ":1:" + account)
                        .getBytes(java.nio.charset.StandardCharsets.UTF_8)))
                .schemaVersion(1).type("BUSINESS_NOTIFICATION").source(source)
                .accountId(account).notificationType(type).aggregateId(aggregate).aggregateVersion(1)
                .targetType("PRODUCT").targetId(aggregate).deadline(now.plusSeconds(3600))
                .occurredAt(now).build();
        when(eligibility.campaignContent(any()))
                .thenAnswer(inv -> CouponNoticeText.content(inv.getArgument(0), "상품", "신발", 3));
        store.acceptBusiness(event);
        for (int i = 0; i < 5; i++) worker.runNext();
        String expected = "품절로 놓친 상품과 비슷한 상품이 공개됐어요."
                + (source.equals("COUPON") ? " 전용 쿠폰을 확인해 보세요." : "");
        var messages = service.list(account, 0, 20).content().stream()
                .filter(m -> !m.id().equals(old.getId())).toList();
        assertThat(messages).hasSize(1);
        assertThat(service.get(account, old.getId()).title()).isEqualTo("(광고) 비슷한 한정판 오픈");
        assertThat(service.get(account, old.getId()).body())
                .isEqualTo("품절로 놓친 상품과 비슷한 상품이 오픈했어요.");
        assertThat(messages.getFirst().title()).isEqualTo("(광고) 비슷한 한정판 새 상품");
        assertThat(messages.getFirst().body()).isEqualTo(expected);
        var payload = org.mockito.ArgumentCaptor.forClass(byte[].class);
        verify(sender).send(any(), payload.capture(), anyInt(), anyString());
        assertThat(mapper.readTree(payload.getValue()).path("title").asText())
                .isEqualTo(messages.getFirst().title());
        assertThat(mapper.readTree(payload.getValue()).path("body").asText()).isEqualTo(expected);
    }

    BusinessNotice coupon() {
        String type = "COUPON_EXPIRING";
        UUID id =
                UUID.nameUUIDFromBytes(
                        ("COUPON:" + type + ":" + aggregate + ":1:" + account)
                                .getBytes(java.nio.charset.StandardCharsets.UTF_8));
        return BusinessNotice.builder()
                .eventId(id)
                .schemaVersion(1)
                .type("BUSINESS_NOTIFICATION")
                .source("COUPON")
                .accountId(account)
                .notificationType(type)
                .aggregateId(aggregate)
                .aggregateVersion(1)
                .targetType("COUPON")
                .targetId(aggregate)
                .deadline(now.plusSeconds(3600))
                .occurredAt(now)
                .build();
    }

    @Test
    void couponConsentRevocationSuppressesInbox() {
        when(eligibility.campaignContent(any())).thenReturn(null);
        store.acceptBusiness(coupon());
        worker.runNext();
        assertThat(inbox.countByAccountIdAndReadAtIsNull(account)).isZero();
        verify(eligibility, never()).transactionalAllowed(any());
    }

    @Test
    void couponInboxHasAdvertisingPrefixAndCouponTarget() {
        var e = coupon();
        when(eligibility.campaignContent(any())).thenReturn(CouponNoticeText.content(e, "", "", 0));
        store.acceptBusiness(e);
        store.acceptBusiness(e);
        worker.runNext();
        var messages = service.list(account, 0, 20).content();
        assertThat(messages).hasSize(1);
        assertThat(messages.getFirst().title()).startsWith("(광고) ");
        assertThat(messages.getFirst().targetType()).isEqualTo("COUPON");
    }

    @Test
    void normalNightDefersBeforeConsentAndInbox() {
        now = Instant.parse("2030-01-01T13:00:00Z");
        when(clock.instant()).thenReturn(now);
        var e = coupon();
        store.acceptBusiness(e);
        worker.runNext();
        assertThat(inbox.countByAccountIdAndReadAtIsNull(account)).isZero();
        verify(eligibility, never()).campaignContent(any());
        var row = work.findById(e.eventId()).orElseThrow();
        assertThat(row.getStatus()).isEqualTo("RETRY");
        assertThat(row.getNextAt()).isAfter(now);
    }

    @Autowired BusinessNoticePolicy policy;
    @Autowired tools.jackson.databind.ObjectMapper mapper;
    @Autowired com.msa.notification.global.config.push.PushProperties pushSettings;
    @Autowired ProductAlertSubscriptionRepository alerts;

    @Test
    void disabledCouponSwitchDefersAlreadyStoredCampaignWork() {
        store.acceptBusiness(coupon());
        var disabledWorker =
                new NotificationWorkerImpl(
                        store,
                        eligibility,
                        sender,
                        mapper,
                        clock,
                        pushSettings,
                        policy,
                        alerts,
                        new com.msa.notification.global.config.push.CampaignNoticeProperties(
                                "OFF", "", false, false));
        disabledWorker.runNext();
        assertThat(inbox.countByAccountIdAndReadAtIsNull(account)).isZero();
        verify(eligibility, never()).campaignContent(any());
    }

    @Test
    void crossingNightBoundaryDuringConsentLookupDoesNotSendPush() throws Exception {
        now = Instant.parse("2030-01-01T11:59:50Z");
        when(clock.instant()).thenReturn(now);
        var event = coupon();
        var content = CouponNoticeText.content(event, "", "", 0);
        service.subscribe(account, request("boundary"));
        when(eligibility.campaignContent(any())).thenReturn(content);
        store.acceptBusiness(event);
        worker.runNext();
        when(eligibility.campaignContent(any()))
                .thenAnswer(
                        invocation -> {
                            when(clock.instant()).thenReturn(Instant.parse("2030-01-01T12:00:00Z"));
                            return content;
                        });
        worker.runNext();
        verify(sender, never()).send(any(), any(), anyInt(), anyString());
    }

    @Test
    void deadlineCrossingDuringConsentLookupDoesNotCreateInbox() {
        var original = coupon();
        var event =
                new BusinessNotice(
                        original.eventId(),
                        1,
                        "BUSINESS_NOTIFICATION",
                        "COUPON",
                        account,
                        original.notificationType(),
                        aggregate,
                        1,
                        "COUPON",
                        aggregate,
                        null,
                        now.plusSeconds(5),
                        now);
        when(eligibility.campaignContent(any()))
                .thenAnswer(
                        invocation -> {
                            when(clock.instant()).thenReturn(now.plusSeconds(6));
                            return CouponNoticeText.content(event, "", "", 0);
                        });
        store.acceptBusiness(event);
        worker.runNext();
        assertThat(inbox.countByAccountIdAndReadAtIsNull(account)).isZero();
        assertThat(work.findById(event.eventId()).orElseThrow().getStatus()).isEqualTo("SKIPPED");
    }
}
