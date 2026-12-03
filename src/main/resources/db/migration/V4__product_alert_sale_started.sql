-- 판매 시작 시각에 보내는 알림의 발송 여부를 10분 전 알림과 따로 저장합니다.
ALTER TABLE notification.product_alert_target ADD COLUMN started_noticed boolean not null default false;

create index idx_product_alert_target_started
   on notification.product_alert_target (started_noticed, starts_at);
